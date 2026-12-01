package com.pmart.search.projection;

import java.time.Duration;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * claim-service 검색 적재용 내보내기(0.16.0) 읽기 — {@code GET /api/v1/internal/claim-search-exports}. 응답에는
 * 고객에게 보일 칸만 있다(claim-service 가 빼서 준다). 본문은 로그에 남기지 않는다.
 */
public class ClaimExportClient {

  private final RestClient claim;
  private final ObjectMapper mapper;

  public ClaimExportClient(RestClient.Builder builder, String claimBaseUrl, ObjectMapper mapper) {
    JdkClientHttpRequestFactory rf = new JdkClientHttpRequestFactory();
    rf.setReadTimeout(Duration.ofSeconds(30));
    this.claim = builder.clone().baseUrl(claimBaseUrl).requestFactory(rf).build();
    this.mapper = mapper;
  }

  /** 한 쪽(백필). */
  public JsonNode page(@Nullable String after, int size) {
    return mapper.readTree(
        claim
            .get()
            .uri(
                b -> {
                  b.path("/api/v1/internal/claim-search-exports").queryParam("size", size);
                  if (after != null) {
                    b.queryParam("after", after);
                  }
                  return b.build();
                })
            .retrieve()
            .body(String.class));
  }

  /** 지정한 클레임만(사건 뒤 지금 값). */
  public JsonNode byIds(List<String> claimIds) {
    return mapper.readTree(
        claim
            .get()
            .uri(
                b ->
                    b.path("/api/v1/internal/claim-search-exports")
                        .queryParam("claimIds", String.join(",", claimIds))
                        .build())
            .retrieve()
            .body(String.class));
  }
}
