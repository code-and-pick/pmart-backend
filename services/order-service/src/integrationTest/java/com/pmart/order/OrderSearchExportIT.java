package com.pmart.order;

import static org.assertj.core.api.Assertions.assertThat;

import com.pmart.common.test.PostgresKafkaContainerSupport;
import com.pmart.common.test.TestJwtConfiguration;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatusCode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 검색 적재용 주문 내보내기(O-14, ADR-0103 D-1) — 키 커서로 빠짐·겹침 없이 넘기고, 민감정보(받는 사람·전화·주소·출입 메모·배송 메모·PG 거래번호·쇼핑
 * 주소 ID)는 응답 어디에도 없다. 숨김·배송 짝·행 수량을 싣고, 이벤트를 새로 쓰지 않는다.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "spring.main.banner-mode=off",
      "spring.security.oauth2.resourceserver.jwt.jwk-set-uri=http://localhost:1/jwks",
      "pmart.security.service-token.client-secret=export-test",
      "pmart.messaging.outbox.delete-after-insert=false"
    })
@Import(TestJwtConfiguration.class)
class OrderSearchExportIT extends PostgresKafkaContainerSupport {

  @Autowired JdbcTemplate jdbc;
  @Autowired ObjectMapper mapper;
  @org.springframework.boot.test.web.server.LocalServerPort int port;

  RestClient http() {
    return RestClient.builder()
        .baseUrl("http://localhost:" + port + "/api/v1")
        .defaultHeader("X-Source-System", "search-service")
        .defaultStatusHandler(HttpStatusCode::isError, (q, r) -> {})
        .build();
  }

  JsonNode page(String after, int size) throws Exception {
    var r =
        http()
            .get()
            .uri("/internal/order-search-exports?after={a}&size={s}", after, size)
            .retrieve()
            .toEntity(String.class);
    assertThat(r.getStatusCode().value()).as(r.getBody()).isEqualTo(200);
    return mapper.readTree(r.getBody());
  }

  @Test
  void pagesByKeyCursorWithoutSensitiveFields() throws Exception {
    String run = "ORD-EXP-" + UUID.randomUUID() + "-";
    for (int i = 1; i <= 5; i++) {
      order(run + i, i == 5 ? "COMPLETED" : "CONFIRMED");
    }
    jdbc.update(
        "UPDATE customer_order SET hidden_at = ? WHERE order_id = ?",
        Timestamp.from(Instant.parse("2026-11-30T08:00:00Z")),
        run + 5);
    jdbc.update(
        "INSERT INTO order_delivery (delivery_id, order_id, shipment_id, type, state, state_rank,"
            + " created_at, updated_at) VALUES (?,?,?,'NORMAL','DELIVERED',4,now(),now())",
        "DLV-" + run + 5,
        run + 5,
        "SHP-" + run + 5);
    int outboxBefore = jdbc.queryForObject("SELECT COUNT(*) FROM outbox_event", Integer.class);

    // 2건씩 넘긴다 — 이 시험의 주문만 모은다(같은 DB 의 다른 시험 주문은 run 접두어 밖)
    List<JsonNode> mine = new ArrayList<>();
    String after = run;
    for (int i = 0; i < 10 && after != null && after.startsWith(run); i++) {
      JsonNode p = page(after, 2);
      assertThat(p.path("asOf").asString()).isNotBlank();
      for (JsonNode it : p.path("items")) {
        if (it.path("orderId").asString().startsWith(run)) {
          mine.add(it);
        }
      }
      after = p.path("nextCursor").isNull() ? null : p.path("nextCursor").asString();
    }
    assertThat(mine)
        .extracting(n -> n.path("orderId").asString())
        .containsExactly(run + 1, run + 2, run + 3, run + 4, run + 5);

    JsonNode last = mine.get(4);
    assertThat(last.path("status").asString()).isEqualTo("COMPLETED");
    assertThat(last.path("accountId").asString()).isEqualTo("ACC-EXP");
    assertThat(last.path("mfcId").asString()).isEqualTo("MFC-EXP");
    assertThat(last.path("version").asInt()).isEqualTo(4);
    assertThat(last.path("totalAmount").asInt()).isEqualTo(24100);
    assertThat(last.path("hidden").asBoolean()).isTrue();
    assertThat(last.path("hiddenAt").asString()).startsWith("2026-11-30T08:00");
    assertThat(last.path("deliveryIds").get(0).asString()).isEqualTo("DLV-" + run + 5);
    JsonNode line = last.path("lines").get(0);
    assertThat(line.path("productName").asString()).isEqualTo("매운 라면");
    assertThat(line.path("originalQty").asInt()).isEqualTo(2);
    assertThat(line.path("unfulfilledQty").asInt()).isEqualTo(2);
    assertThat(mine.get(0).path("hidden").asBoolean()).isFalse();
    assertThat(mine.get(0).path("deliveryIds")).isEmpty();

    // 민감정보는 응답 어디에도 없다
    String all = mine.toString();
    assertThat(all)
        .doesNotContain(
            "홍길동",
            "010-1234-5678",
            "테헤란로",
            "1201호",
            "1234#",
            "문 앞에 두세요",
            "PG-SECRET",
            "ADDR-SECRET");
    assertThat(all)
        .doesNotContain("receiverName", "deliveryNote", "pgTransactionId", "shoppingAddressId");

    // 읽기만 — 이벤트를 새로 쓰지 않는다
    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM outbox_event", Integer.class))
        .isEqualTo(outboxBefore);
  }

  @Test
  void sizeOutOfRangeIs400() {
    var r =
        http()
            .get()
            .uri("/internal/order-search-exports?size=501")
            .retrieve()
            .toEntity(String.class);
    assertThat(r.getStatusCode().value()).isEqualTo(400);
  }

  private void order(String orderId, String status) {
    jdbc.update(
        "INSERT INTO customer_order (order_id, account_id, draft_id, mfc_id, status, version,"
            + " delivery_mode, out_of_stock_preference, shopping_address_id, quote_version,"
            + " price_version, item_amount, delivery_tip_base, delivery_tip, delivery_tip_reason,"
            + " bag_fee, total_amount, first_purchase_applied, weight_g, planned_shipments,"
            + " payment_attempt_id, pg_transaction_id, approved_amount, reservation_id, confirmed_at,"
            + " delivery_note)"
            + " VALUES (?,?,?,?,?,4,'SINGLE','CANCEL_ITEM','ADDR-SECRET',1,1,20000,4000,4000,'BASE',100,"
            + "24100,false,1000,1,'PAY-1','PG-SECRET',24100,'RSV-1',?,'문 앞에 두세요')",
        orderId,
        "ACC-EXP",
        "DRF-" + orderId,
        "MFC-EXP",
        status,
        Timestamp.from(Instant.now()));
    jdbc.update(
        "INSERT INTO customer_order_line (order_line_id, order_id, line_no, sku, units_per_sku,"
            + " quantity, unit_price, line_amount, weight_g, original_qty, unfulfilled_qty,"
            + " product_name) VALUES (?,?,1,'E-00000001',1,2,1000,2000,100,2,2,'매운 라면')",
        orderId + "-L1",
        orderId);
    jdbc.update(
        "INSERT INTO customer_order_shipping (order_id, road_address, detail_address, postal_code,"
            + " receiver_name, receiver_phone, entrance_method, entrance_note, lat, lng, captured_at)"
            + " VALUES (?, '서울 강남구 테헤란로 1', '1201호', '06000', '홍길동', '010-1234-5678',"
            + " 'PASSWORD', '1234#', 37.5, 127.0, now())",
        orderId);
  }
}
