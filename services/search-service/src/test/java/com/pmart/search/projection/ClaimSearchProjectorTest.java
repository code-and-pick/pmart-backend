package com.pmart.search.projection;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 클레임 검색 문서(2026-12-01 지시서 1011 클레임 연결) — 주문 사본으로 고객 범위를 잇고, 잇기 전에는 고객에게 숨긴다. */
class ClaimSearchProjectorTest {

  static final JsonMapper M = JsonMapper.builder().build();
  static final Instant NOW = Instant.parse("2026-12-01T09:00:00Z");

  static JsonNode item(int version, String state) {
    return M.readTree(
        """
        {"claimId":"CLM-1","claimSeq":1,"orderId":"ORD-1","type":"RETURN","state":"%s","reason":"DEFECT",
         "version":%d,"openedAt":"2026-11-30T01:00:00Z","returnDeadlineAt":"2026-12-07T01:00:00Z",
         "refundState":"NONE","lines":[{"orderLineId":"L1","sku":"E-1","productName":"두부","requestedQty":1,
         "decision":"PENDING"}]}
        """
            .formatted(state, version));
  }

  static final JsonNode ORDER =
      M.readTree(
          """
          {"orderId":"ORD-1","orderNumber":"12345678","visibility":"VISIBLE",
           "access":{"customerId":"CUS-1","centerIds":["MFC-1"]}}
          """);

  @Test
  void linkedClaimCopiesCustomerScopeFromOrder() {
    var d = ClaimSearchProjector.build(null, item(1, "REQUESTED"), ORDER, M, NOW);
    assertThat(d.path("linked").asBoolean()).isTrue();
    assertThat(d.path("visibility").asString()).isEqualTo("VISIBLE");
    assertThat(d.path("access").path("customerId").asString()).isEqualTo("CUS-1");
    assertThat(d.path("access").path("centerIds").get(0).asString()).isEqualTo("MFC-1");
    assertThat(d.path("orderNumber").asString()).isEqualTo("12345678");
    assertThat(d.path("lines").get(0).path("productName").asString()).isEqualTo("두부");
    assertThat(d.path("returnDeadlineAt").asString()).isEqualTo("2026-12-07T01:00:00Z");
    assertThat(d.toString()).doesNotContain("accountId", "reasonDetail");
  }

  @Test
  void withoutOrderCopyItWaitsHiddenFromCustomers() {
    var d = ClaimSearchProjector.build(null, item(1, "REQUESTED"), null, M, NOW);
    assertThat(d.path("linked").asBoolean()).isFalse();
    assertThat(d.path("visibility").asString()).isEqualTo("PENDING_LINK");
    assertThat(d.path("access").has("customerId")).isFalse();
    // 주문 사본이 생기면 같은 판이라도 다시 쓴다(연결이 바뀜)
    var linked = ClaimSearchProjector.build(d, d, ORDER, M, NOW);
    assertThat(linked).isNotNull();
    assertThat(linked.path("visibility").asString()).isEqualTo("VISIBLE");
  }

  @Test
  void hiddenOrderHidesItsClaims() {
    JsonNode hidden =
        M.readTree(
            "{\"orderId\":\"ORD-1\",\"visibility\":\"HIDDEN\",\"access\":{\"customerId\":\"CUS-1\"}}");
    assertThat(
            ClaimSearchProjector.build(null, item(1, "REQUESTED"), hidden, M, NOW)
                .path("visibility")
                .asString())
        .isEqualTo("HIDDEN");
  }

  @Test
  void olderOrSameVersionChangesNothing() {
    var v2 = ClaimSearchProjector.build(null, item(2, "APPROVED"), ORDER, M, NOW);
    assertThat(ClaimSearchProjector.build(v2, item(1, "REQUESTED"), ORDER, M, NOW)).isNull();
    assertThat(ClaimSearchProjector.build(v2, item(2, "APPROVED"), ORDER, M, NOW)).isNull();
    var v3 = ClaimSearchProjector.build(v2, item(3, "COMPLETED"), ORDER, M, NOW);
    assertThat(v3.path("state").asString()).isEqualTo("COMPLETED");
  }
}
