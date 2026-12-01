package com.pmart.hybridquery.infrastructure;

import com.pmart.common.web.ElasticsearchAccess;
import com.pmart.hybridquery.application.RagQueryProperties;
import java.net.http.HttpClient;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 주문 검색 색인 읽기(order-search — search-service 투영이 쓴다, ADR-0103 E-1). 읽기만, 같은 rag-query ES
 * 계정(2026-11-30 사용자 결정 — order-search* 읽기를 더함). 접근 범위 필터는 호출자({@link
 * com.pmart.hybridquery.domain.OrderScope})가 주고, 여기서는 그대로 모든 질의에 붙인다. 문서에는 민감정보가 없다(투영이 넣지 않는다). 응답
 * 칸은 화면에 필요한 것만 꺼낸다.
 */
@Component
public class EsOrders {

  /** 꺼내는 칸(access 는 범위 판정용이라 꺼내지 않는다). */
  static final List<String> SOURCE =
      List.of(
          "completedAt",
          "cancelledAt",
          "orderId",
          "orderNumber",
          "status",
          "arrivalWindow",
          "totalAmount",
          "confirmedAt",
          "lines.productName",
          "lines.qty",
          "indexedAt");

  private final RestClient es;
  private final ObjectMapper mapper;

  public EsOrders(
      RagQueryProperties props,
      ObjectMapper mapper,
      ElasticsearchAccess service,
      @Nullable SslBundles bundles) {
    this.mapper = mapper;
    ElasticsearchAccess access = ordersAccess(props, service);
    HttpClient http =
        access
            .applyTls(
                HttpClient.newBuilder()
                    .version(HttpClient.Version.HTTP_1_1)
                    .connectTimeout(props.timeout()),
                bundles)
            .build();
    JdkClientHttpRequestFactory rf = new JdkClientHttpRequestFactory(http);
    rf.setReadTimeout(props.timeout());
    this.es =
        access
            .applyAuth(RestClient.builder().requestFactory(rf).baseUrl(props.elasticsearchUrl()))
            .build();
  }

  /** 주문 전용 계정(설정이 있으면) — 비면 서비스 계정. 묶음 이름이 비면 서비스 것을 쓴다. */
  static ElasticsearchAccess ordersAccess(RagQueryProperties props, ElasticsearchAccess service) {
    ElasticsearchAccess own = props.orders() == null ? null : props.orders().elasticsearch();
    if (own == null || own.username() == null || own.username().isBlank()) {
      return service;
    }
    return new ElasticsearchAccess(
        own.username(),
        own.password(),
        own.sslBundle() == null ? service.sslBundle() : own.sslBundle());
  }

  /**
   * @param scope 접근 범위 필터(빈 목록 = 전체 — 운영 역할만)
   * @param orderNumber 있으면 그 주문번호만, 없으면 최근 주문(질문 낱말이 상품명에 맞으면 앞으로)
   * @return 찾은 문서(_source) — ES 장애는 예외(0건으로 바꾸지 않는다)
   */
  /** 최근 주문(BR-115 ⑦, 2026-12-01) — 범위 거르기만, 확정 시각 최근 순. ES 장애는 예외(빈 목록으로 바꾸지 않는다). */
  public List<JsonNode> recent(String alias, List<Map<String, Object>> scope, int size) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("size", size);
    body.put("_source", SOURCE);
    body.put("query", Map.of("bool", Map.of("filter", scope)));
    body.put("sort", List.of(Map.of("confirmedAt", Map.of("order", "desc", "missing", "_last"))));
    String raw =
        es.post()
            .uri("/" + alias + "/_search")
            .contentType(MediaType.APPLICATION_JSON)
            .body(mapper.writeValueAsString(body))
            .retrieve()
            .body(String.class);
    List<JsonNode> out = new ArrayList<>();
    for (JsonNode h : mapper.readTree(raw).path("hits").path("hits")) {
      out.add(h.path("_source"));
    }
    return out;
  }

  /** 클레임 색인 별칭(2026-12-01 지시서 1011 클레임 연결). */
  public static final String CLAIMS = "claim-search";

  /** 클레임 — 범위·조건 필터, 접수 최근 순. ES 장애는 예외(빈 목록으로 바꾸지 않는다). */
  public List<JsonNode> claims(List<Map<String, Object>> filter, int size) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("size", size);
    body.put("query", Map.of("bool", Map.of("filter", filter)));
    body.put("sort", List.of(Map.of("openedAt", Map.of("order", "desc", "missing", "_last"))));
    String raw =
        es.post()
            .uri("/" + CLAIMS + "/_search")
            .contentType(MediaType.APPLICATION_JSON)
            .body(mapper.writeValueAsString(body))
            .retrieve()
            .body(String.class);
    List<JsonNode> out = new ArrayList<>();
    for (JsonNode h : mapper.readTree(raw).path("hits").path("hits")) {
      out.add(h.path("_source"));
    }
    return out;
  }

  /** 한 쪽(지시서 1011 §7). 문서와 정렬 값(다음 쪽 search_after). */
  public record Hit(JsonNode source, JsonNode sort) {}

  static final List<String> LIST_SOURCE =
      List.of(
          "orderId",
          "orderNumber",
          "status",
          "confirmedAt",
          "totalAmount",
          "deliveryMode",
          "mfcName",
          "lines",
          "indexedAt");

  /**
   * 고객 주문 목록 한 쪽 — 확정 시각 내림차순, 같으면 orderId 내림차순(안정 정렬), search_after. 확정 시각 없는 문서(확정 전)는 거른다. ES
   * 장애는 예외(빈 목록으로 바꾸지 않는다).
   *
   * @param filter 범위·조건 필터(호출자가 고객 범위를 꼭 넣는다)
   * @param after 앞 쪽 마지막 정렬 값(첫 쪽 null)
   */
  public List<Hit> page(
      String alias, List<Map<String, Object>> filter, @Nullable List<Object> after, int size) {
    List<Object> f = new ArrayList<>(filter);
    f.add(Map.of("exists", Map.of("field", "confirmedAt")));
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("size", size);
    body.put("_source", LIST_SOURCE);
    body.put("query", Map.of("bool", Map.of("filter", f)));
    body.put(
        "sort", List.of(Map.of("confirmedAt", Map.of("order", "desc")), Map.of("orderId", "desc")));
    if (after != null) {
      body.put("search_after", after);
    }
    String raw =
        es.post()
            .uri("/" + alias + "/_search")
            .contentType(MediaType.APPLICATION_JSON)
            .body(mapper.writeValueAsString(body))
            .retrieve()
            .body(String.class);
    List<Hit> out = new ArrayList<>();
    for (JsonNode h : mapper.readTree(raw).path("hits").path("hits")) {
      out.add(new Hit(h.path("_source"), h.path("sort")));
    }
    return out;
  }

  public List<JsonNode> search(
      String alias,
      List<Map<String, Object>> scope,
      @Nullable String orderNumber,
      String question,
      int size) {
    List<Object> filter = new ArrayList<>(scope);
    Map<String, Object> bool = new LinkedHashMap<>();
    if (orderNumber != null) {
      filter.add(Map.of("term", Map.of("orderNumber", orderNumber)));
    } else {
      bool.put(
          "should",
          List.of(
              Map.of(
                  "nested",
                  Map.of(
                      "path",
                      "lines",
                      "query",
                      Map.of("match", Map.of("lines.productName", question)),
                      "score_mode",
                      "max"))));
    }
    bool.put("filter", filter);
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("size", size);
    body.put("_source", SOURCE);
    body.put("query", Map.of("bool", bool));
    body.put(
        "sort",
        List.of(
            Map.of("_score", "desc"),
            Map.of("confirmedAt", Map.of("order", "desc", "missing", "_last"))));
    String raw =
        es.post()
            .uri("/" + alias + "/_search")
            .contentType(MediaType.APPLICATION_JSON)
            .body(mapper.writeValueAsString(body))
            .retrieve()
            .body(String.class);
    List<JsonNode> out = new ArrayList<>();
    for (JsonNode h : mapper.readTree(raw).path("hits").path("hits")) {
      out.add(h.path("_source"));
    }
    return out;
  }
}
