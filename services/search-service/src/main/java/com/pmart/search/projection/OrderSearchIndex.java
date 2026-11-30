package com.pmart.search.projection;

import com.pmart.common.web.ElasticsearchAccess;
import java.io.IOException;
import java.io.InputStream;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 주문 검색 색인(order-search) 읽기·쓰기 — 투영 전용 ES 계정(상품 검색 계정과 분리, ADR-0103). 쓰기는 낙관적 잠금({@code
 * if_seq_no}·{@code if_primary_term}, 새 문서는 {@code op_type=create}) — 같은 주문을 동시에 고쳐 덮어쓰지 않는다.
 */
public class OrderSearchIndex {

  static final String INDEX = "order-search-v1";
  static final String DEFINITION = "elasticsearch/" + INDEX + ".json";

  /** 읽은 문서와 그 판(낙관적 잠금용). */
  public record Current(JsonNode source, long seqNo, long primaryTerm) {}

  private final RestClient es;
  private final ObjectMapper mapper;
  private final String alias;
  private final boolean createIndices;
  private volatile boolean ready;

  public OrderSearchIndex(
      String elasticsearchUrl,
      String alias,
      ElasticsearchAccess access,
      @Nullable SslBundles bundles,
      ObjectMapper mapper,
      boolean createIndices) {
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

  /** 별칭이 없으면 만든다(로컬·시험) — LAN 은 es-init-search 가 만들고 여기서는 확인만(없으면 오류). 401·403 은 오류. */
  public void ensure() {
    if (ready) {
      return;
    }
    int s = head("/_alias/" + alias);
    if (s == 401 || s == 403) {
      throw new IllegalStateException("주문 검색 색인 확인 거절(" + s + ") — 투영 계정·권한 확인");
    }
    if (s == 404) {
      if (!createIndices) {
        throw new IllegalStateException(
            "주문 검색 색인 별칭 " + alias + " 없음 — 이 환경은 es-init-search 가 만든다");
      }
      if (head("/" + INDEX) == 404) {
        try (InputStream in = new ClassPathResource(DEFINITION).getInputStream()) {
          es.put()
              .uri("/" + INDEX)
              .body(new String(in.readAllBytes(), StandardCharsets.UTF_8))
              .retrieve()
              .toBodilessEntity();
        } catch (IOException e) {
          throw new IllegalStateException("색인 정의를 읽지 못함: " + DEFINITION, e);
        } catch (HttpClientErrorException.BadRequest already) {
          // 다른 곳에서 먼저 만들었다
        }
      }
      try {
        es.post()
            .uri("/_aliases")
            .body(
                "{\"actions\":[{\"add\":{\"index\":\""
                    + INDEX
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

  public Optional<Current> get(String id) {
    try {
      JsonNode r =
          mapper.readTree(es.get().uri("/{a}/_doc/{id}", alias, id).retrieve().body(String.class));
      return Optional.of(
          new Current(
              r.path("_source"), r.path("_seq_no").asLong(), r.path("_primary_term").asLong()));
    } catch (HttpClientErrorException.NotFound e) {
      // 404 는 "문서 없음"(별칭은 ensure 가 확인했다)
      return Optional.empty();
    }
  }

  /**
   * @param current 읽은 판 — null 이면 새로 만들기(이미 있으면 충돌)
   * @return false 면 그 사이 누가 고쳤다(다시 읽고 적용)
   */
  public boolean put(String id, JsonNode doc, @Nullable Current current) {
    String q =
        current == null
            ? "?op_type=create"
            : "?if_seq_no=" + current.seqNo() + "&if_primary_term=" + current.primaryTerm();
    try {
      es.put()
          .uri("/" + alias + "/_doc/{id}" + q, id)
          .body(mapper.writeValueAsString(doc))
          .retrieve()
          .toBodilessEntity();
      return true;
    } catch (HttpClientErrorException.Conflict e) {
      return false;
    }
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
