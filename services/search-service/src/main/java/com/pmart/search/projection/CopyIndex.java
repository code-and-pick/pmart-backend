package com.pmart.search.projection;

import com.pmart.common.web.ElasticsearchAccess;
import java.io.IOException;
import java.io.InputStream;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.ObjectMapper;

/**
 * 업무 사본 색인 하나(상품 검색 ES First 단계 2 — sku-availability·search-categories). 문서 쓰기는 ES 외부 버전(사건·트리 판
 * 버전) — 같거나 옛 버전은 ES 가 409 로 거절하므로 읽지 않고 쓴다(순서·중복에 안전). 투영 전용 ES 계정(업무 사본 쓰기만). 별칭이 없으면 로컬·시험은 만들고
 * LAN 은 es-init 이 만든다(정의 = elasticsearch/{index}.json, 별칭 = 끝 -vN 을 뗀 이름).
 */
public class CopyIndex {

  private final String index;
  private final String definition;
  private final RestClient es;
  private final ObjectMapper mapper;
  private final String alias;
  private final boolean createIndices;
  private volatile boolean ready;

  public CopyIndex(
      String index,
      String elasticsearchUrl,
      String alias,
      ElasticsearchAccess access,
      @Nullable SslBundles bundles,
      ObjectMapper mapper,
      boolean createIndices) {
    this.index = index;
    this.definition = "elasticsearch/" + index + ".json";
    this.mapper = mapper;
    this.alias = alias;
    this.createIndices = createIndices;
    HttpClient http =
        access
            .applyTls(
                HttpClient.newBuilder()
                    .version(HttpClient.Version.HTTP_1_1)
                    .connectTimeout(Duration.ofSeconds(2)),
                bundles)
            .build();
    JdkClientHttpRequestFactory rf = new JdkClientHttpRequestFactory(http);
    rf.setReadTimeout(Duration.ofSeconds(10));
    this.es =
        access
            .applyAuth(
                RestClient.builder()
                    .baseUrl(elasticsearchUrl)
                    .requestFactory(rf)
                    .defaultHeader("Content-Type", MediaType.APPLICATION_JSON_VALUE))
            .build();
  }

  public String alias() {
    return alias;
  }

  /** 별칭이 없으면 만든다(로컬·시험) — LAN 은 es-init 이 만든다(없으면 오류). 401·403 은 오류. */
  public void ensure() {
    if (ready) {
      return;
    }
    int s = head("/_alias/" + alias);
    if (s == 401 || s == 403) {
      throw new IllegalStateException("사본 색인 " + alias + " 확인 거절(" + s + ") — 투영 계정·권한 확인");
    }
    if (s == 404) {
      if (!createIndices) {
        throw new IllegalStateException("사본 색인 별칭 " + alias + " 없음 — 이 환경은 es-init 이 만든다");
      }
      if (head("/" + index) == 404) {
        try (InputStream in = new ClassPathResource(definition).getInputStream()) {
          es.put()
              .uri("/" + index)
              .body(new String(in.readAllBytes(), StandardCharsets.UTF_8))
              .retrieve()
              .toBodilessEntity();
        } catch (IOException e) {
          throw new IllegalStateException("색인 정의를 읽지 못함: " + definition, e);
        } catch (HttpClientErrorException.BadRequest already) {
          // 먼저 만들어졌다
        }
      }
      try {
        es.post()
            .uri("/_aliases")
            .body(
                "{\"actions\":[{\"add\":{\"index\":\""
                    + index
                    + "\",\"alias\":\""
                    + alias
                    + "\"}}]}")
            .retrieve()
            .toBodilessEntity();
      } catch (HttpClientErrorException.BadRequest race) {
        // 먼저 붙었다
      }
    }
    ready = true;
  }

  /**
   * @return 썼으면 true, 같거나 더 새 버전이 이미 있으면 false
   */
  public boolean put(String id, long version, Map<String, Object> doc) {
    ensure();
    try {
      es.put()
          .uri("/" + alias + "/_doc/{id}?version={v}&version_type=external", id, version)
          .body(mapper.writeValueAsString(doc))
          .retrieve()
          .toBodilessEntity();
      return true;
    } catch (HttpClientErrorException.Conflict older) {
      return false;
    }
  }

  /**
   * 숫자 칸 {@code field} 가 {@code below} 보다 작은 문서를 지운다(옛 트리 판 노드).
   *
   * @return 지운 수
   */
  public long deleteBelow(String field, long below) {
    ensure();
    // 방금 쓴(아직 새로 고침 전) 옛 판 문서도 지우기 검색에 보이게 먼저 새로 고친다(2026-12-01 — 다시 채우기 직후 사건이 오면 옛 노드가 남던 것,
    // CategoryCopyIT). 투영 역할에 사본 색인 maintenance 권한(es-security.sh)
    es.post().uri("/" + alias + "/_refresh").retrieve().toBodilessEntity();
    String body =
        es.post()
            .uri("/" + alias + "/_delete_by_query?refresh=true&conflicts=proceed")
            .body("{\"query\":{\"range\":{\"" + field + "\":{\"lt\":" + below + "}}}}")
            .retrieve()
            .body(String.class);
    return mapper.readTree(body == null ? "{}" : body).path("deleted").asLong(0);
  }

  private int head(String uri) {
    return es.head()
        .uri(uri)
        .retrieve()
        .onStatus(HttpStatusCode::is4xxClientError, (q, r) -> {})
        .toBodilessEntity()
        .getStatusCode()
        .value();
  }
}
