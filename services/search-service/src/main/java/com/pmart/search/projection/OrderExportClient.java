package com.pmart.search.projection;

import java.time.Duration;
import org.jspecify.annotations.Nullable;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * order-service 검색 적재용 내보내기(O-14) 읽기 — {@code GET /api/v1/internal/order-search-exports}(내부 호출,
 * ADR-0026 — 토큰 없이 X-Source-System). 응답에는 민감정보가 없다(order-service 가 빼서 준다). 본문은 로그에 남기지 않는다.
 */
public class OrderExportClient {

  private final RestClient order;
  private final ObjectMapper mapper;

  public OrderExportClient(RestClient.Builder builder, String orderBaseUrl, ObjectMapper mapper) {
    JdkClientHttpRequestFactory rf = new JdkClientHttpRequestFactory();
    rf.setReadTimeout(Duration.ofSeconds(30));
    this.order = builder.clone().baseUrl(orderBaseUrl).requestFactory(rf).build();
    this.mapper = mapper;
  }

  /** 한 쪽. items·nextCursor·asOf. */
  public JsonNode page(@Nullable String after, int size) {
    String body =
        order
            .get()
            .uri(
                b -> {
                  b.path("/api/v1/internal/order-search-exports").queryParam("size", size);
                  if (after != null) {
                    b.queryParam("after", after);
                  }
                  return b.build();
                })
            .retrieve()
            .body(String.class);
    return mapper.readTree(body);
  }
}
