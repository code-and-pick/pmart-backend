package com.pmart.embedding.infrastructure;

import com.pmart.common.web.ElasticsearchAccess;
import com.pmart.embedding.application.EmbeddingProperties;
import com.pmart.embedding.domain.DocumentState;
import com.pmart.embedding.domain.EsChunk;
import com.pmart.embedding.domain.Scope;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * ES RAG 색인(chunking-service 소유, ADR-0096)에서 ACTIVE 청크를 <b>읽기만</b> 한다 — 계획 §1-2 단계 3 "ES 를 정제된 말뭉치로
 * 읽는다". REST(클라이언트 라이브러리 없음, ADR-0031).
 */
@Component
public class EsChunks {

  /** 한 문서의 청크 수 상한(긴 문서도 이 안 — 실제 최대 17). */
  static final int MAX_CHUNKS_PER_DOCUMENT = 1000;

  private final RestClient es;
  private final ObjectMapper mapper;

  /** 시험용 — 인증 없음·기본 신뢰. */
  public EsChunks(EmbeddingProperties props, ObjectMapper mapper) {
    this(props, mapper, ElasticsearchAccess.none(), null);
  }

  /** ES 인증·HTTPS 신뢰는 {@link ElasticsearchAccess}({@code pmart.elasticsearch.*}). */
  @Autowired
  public EsChunks(
      EmbeddingProperties props,
      ObjectMapper mapper,
      ElasticsearchAccess access,
      @Nullable SslBundles bundles) {
    this.mapper = mapper;
    HttpClient http =
        access
            .applyTls(
                HttpClient.newBuilder()
                    .version(HttpClient.Version.HTTP_1_1)
                    .connectTimeout(Duration.ofSeconds(5)),
                bundles)
            .build();
    JdkClientHttpRequestFactory rf = new JdkClientHttpRequestFactory(http);
    rf.setReadTimeout(Duration.ofSeconds(30));
    this.es =
        access
            .applyAuth(RestClient.builder().requestFactory(rf).baseUrl(props.elasticsearchUrl()))
            .build();
  }

  /** 맞춰 보기에서 한 번에 읽는 청크 수(search_after 로 끝까지 넘긴다). */
  static final int PAGE = 1000;

  /**
   * 그 범위에서 문서의 ACTIVE 청크(순번 차례). <b>색인이 없으면 예외</b> — 빈 목록으로 돌려주면 "문서가 내려졌다"로 읽혀 멀쩡한 벡터를 내린다(지시서 v2
   * §4.1). 상한을 넘는 문서도 예외(조용히 잘라 일부 청크만 맞추지 않는다).
   */
  public List<EsChunk> active(Scope scope, String documentId) {
    JsonNode r =
        searchOrMissing(
                scope,
                Map.of(
                    "size",
                    MAX_CHUNKS_PER_DOCUMENT,
                    "track_total_hits",
                    true,
                    "sort",
                    List.of(Map.of("ordinal", "asc")),
                    "_source",
                    List.of(
                        "chunkId",
                        "documentId",
                        "contentSha256",
                        "commit",
                        "sectionPath",
                        "ordinal",
                        "content"),
                    "query",
                    activeFilter(documentId)))
            .orElseThrow(() -> new IllegalStateException("RAG 색인 없음: " + scope.alias()));
    long total = r.path("hits").path("total").path("value").asLong(0);
    if (total > MAX_CHUNKS_PER_DOCUMENT) {
      throw new IllegalStateException(
          "문서 청크 수가 상한을 넘음: " + total + " > " + MAX_CHUNKS_PER_DOCUMENT + " (" + documentId + ")");
    }
    List<EsChunk> out = new ArrayList<>();
    for (JsonNode h : r.path("hits").path("hits")) {
      JsonNode s = h.path("_source");
      out.add(
          new EsChunk(
              s.path("chunkId").asString(),
              s.path("documentId").asString(),
              s.path("contentSha256").asString(""),
              s.path("commit").asString(null),
              s.path("sectionPath").asString(""),
              s.path("ordinal").asInt(0),
              s.path("content").asString("")));
    }
    return out;
  }

  /**
   * 범위의 ACTIVE 문서 → 판 해시·ACTIVE chunkId 집합(맞춰 보기용). chunkId 순으로 끝까지 넘겨 읽는다(문서·청크 수 상한 없음). <b>색인이
   * 없으면 빈 값</b>(= 판단하지 않음 — 빈 표로 돌려주면 pgvector 의 모든 문서를 내리게 된다). 중간에 실패하면 예외(일부만 읽은 표를 쓰지 않는다).
   */
  public Optional<Map<String, DocumentState>> activeDocuments(Scope scope) {
    Map<String, Set<String>> hashes = new HashMap<>();
    Map<String, Set<String>> chunks = new HashMap<>();
    Object after = null;
    while (true) {
      Map<String, Object> body = new HashMap<>();
      body.put("size", PAGE);
      body.put("sort", List.of(Map.of("chunkId", "asc")));
      body.put("_source", List.of("chunkId", "documentId", "contentSha256"));
      body.put("query", Map.of("term", Map.of("status", "ACTIVE")));
      if (after != null) {
        body.put("search_after", List.of(after));
      }
      Optional<JsonNode> r = searchOrMissing(scope, body);
      if (r.isEmpty()) {
        return Optional.empty();
      }
      JsonNode hits = r.get().path("hits").path("hits");
      for (JsonNode h : hits) {
        JsonNode s = h.path("_source");
        String doc = s.path("documentId").asString();
        hashes.computeIfAbsent(doc, k -> new HashSet<>()).add(s.path("contentSha256").asString(""));
        chunks.computeIfAbsent(doc, k -> new HashSet<>()).add(s.path("chunkId").asString());
      }
      if (hits.size() < PAGE) {
        break;
      }
      after = hits.get(hits.size() - 1).path("sort").get(0).asString();
    }
    Map<String, DocumentState> out = new HashMap<>();
    for (var e : chunks.entrySet()) {
      out.put(e.getKey(), new DocumentState(hashes.get(e.getKey()), e.getValue(), false));
    }
    return Optional.of(out);
  }

  private static Map<String, Object> activeFilter(String documentId) {
    return Map.of(
        "bool",
        Map.of(
            "filter",
            List.of(
                Map.of("term", Map.of("documentId", documentId)),
                Map.of("term", Map.of("status", "ACTIVE")))));
  }

  /** 색인(별칭)이 없으면 빈 값. 그 밖의 실패는 예외 그대로. */
  private Optional<JsonNode> searchOrMissing(Scope scope, Object body) {
    try {
      return Optional.of(
          mapper.readTree(
              es.post()
                  .uri("/" + scope.alias() + "/_search")
                  .contentType(MediaType.APPLICATION_JSON)
                  .body(mapper.writeValueAsString(body))
                  .retrieve()
                  .body(String.class)));
    } catch (HttpClientErrorException.NotFound e) {
      return Optional.empty();
    }
  }
}
