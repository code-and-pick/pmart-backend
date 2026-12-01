package com.pmart.mfc.inventory;

import static org.assertj.core.api.Assertions.assertThat;

import com.pmart.common.test.EventEnvelopeFixtures;
import com.pmart.common.test.PostgresKafkaContainerSupport;
import com.pmart.common.test.TestJwt;
import com.pmart.common.test.TestJwtConfiguration;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 재고 원장·예약(S1 a, ADR-0040): 수령 전기(receiptId 멱등, E 없음) → 검수·적치(executionId 멱등, 적치 뒤 E) → 가용 → 예약
 * all-or-nothing·동시 경합(TC-09)·LOT 조각(FEFO·최소 잔여일) → 같은 키 재생 → 확정·해제 → 만료 작업(InventoryHoldExpired
 * Outbox). 실제 PostgreSQL·Kafka, 시험 서비스 토큰.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "spring.main.banner-mode=off",
      "spring.security.oauth2.resourceserver.jwt.jwk-set-uri=http://localhost:1/jwks",
      "pmart.messaging.outbox.delete-after-insert=false",
      "pmart.inventory.hold-expiry-interval=PT1S",
      "pmart.inventory.dummy-sku-size=true"
    })
@Import(TestJwtConfiguration.class)
class StockReservationFlowIT extends PostgresKafkaContainerSupport {

  static final String INBOUND = TestJwt.service("mfc-inbound-service");
  static final String ORCH = TestJwt.service("order-orchestration-service");

  @LocalServerPort int port;
  @Autowired JdbcTemplate jdbc;
  @Autowired ObjectMapper mapper;
  @Autowired KafkaTemplate<String, String> kafka;
  @Autowired com.pmart.mfc.inventory.application.BlockedResecurer blockedResecurer;
  @Autowired com.pmart.mfc.inventory.application.SnapshotPublisher snapshots;
  @Autowired com.pmart.mfc.inventory.application.AvailabilityPublisher availabilityPublisher;
  @Autowired com.pmart.mfc.inventory.application.UnshippableLotScan unshippableScan;
  @Autowired com.pmart.mfc.inventory.application.LotSaleHoldService lotSaleHolds;
  @Autowired com.pmart.mfc.inventory.application.HighTurnoverRanking highTurnoverRanking;

  RestClient http;
  String mfc;

  @BeforeEach
  void setUp() {
    http =
        RestClient.builder()
            .baseUrl("http://localhost:" + port + "/api/v1")
            .defaultStatusHandler(HttpStatusCode::isError, (q, r) -> {})
            .build();
    mfc = "MFC-IT-" + UUID.randomUUID().toString().substring(0, 8);
    // 위치는 mfc-location 사건(MfcLocationStateChanged)으로 들어온다
    location("RCV-DOCK", "RECEIVING", "AMBIENT", "ACTIVE", 1);
    location("A-01-01", "STORAGE", "AMBIENT", "ACTIVE", 1);
    location("C-01-01", "STORAGE", "CHILLED", "ACTIVE", 1);
    awaitLocations(3);
  }

  void location(String code, String zone, String temp, String state, int version) {
    String id = "LOC-" + mfc + "-" + code;
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("locationId", id);
    payload.put("mfcId", mfc);
    payload.put("locationCode", code);
    payload.put("zone", zone);
    payload.put("temperatureZone", temp);
    payload.put("state", state);
    payload.put("version", version);
    String json =
        EventEnvelopeFixtures.envelope("MfcLocationStateChanged")
            .from("mfc-location-service")
            .aggregate("Location", id, version)
            .payload(payload)
            .buildJson();
    kafka.send("mfc.location.v1", id, json).join();
  }

  /** 치수·고회전이 있는 위치(재고 이동 용량·규칙 시험). */
  void shelf(String code, String zone, int w, int d, int h, boolean highTurnover) {
    shelf(code, zone, w, d, h, highTurnover, null);
  }

  void shelf(
      String code, String zone, int w, int d, int h, boolean highTurnover, String categoryId) {
    shelf(code, zone, w, d, h, highTurnover, categoryId, false);
  }

  /** 보충재고 칸(R-30, mfc-location 0.9.0 reserveStock) — 보관 구역, 상온. */
  void reserveShelf(String code, int w, int d, int h) {
    shelf(code, "STORAGE", w, d, h, false, null, true);
  }

  void shelf(
      String code,
      String zone,
      int w,
      int d,
      int h,
      boolean highTurnover,
      String categoryId,
      boolean reserveStock) {
    shelf(code, zone, "AMBIENT", w, d, h, highTurnover, categoryId, reserveStock);
  }

  void shelf(
      String code,
      String zone,
      String temperatureZone,
      int w,
      int d,
      int h,
      boolean highTurnover,
      String categoryId,
      boolean reserveStock) {
    String id = "LOC-" + mfc + "-" + code;
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("locationId", id);
    payload.put("mfcId", mfc);
    payload.put("locationCode", code);
    payload.put("zone", zone);
    payload.put("temperatureZone", temperatureZone);
    payload.put("state", "ACTIVE");
    payload.put("version", 1);
    payload.put("highTurnover", highTurnover);
    payload.put("widthMm", w);
    payload.put("depthMm", d);
    payload.put("heightMm", h);
    payload.put("categoryId", categoryId);
    payload.put("reserveStock", reserveStock);
    String json =
        EventEnvelopeFixtures.envelope("MfcLocationStateChanged")
            .from("mfc-location-service")
            .aggregate("Location", id, 1)
            .payload(payload)
            .buildJson();
    kafka.send("mfc.location.v1", id, json).join();
  }

  void awaitLocations(int count) {
    awaitSql("SELECT count(*) FROM location_projection WHERE mfc_id = '" + mfc + "'", count);
  }

  void awaitSql(String sql, int expected) {
    Instant until = Instant.now().plus(Duration.ofSeconds(30));
    while (Instant.now().isBefore(until)) {
      Integer n = jdbc.queryForObject(sql, Integer.class);
      if (n != null && n == expected) {
        return;
      }
      try {
        Thread.sleep(200);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        return;
      }
    }
    assertThat(jdbc.queryForObject(sql, Integer.class)).isEqualTo(expected);
  }

  record Res(int status, JsonNode body) {}

  Res post(String token, String source, String path, String key, Object body) {
    var e =
        http.post()
            .uri(path)
            .headers(
                h -> {
                  h.setBearerAuth(token);
                  h.set("Idempotency-Key", key);
                  h.set("X-Source-System", source);
                })
            .contentType(MediaType.APPLICATION_JSON)
            .body(body)
            .retrieve()
            .toEntity(String.class);
    return new Res(e.getStatusCode().value(), read(e.getBody()));
  }

  Res get(String token, String path) {
    var e =
        http.get().uri(path).headers(h -> h.setBearerAuth(token)).retrieve().toEntity(String.class);
    return new Res(e.getStatusCode().value(), read(e.getBody()));
  }

  JsonNode read(String body) {
    return mapper.readTree(body == null || body.isBlank() ? "{}" : body);
  }

  static String newSku() {
    return "E-" + String.format("%08d", ThreadLocalRandom.current().nextInt(1, 99_999_999));
  }

  /** 센터 취급 ON(이 서비스 표 — 시험 준비). */
  void handlingOn(String sku) {
    jdbc.update(
        "INSERT INTO center_sku_handling (center_id, sku, handling_enabled, changed_by, updated_at,"
            + " row_version) VALUES (?,?,true,'it',now(),1)",
        mfc,
        sku);
  }

  /** SKU 투영(상품 이벤트 대신 시험 준비) — 보관 유형. */
  void projection(String sku, String storageType) {
    jdbc.update(
        "INSERT INTO sku_projection (sku, unit_type, storage_type, state, product_version, updated_at)"
            + " VALUES (?, 'E', ?, 'ACTIVE', 1, now()) ON CONFLICT (sku) DO NOTHING",
        sku,
        storageType);
  }

  /**
   * IV-8(2026-11-26): CDC 이관 수령(fromCdc 있음)은 MfcReceiptPosted 를 한 번 낸다 — 줄 lot 은 CDC 출발
   * LOT(sourceLotRef) 그대로, receivedQty = 정상 + 격리 + 미판정. 같은 receiptId 재전송은 사건을 더 내지 않고, fromCdc 없는
   * 수령은 내지 않는다.
   */
  @Test
  void cdcTransferReceiptPublishesMfcReceiptPostedOnce() {
    String sku = newSku();
    projection(sku, "AMBIENT");
    String receiptId = "RCV-TRF-" + UUID.randomUUID();
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("receiptId", receiptId);
    body.put("trfId", "TRF-IT-1");
    body.put("departureId", "DEP-IT-1");
    body.put("mfcId", mfc);
    body.put("fromCdc", "CDC01");
    body.put("lines", List.of(line(sku, 4, 1, "CDC-LOT-7", "2027-01-31")));
    assertThat(postReceipt(UUID.randomUUID().toString(), body).status()).isEqualTo(201);
    assertThat(postReceipt(UUID.randomUUID().toString(), body).status()).isEqualTo(201);
    List<String> events =
        jdbc.queryForList(
            "SELECT payload::text FROM outbox_event WHERE type = 'MfcReceiptPosted' AND"
                + " aggregateid = ?",
            String.class,
            receiptId);
    assertThat(events).hasSize(1);
    JsonNode payload = read(events.get(0)).path("payload");
    assertThat(payload.path("trfId").asString()).isEqualTo("TRF-IT-1");
    assertThat(payload.path("departureId").asString()).isEqualTo("DEP-IT-1");
    assertThat(payload.path("fromCdc").asString()).isEqualTo("CDC01");
    assertThat(payload.path("receivedQty").asInt()).isEqualTo(5);
    assertThat(payload.path("postingId").asString()).isEqualTo(payload.path("commitId").asString());
    assertThat(payload.path("lines").path(0).path("lot").asString()).isEqualTo("CDC-LOT-7");
    assertThat(payload.path("lines").path(0).path("normalQty").asInt()).isEqualTo(4);
    assertThat(payload.path("lines").path(0).path("quarantinedQty").asInt()).isEqualTo(1);

    String plain = "RCV-" + UUID.randomUUID();
    assertThat(postReceipt(UUID.randomUUID().toString(), receipt(plain, sku, 2, 0)).status())
        .isEqualTo(201);
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM outbox_event WHERE type = 'MfcReceiptPosted' AND"
                    + " aggregateid = ?",
                Integer.class,
                plain))
        .isZero();
  }

  static Map<String, Object> line(
      String sku, int normal, int quarantined, String lotRef, String expiry) {
    Map<String, Object> line = new LinkedHashMap<>();
    line.put("sku", sku);
    line.put("normalQty", normal);
    line.put("quarantinedQty", quarantined);
    line.put("pendingQty", 0);
    line.put("toLocationCode", "RCV-DOCK");
    if (lotRef != null) {
      line.put("sourceLotRef", lotRef);
    }
    if (expiry != null) {
      line.put("expiryDate", expiry);
    }
    return line;
  }

  Map<String, Object> receipt(String receiptId, String sku, int normal, int quarantined) {
    return receiptOf(receiptId, List.of(line(sku, normal, quarantined, null, null)));
  }

  Map<String, Object> receiptOf(String receiptId, List<Map<String, Object>> lines) {
    return Map.of(
        "receiptId",
        receiptId,
        "trfId",
        "INITIAL-AP-1",
        "departureId",
        "INITIAL",
        "mfcId",
        mfc,
        "lines",
        lines);
  }

  Res postReceipt(String key, Map<String, Object> body) {
    return post(INBOUND, "mfc-inbound-service", "/internal/receipts", key, body);
  }

  Res execute(String type, String fromLoc, String toLoc, List<Map<String, Object>> lines) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("executionType", type);
    body.put("mfcId", mfc);
    body.put("taskId", "TSK-" + UUID.randomUUID());
    body.put("executionId", "EXE-" + UUID.randomUUID());
    body.put("fromLocation", fromLoc);
    if (toLoc != null) {
      body.put("toLocation", toLoc);
    }
    body.put("lines", lines);
    return post(
        INBOUND,
        "mfc-inbound-service",
        "/internal/task-executions",
        UUID.randomUUID().toString(),
        body);
  }

  /** 수령 → 수령 결과의 lotId 로 정상분 검수(NORMAL) → 선반 적치. 적치 뒤에만 판매 가능(E). */
  void stocked(String receiptId, List<Map<String, Object>> lines) {
    for (Map<String, Object> l : lines) {
      projection((String) l.get("sku"), "AMBIENT");
    }
    Res r = postReceipt(UUID.randomUUID().toString(), receiptOf(receiptId, lines));
    assertThat(r.status()).isEqualTo(201);
    JsonNode result = get(INBOUND, "/internal/receipts/" + receiptId).body();
    for (JsonNode l : result.path("lines")) {
      int normal = l.path("normalQty").asInt();
      if (normal == 0) {
        continue;
      }
      var el =
          List.<Map<String, Object>>of(
              Map.of(
                  "sku",
                  l.path("sku").asString(),
                  "lotId",
                  l.path("lotId").asString(),
                  "qty",
                  normal,
                  "resultQuality",
                  "NORMAL"));
      assertThat(execute("INSPECT", "RCV-DOCK", null, el).status()).isEqualTo(201);
      var pl =
          List.<Map<String, Object>>of(
              Map.of(
                  "sku",
                  l.path("sku").asString(),
                  "lotId",
                  l.path("lotId").asString(),
                  "qty",
                  normal));
      String shelf =
          "CHILLED"
                  .equals(
                      jdbc.queryForObject(
                          "SELECT storage_type FROM sku_projection WHERE sku = ?",
                          String.class,
                          l.path("sku").asString()))
              ? "C-01-01"
              : "A-01-01";
      assertThat(execute("PUTAWAY", "RCV-DOCK", shelf, pl).status()).isEqualTo(201);
    }
  }

  void stocked(String sku, int normal) {
    stocked("RCV-" + UUID.randomUUID(), List.of(line(sku, normal, 0, null, null)));
  }

  Map<String, Object> reserveBody(String orderId, Map<String, Integer> lines) {
    List<Map<String, Object>> ls = new ArrayList<>();
    lines.forEach((s, q) -> ls.add(Map.of("sku", s, "qty", q)));
    return Map.of("orderId", orderId, "mfcId", mfc, "lines", ls);
  }

  Res reserve(String key, Map<String, Object> body) {
    return post(ORCH, "order-orchestration-service", "/internal/reservations", key, body);
  }

  JsonNode availability(String sku) {
    Res r = get(ORCH, "/internal/availability?mfcId=" + mfc + "&sku=" + sku);
    assertThat(r.status()).isEqualTo(200);
    return r.body().path("items").path(0);
  }

  @Test
  void receiptIsPostedOnceAndFeedsAvailability() {
    String sku = newSku();
    String receiptId = "RCV-" + UUID.randomUUID();

    // 정상 5, 격리 1 → H6 Q1 E5
    Res first = postReceipt(UUID.randomUUID().toString(), receipt(receiptId, sku, 5, 1));
    assertThat(first.status()).isEqualTo(201);
    assertThat(first.body().path("status").asString()).isEqualTo("APPLIED");
    String commitId = first.body().path("resultId").asString();
    assertThat(commitId).startsWith("CMT-");
    assertThat(first.body().path("appliedQty").asInt()).isEqualTo(6);

    // 같은 receiptId·같은 내용 → 다른 키여도 같은 commitId, 이중 계상 없음
    Res again = postReceipt(UUID.randomUUID().toString(), receipt(receiptId, sku, 5, 1));
    assertThat(again.status()).isEqualTo(201);
    assertThat(again.body().path("resultId").asString()).isEqualTo(commitId);
    // 같은 키·같은 본문 → 저장 결과 재생
    String key = UUID.randomUUID().toString();
    Res k1 = postReceipt(key, receipt("RCV-" + UUID.randomUUID(), sku, 1, 0));
    // 다른 receiptId 를 같은 키로 → 409 IDEMPOTENCY_CONFLICT
    assertThat(postReceipt(key, receipt("RCV-" + UUID.randomUUID(), sku, 1, 0)).status())
        .isEqualTo(409);
    assertThat(k1.status()).isEqualTo(201);
    // 같은 receiptId·다른 내용 → 409 RECEIPT_ALREADY_POSTED
    Res conflict = postReceipt(UUID.randomUUID().toString(), receipt(receiptId, sku, 4, 1));
    assertThat(conflict.status()).isEqualTo(409);
    assertThat(conflict.body().path("code").asString()).isEqualTo("RECEIPT_ALREADY_POSTED");

    // 수령만으로는 판매 가능(E) 0 — 검수·적치 전(IV-02)
    JsonNode a = availability(sku);
    assertThat(a.path("onHand").asInt()).isEqualTo(7);
    assertThat(a.path("quarantined").asInt()).isEqualTo(1);
    assertThat(a.path("sellable").asInt()).isZero();
    assertThat(a.path("available").asInt()).isZero();
    assertThat(a.path("handlingEnabled").asBoolean()).isFalse();

    // 수령 결과: 줄별 inventory lotId(상류 표기·기한 없음 → 추적 미확인 LOT)
    Res result = get(INBOUND, "/internal/receipts/" + receiptId);
    assertThat(result.status()).isEqualTo(200);
    String lotId = result.body().path("lines").path(0).path("lotId").asString();
    assertThat(lotId).startsWith("LOT-");
    assertThat(get(INBOUND, "/internal/receipts/RCV-none").status()).isEqualTo(404);

    // 검수 정상 5 → 아직 E 0(적치 대기), 적치 → E 5
    var inspectLines =
        List.<Map<String, Object>>of(
            Map.of("sku", sku, "lotId", lotId, "qty", 5, "resultQuality", "NORMAL"));
    Res inspected = execute("INSPECT", "RCV-DOCK", null, inspectLines);
    assertThat(inspected.status()).isEqualTo(201);
    assertThat(availability(sku).path("sellable").asInt()).isZero();
    // 검수 대기 잔량보다 많이 → 422(위치 잔량 부족)
    var tooMany =
        List.<Map<String, Object>>of(
            Map.of("sku", sku, "lotId", lotId, "qty", 1, "resultQuality", "NORMAL"));
    assertThat(execute("INSPECT", "RCV-DOCK", null, tooMany).status()).isEqualTo(422);
    var putLines = List.<Map<String, Object>>of(Map.of("sku", sku, "lotId", lotId, "qty", 5));
    // 보관 유형을 모르면 적치 CONFIG_REQUIRED, 온도대가 다르면 409, 수령 구역에 적치하면 409
    Res noType = execute("PUTAWAY", "RCV-DOCK", "A-01-01", putLines);
    assertThat(noType.status()).isEqualTo(422);
    assertThat(noType.body().path("code").asString()).isEqualTo("CONFIG_REQUIRED");
    projection(sku, "AMBIENT");
    Res wrongTemp = execute("PUTAWAY", "RCV-DOCK", "C-01-01", putLines);
    assertThat(wrongTemp.status()).isEqualTo(409);
    assertThat(wrongTemp.body().path("code").asString()).isEqualTo("TEMPERATURE_ZONE_MISMATCH");
    assertThat(execute("PUTAWAY", "RCV-DOCK", "RCV-DOCK", putLines).body().path("code").asString())
        .isEqualTo("LOCATION_ZONE_MISMATCH");
    Res put = execute("PUTAWAY", "RCV-DOCK", "A-01-01", putLines);
    assertThat(put.status()).isEqualTo(201);
    a = availability(sku);
    assertThat(a.path("onHand").asInt()).isEqualTo(7);
    assertThat(a.path("sellable").asInt()).isEqualTo(5);
    assertThat(a.path("available").asInt()).isEqualTo(5);
    // 적치 원장: 수령 위치 −5, 선반 +5(E+5)
    JsonNode putCommit =
        get(INBOUND, "/internal/commits/" + put.body().path("resultId").asString()).body();
    assertThat(putCommit.path("commitType").asString()).isEqualTo("TASK_EXECUTION");
    assertThat(putCommit.path("entries").toString()).contains("A-01-01").contains("STORED");
    // 다른 SKU 의 lotId → 400, 예약 없는 PICK → 400(6b: 예약·주문 줄 필수), MOVE 는 아직 501
    var wrongLot = List.<Map<String, Object>>of(Map.of("sku", newSku(), "lotId", lotId, "qty", 1));
    assertThat(execute("PUTAWAY", "RCV-DOCK", "A-01-01", wrongLot).status()).isEqualTo(400);
    assertThat(execute("PICK", "A-01-01", "WORK-1", putLines).status()).isEqualTo(400);
    // MOVE 는 취소 복귀만(ADR-0046) — 등록 안 된 목적지는 422
    assertThat(execute("MOVE", "A-01-01", "WORK-1", putLines).status()).isEqualTo(422);
    // 원장 행이 없는 SKU 는 0
    assertThat(availability(newSku()).path("available").asInt()).isZero();

    // 전기 조회
    Res commit = get(INBOUND, "/internal/commits/" + commitId);
    assertThat(commit.status()).isEqualTo(200);
    assertThat(commit.body().path("commitType").asString()).isEqualTo("TIN");
    assertThat(commit.body().path("sourceRef").asString()).isEqualTo(receiptId);
    assertThat(commit.body().path("entries")).hasSize(3); // 검수 대기 H+5, 격리 H+1·Q+1

    // 수령 위치: 미등록 422, 선반 구역 409, 폐쇄 409
    Map<String, Object> badLine = line(sku, 1, 0, null, null);
    badLine.put("toLocationCode", "NOWHERE");
    Res unknown =
        postReceipt(
            UUID.randomUUID().toString(), receiptOf("RCV-" + UUID.randomUUID(), List.of(badLine)));
    assertThat(unknown.status()).isEqualTo(422);
    assertThat(unknown.body().path("code").asString()).isEqualTo("LOCATION_NOT_REGISTERED");
    badLine.put("toLocationCode", "A-01-01");
    assertThat(
            postReceipt(
                    UUID.randomUUID().toString(),
                    receiptOf("RCV-" + UUID.randomUUID(), List.of(badLine)))
                .body()
                .path("code")
                .asString())
        .isEqualTo("LOCATION_ZONE_MISMATCH");
    location("RCV-DOCK", "RECEIVING", "AMBIENT", "CLOSED", 2);
    awaitSql(
        "SELECT count(*) FROM location_projection WHERE mfc_id = '"
            + mfc
            + "' AND state = 'CLOSED'",
        1);
    location("RCV-DOCK", "RECEIVING", "AMBIENT", "ACTIVE", 1); // 오래된 버전은 무시
    Res closed =
        postReceipt(UUID.randomUUID().toString(), receipt("RCV-" + UUID.randomUUID(), sku, 1, 0));
    assertThat(closed.status()).isEqualTo(409);
    assertThat(closed.body().path("code").asString()).isEqualTo("LOCATION_CLOSED");

    // 운영자·고객 토큰은 /internal 403
    assertThat(
            post(
                    TestJwt.operator("op", List.of(), List.of(mfc)),
                    "backoffice-web",
                    "/internal/receipts",
                    UUID.randomUUID().toString(),
                    receipt("RCV-" + UUID.randomUUID(), sku, 1, 0))
                .status())
        .isEqualTo(403);
  }

  @Test
  void reserveIsAllOrNothingAndReplayable() {
    String a = newSku();
    String b = newSku();
    handlingOn(a);
    stocked(a, 5);

    // 취급 OFF SKU 포함 → 422 SKU_NOT_HANDLED
    Res off = reserve(UUID.randomUUID().toString(), reserveBody("ORD-1", Map.of(a, 1, b, 1)));
    assertThat(off.status()).isEqualTo(422);
    assertThat(off.body().path("code").asString()).isEqualTo("SKU_NOT_HANDLED");
    assertThat(off.body().path("details").path(0).path("field").asString()).isEqualTo(b);

    // 취급 ON 이지만 재고 0 인 b 포함 → 전체 거절, a 도 확보 0
    handlingOn(b);
    Res shortB = reserve(UUID.randomUUID().toString(), reserveBody("ORD-2", Map.of(a, 1, b, 1)));
    assertThat(shortB.status()).isEqualTo(422);
    assertThat(shortB.body().path("code").asString()).isEqualTo("INSUFFICIENT_STOCK");
    assertThat(shortB.body().path("details").path(0).path("field").asString()).isEqualTo(b);
    assertThat(shortB.body().path("details").path(0).path("reason").asString())
        .isEqualTo("requestedQty=1;availableQty=0");
    assertThat(availability(a).path("reserved").asInt()).isZero();

    // TC-09 별도 시험: 같은 SKU 두 행 3+3 = 6 > A5 → 전체 거절
    List<Map<String, Object>> dup = List.of(Map.of("sku", a, "qty", 3), Map.of("sku", a, "qty", 3));
    Res dupRes =
        reserve(
            UUID.randomUUID().toString(), Map.of("orderId", "ORD-3", "mfcId", mfc, "lines", dup));
    assertThat(dupRes.status()).isEqualTo(422);
    assertThat(dupRes.body().path("details").path(0).path("reason").asString())
        .isEqualTo("requestedQty=6;availableQty=5");

    // 성공 → R4/A1, 같은 키·같은 본문 재전송 → 같은 결과, R 변화 0
    String key = UUID.randomUUID().toString();
    Res ok = reserve(key, reserveBody("ORD-4", Map.of(a, 4)));
    assertThat(ok.status()).isEqualTo(201);
    String reservationId = ok.body().path("resultId").asString();
    assertThat(reservationId).startsWith("RSV-");
    Res replay = reserve(key, reserveBody("ORD-4", Map.of(a, 4)));
    assertThat(replay.status()).isEqualTo(201);
    assertThat(replay.body()).isEqualTo(ok.body());
    assertThat(availability(a).path("reserved").asInt()).isEqualTo(4);
    assertThat(availability(a).path("available").asInt()).isEqualTo(1);
    // 같은 키·다른 본문 → 409
    assertThat(reserve(key, reserveBody("ORD-4", Map.of(a, 1))).status()).isEqualTo(409);

    // 조회
    Res rv = get(ORCH, "/internal/reservations/" + reservationId);
    assertThat(rv.status()).isEqualTo(200);
    assertThat(rv.body().path("state").asString()).isEqualTo("HELD");
    assertThat(rv.body().path("orderId").asString()).isEqualTo("ORD-4");
    assertThat(rv.body().path("parts").path(0).path("qty").asInt()).isEqualTo(4);
    assertThat(rv.body().path("parts").path(0).path("lotId").asString()).startsWith("LOT-");
    assertThat(rv.body().path("parts").path(0).path("state").asString()).isEqualTo("HELD");
    assertThat(rv.body().path("expiresAt").isNull()).isFalse();
    assertThat(get(ORCH, "/internal/reservations/RSV-none").status()).isEqualTo(404);

    // 원결과 조회: 예약 요청 → APPLIED + commitId, 거절된 요청 → 404
    Res req = get(ORCH, "/internal/requests/" + key);
    assertThat(req.status()).isEqualTo(200);
    assertThat(req.body().path("applyStatus").asString()).isEqualTo("APPLIED");
    assertThat(req.body().path("commitId").asString()).startsWith("CMT-");
    assertThat(req.body().path("appliedQty").asInt()).isEqualTo(4);
    assertThat(get(ORCH, "/internal/requests/" + UUID.randomUUID()).status()).isEqualTo(404);

    // 확정: 다른 주문 → 409, 낡은 버전 → 409, 정상 → CONFIRMED(만료 시각 지움), 재확정 → 변화 없는 성공
    String confirmPath = "/internal/reservations/" + reservationId + "/confirmations";
    assertThat(
            post(
                    ORCH,
                    "order-orchestration-service",
                    confirmPath,
                    UUID.randomUUID().toString(),
                    Map.of("orderId", "ORD-X"))
                .status())
        .isEqualTo(409);
    Res confirmed =
        post(
            ORCH,
            "order-orchestration-service",
            confirmPath,
            UUID.randomUUID().toString(),
            Map.of("orderId", "ORD-4", "paymentAttemptId", "PAY-1"));
    assertThat(confirmed.status()).isEqualTo(200);
    assertThat(confirmed.body().path("version").asInt()).isEqualTo(2);
    assertThat(confirmed.body().path("appliedQty").asInt()).isEqualTo(4);
    Res reconfirm =
        post(
            ORCH,
            "order-orchestration-service",
            confirmPath,
            UUID.randomUUID().toString(),
            Map.of("orderId", "ORD-4"));
    assertThat(reconfirm.status()).isEqualTo(200);
    assertThat(reconfirm.body().path("appliedQty").asInt()).isZero();
    JsonNode afterConfirm = get(ORCH, "/internal/reservations/" + reservationId).body();
    assertThat(afterConfirm.path("state").asString()).isEqualTo("CONFIRMED");
    assertThat(afterConfirm.path("expiresAt").isNull()).isTrue();
    assertThat(afterConfirm.path("parts").path(0).path("state").asString()).isEqualTo("CONFIRMED");
    assertThat(availability(a).path("reserved").asInt()).isEqualTo(4);

    // 부분 해제 → 422, 전량 해제 → A 복구, 재해제 → 변화 없는 성공, 해제 후 확정 → 409
    String releasePath = "/internal/reservations/" + reservationId + "/releases";
    Res partial =
        post(
            ORCH,
            "order-orchestration-service",
            releasePath,
            UUID.randomUUID().toString(),
            Map.of("reason", "CANCEL_BEFORE_PICK", "lines", List.of(Map.of("sku", a, "qty", 1))));
    assertThat(partial.status()).isEqualTo(422);
    assertThat(partial.body().path("code").asString()).isEqualTo("PARTIAL_RELEASE_NOT_SUPPORTED");
    Res released =
        post(
            ORCH,
            "order-orchestration-service",
            releasePath,
            UUID.randomUUID().toString(),
            Map.of("reason", "CANCEL_BEFORE_PICK"));
    assertThat(released.status()).isEqualTo(200);
    assertThat(released.body().path("appliedQty").asInt()).isEqualTo(4);
    assertThat(availability(a).path("reserved").asInt()).isZero();
    assertThat(availability(a).path("available").asInt()).isEqualTo(5);
    Res rerelease =
        post(
            ORCH,
            "order-orchestration-service",
            releasePath,
            UUID.randomUUID().toString(),
            Map.of("reason", "SAGA_COMPENSATION"));
    assertThat(rerelease.status()).isEqualTo(200);
    assertThat(rerelease.body().path("appliedQty").asInt()).isZero();
    // 해제가 실제로 바뀐 한 번만 InventoryReleased(2026-11-08)
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM outbox_event WHERE type = 'InventoryReleased' AND aggregateid = ?"
                    + " AND payload #>> '{payload,reason}' = 'CANCEL_BEFORE_PICK'",
                Integer.class,
                reservationId))
        .isEqualTo(1);
    assertThat(availability(a).path("available").asInt()).isEqualTo(5);
    Res confirmReleased =
        post(
            ORCH,
            "order-orchestration-service",
            confirmPath,
            UUID.randomUUID().toString(),
            Map.of("orderId", "ORD-4", "paymentAttemptId", "PAY-2"));
    assertThat(confirmReleased.status()).isEqualTo(409);
    assertThat(confirmReleased.body().path("code").asString()).isEqualTo("INVALID_STATE");
  }

  @Test
  void reservationSplitsLinesAcrossLotsFefoAndRespectsMinimumRemainingDays() {
    // 냉장 우유(최소 잔여일 2일): 기한 +1일 3개, +3일 2개, +10일 5개 / 배송 약속일 = 오늘
    String milk = newSku();
    handlingOn(milk);
    projection(milk, "CHILLED");
    java.time.LocalDate today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Seoul"));
    stocked(
        "RCV-" + UUID.randomUUID(),
        List.of(
            line(milk, 3, 0, "M-OLD", today.plusDays(1).toString()),
            line(milk, 2, 0, "M-MID", today.plusDays(3).toString()),
            line(milk, 5, 0, "M-NEW", today.plusDays(10).toString())));
    assertThat(availability(milk).path("available").asInt()).isEqualTo(10);

    // 4개 → 기한 +1일 LOT 은 최소 잔여일 미달로 제외, +3일 2개 + +10일 2개(줄당 LOT 수 제한 없음)
    Res ok =
        reserve(
            UUID.randomUUID().toString(),
            Map.of(
                "orderId",
                "ORD-FEFO",
                "mfcId",
                mfc,
                "lines",
                List.of(Map.of("orderLineId", "L1", "sku", milk, "qty", 4))));
    assertThat(ok.status()).isEqualTo(201);
    JsonNode parts =
        get(ORCH, "/internal/reservations/" + ok.body().path("resultId").asString())
            .body()
            .path("parts");
    assertThat(parts).hasSize(2);
    assertThat(parts.path(0).path("qty").asInt() + parts.path(1).path("qty").asInt()).isEqualTo(4);
    assertThat(parts.path(0).path("orderLineId").asString()).isEqualTo("L1");
    String midLot = parts.path(0).path("lotId").asString();
    assertThat(parts.path(0).path("qty").asInt()).isEqualTo(2);
    assertThat(parts.path(1).path("lotId").asString()).isNotEqualTo(midLot);

    // 센터 가용은 6(기한 임박 3 포함)이지만 적격은 3 → 4개 요청은 NO_ELIGIBLE_LOT
    assertThat(availability(milk).path("available").asInt()).isEqualTo(6);
    Res noLot = reserve(UUID.randomUUID().toString(), reserveBody("ORD-FEFO2", Map.of(milk, 4)));
    assertThat(noLot.status()).isEqualTo(422);
    assertThat(noLot.body().path("details").path(0).path("reason").asString())
        .startsWith("NO_ELIGIBLE_LOT")
        .contains("requestedQty=4;eligibleQty=3");
    // IV-1(0.24.0): 출하 가능 수량 = 적격 3 — 예약 판정과 같다. 약속일을 +9일로 미루면 +10일 LOT 도 최소 잔여 2일 미달 → 0
    assertThat(availability(milk).path("shippableAvailable").asInt()).isEqualTo(3);
    JsonNode later =
        get(
                ORCH,
                "/internal/availability?mfcId="
                    + mfc
                    + "&sku="
                    + milk
                    + "&deliveryDate="
                    + java.time.LocalDate.now(java.time.ZoneId.of("Asia/Seoul")).plusDays(9))
            .body()
            .path("items")
            .path(0);
    assertThat(later.path("available").asInt()).isEqualTo(6);
    assertThat(later.path("shippableAvailable").asInt()).isZero();
  }

  /** 상품별 소비기한 보장(ADR-0041) — 상품 이벤트 대신 투영 열을 직접 채운다(시험 준비). */
  /** S4(2026-11-16): 배송 약속일 바꾸기 — 잡힌 LOT 이 새 날짜에도 적격이면 바꾸고, 미달이면 422 LOT_EXPIRY_NOT_MET·예약 그대로. */
  @Test
  void promisedDateChangeKeepsReservationWhenLotWouldExpire() {
    String milk = newSku();
    handlingOn(milk);
    projection(milk, "CHILLED");
    java.time.LocalDate today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Seoul"));
    stocked(
        "RCV-" + UUID.randomUUID(),
        List.of(line(milk, 2, 0, "M-EDGE", today.plusDays(2).toString())));
    Res ok = reserve(UUID.randomUUID().toString(), reserveBody("ORD-S4", Map.of(milk, 1)));
    assertThat(ok.status()).isEqualTo(201);
    String rid = ok.body().path("resultId").asString();
    // 오늘 그대로 → 같은 날짜 성공
    Res same =
        post(
            ORCH,
            "order-orchestration-service",
            "/internal/reservations/" + rid + "/promised-date-changes",
            UUID.randomUUID().toString(),
            Map.of("orderId", "ORD-S4", "promisedDate", today.toString()));
    assertThat(same.status()).isEqualTo(200);
    // 내일 → 기한 +2일 − 내일 = 1일 < 최소 2일 → 422, 예약 그대로
    Res bad =
        post(
            ORCH,
            "order-orchestration-service",
            "/internal/reservations/" + rid + "/promised-date-changes",
            UUID.randomUUID().toString(),
            Map.of("orderId", "ORD-S4", "promisedDate", today.plusDays(1).toString()));
    assertThat(bad.status()).isEqualTo(422);
    assertThat(bad.body().path("code").asString()).isEqualTo("LOT_EXPIRY_NOT_MET");
    assertThat(bad.body().path("details").path(0).path("field").asString()).isEqualTo(milk);
    assertThat(get(ORCH, "/internal/reservations/" + rid).body().path("state").asString())
        .isIn("HELD", "CONFIRMED");
    // 넉넉한 LOT 이면 내일로 바뀐다
    String bread = newSku();
    handlingOn(bread);
    projection(bread, "CHILLED");
    stocked(
        "RCV-" + UUID.randomUUID(),
        List.of(line(bread, 2, 0, "B-OK", today.plusDays(10).toString())));
    String rid2 =
        reserve(UUID.randomUUID().toString(), reserveBody("ORD-S4B", Map.of(bread, 1)))
            .body()
            .path("resultId")
            .asString();
    Res moved =
        post(
            ORCH,
            "order-orchestration-service",
            "/internal/reservations/" + rid2 + "/promised-date-changes",
            UUID.randomUUID().toString(),
            Map.of("orderId", "ORD-S4B", "promisedDate", today.plusDays(1).toString()));
    assertThat(moved.status()).isEqualTo(200);
    assertThat(moved.body().path("status").asString()).isEqualTo("APPLIED");
  }

  void guarantee(String sku, Integer minRemainingDays, Integer maxDaysSinceManufacture) {
    jdbc.update(
        "UPDATE sku_projection SET shelf_min_remaining_days = ?, shelf_max_days_since_mfg = ?"
            + " WHERE sku = ?",
        minRemainingDays,
        maxDaysSinceManufacture,
        sku);
  }

  /** 수령 → 검수(제조 LOT·소비기한·제조일 확인, LOT 분리) → 선반 적치. */
  void stockedWithManufacture(String sku, int qty, String lotRef, String expiry, String mfg) {
    String receiptId = "RCV-" + UUID.randomUUID();
    assertThat(postReceipt(UUID.randomUUID().toString(), receipt(receiptId, sku, qty, 0)).status())
        .isEqualTo(201);
    String pending =
        get(INBOUND, "/internal/receipts/" + receiptId)
            .body()
            .path("lines")
            .path(0)
            .path("lotId")
            .asString();
    Map<String, Object> l = new LinkedHashMap<>();
    l.put("sku", sku);
    l.put("lotId", pending);
    l.put("qty", qty);
    l.put("resultQuality", "NORMAL");
    l.put("sourceLotRef", lotRef);
    if (expiry != null) {
      l.put("expiryDate", expiry);
    }
    if (mfg != null) {
      l.put("manufactureDate", mfg);
    }
    Res inspected = execute("INSPECT", "RCV-DOCK", null, List.of(l));
    assertThat(inspected.status()).isEqualTo(201);
    String lot = null;
    for (JsonNode e :
        get(INBOUND, "/internal/commits/" + inspected.body().path("resultId").asString())
            .body()
            .path("entries")) {
      if (e.path("delta").asInt() > 0) {
        lot = e.path("lotId").asString();
      }
    }
    assertThat(
            execute(
                    "PUTAWAY",
                    "RCV-DOCK",
                    "C-01-01",
                    List.of(Map.of("sku", sku, "lotId", lot, "qty", qty)))
                .status())
        .isEqualTo(201);
  }

  @Test
  void productShelfLifeGuaranteeDecidesEligibleLots() {
    java.time.LocalDate today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Seoul"));
    // 1) 냉장이지만 고시 "주문일 기준 7일 이상 남은 상품" → 기본 2일 대신 7일
    String yogurt = newSku();
    handlingOn(yogurt);
    projection(yogurt, "CHILLED");
    guarantee(yogurt, 7, null);
    stockedWithManufacture(yogurt, 3, "Y-SHORT", today.plusDays(5).toString(), null);
    stockedWithManufacture(yogurt, 2, "Y-LONG", today.plusDays(9).toString(), null);
    Res noLot = reserve(UUID.randomUUID().toString(), reserveBody("ORD-SL1", Map.of(yogurt, 3)));
    assertThat(noLot.status()).isEqualTo(422);
    assertThat(noLot.body().path("details").path(0).path("reason").asString())
        .contains("requestedQty=3;eligibleQty=2");
    assertThat(
            reserve(UUID.randomUUID().toString(), reserveBody("ORD-SL2", Map.of(yogurt, 2)))
                .status())
        .isEqualTo(201);

    // 2) 고시 "주문일 기준 2일 이내 제조된 상품"(빵): 제조일 확인된 LOT 만, 오래된 제조분 제외
    String bread = newSku();
    handlingOn(bread);
    projection(bread, "CHILLED");
    guarantee(bread, null, 2);
    stockedWithManufacture(
        bread, 4, "B-OLD", today.plusDays(10).toString(), today.minusDays(3).toString());
    stockedWithManufacture(
        bread, 1, "B-NEW", today.plusDays(10).toString(), today.minusDays(1).toString());
    stockedWithManufacture(bread, 5, "B-UNKNOWN", today.plusDays(10).toString(), null);
    Res bad = reserve(UUID.randomUUID().toString(), reserveBody("ORD-SL3", Map.of(bread, 2)));
    assertThat(bad.status()).isEqualTo(422);
    assertThat(bad.body().path("details").path(0).path("reason").asString())
        .contains("requestedQty=2;eligibleQty=1");
    Res one = reserve(UUID.randomUUID().toString(), reserveBody("ORD-SL4", Map.of(bread, 1)));
    assertThat(one.status()).isEqualTo(201);
    // 센터 재고 상세가 LOT 제조일을 보여 준다
    String op = TestJwt.operator("op", List.of(), List.of(mfc));
    JsonNode lots = get(op, "/mfcs/" + mfc + "/stock?sku=" + bread).body().path("lots");
    assertThat(lots.toString()).contains(today.minusDays(1).toString());
  }

  /** PICK·PACK 실행(fulfillment 가 부르는 모양). */
  Res pickPack(
      String type, String reservationId, String from, String to, List<Map<String, Object>> lines) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("executionType", type);
    body.put("mfcId", mfc);
    body.put("taskId", "TSK-" + UUID.randomUUID());
    body.put("executionId", "EXE-" + UUID.randomUUID());
    body.put("reservationId", reservationId);
    body.put("fromLocation", from);
    if (to != null) {
      body.put("toLocation", to);
    }
    body.put("lines", lines);
    return post(
        INBOUND,
        "mfc-fulfillment-service",
        "/internal/task-executions",
        UUID.randomUUID().toString(),
        body);
  }

  Res move(String path, Map<String, Object> body) {
    return post(INBOUND, "mfc-inbound-service", path, UUID.randomUUID().toString(), body);
  }

  Map<String, Object> moveBody(String id, String sku, String lot, String from, String to, int qty) {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("moveId", id);
    m.put("mfcId", mfc);
    m.put("sku", sku);
    m.put("lotId", lot);
    m.put("fromLocation", from);
    m.put("toLocation", to);
    m.put("qty", qty);
    return m;
  }

  int unit(String sku, String location, String work) {
    return jdbc.queryForObject(
        "SELECT COALESCE(SUM(qty), 0) FROM stock_unit WHERE mfc_id = ? AND sku = ? AND location_code = ?"
            + " AND work_state = ?",
        Integer.class,
        mfc,
        sku,
        location,
        work);
  }

  /**
   * 재고 위치 이동(IV-03, 2026-11-08 사용자 결정): 두 단계(칸 → 카트 → 칸), 이동 중은 판매 가능에서 빠짐, 칸당 한 상품·한 상품 한 자리(고회전
   * 제외)·용량(더미 크기).
   */
  @Test
  void stockMovesThroughACartAndFollowsShelfRules() {
    shelf("B-01-01", "STORAGE", 1000, 600, 400, false); // 큰 상품도 16개
    shelf("B-01-02", "STORAGE", 1000, 600, 400, false);
    shelf("H-01-01", "PICKING", 1000, 600, 400, true); // 고회전
    shelf("T-01-01", "PICKING", 10, 10, 10, true); // 아무것도 안 들어감
    shelf("CRT-A-01", "CART", 0, 0, 0, false);
    shelf("CRT-A-02", "CART", 0, 0, 0, false);
    shelf("K-01-01", "STORAGE", 1000, 600, 400, false, "CAT-SNACK"); // 카테고리 칸
    awaitLocations(10);
    String sku = newSku();
    handlingOn(sku);
    stocked(sku, 10); // A-01-01
    String lot =
        jdbc.queryForObject(
            "SELECT lot_id FROM stock_unit WHERE mfc_id = ? AND sku = ? LIMIT 1",
            String.class,
            mfc,
            sku);

    // 예약 4 가 걸려 있으면 가용 6 까지만
    String rid = confirmedReservation("ORD-MV", sku, 4);
    Res over =
        move("/internal/move-allocations", moveBody("MV-1", sku, lot, "A-01-01", "B-01-01", 10));
    assertThat(over.status()).isEqualTo(409);
    assertThat(over.body().path("code").asString()).isEqualTo("MOVE_QTY_EXCEEDS_AVAILABLE");
    assertThat(
            post(
                    ORCH,
                    "order-orchestration-service",
                    "/internal/reservations/" + rid + "/releases",
                    UUID.randomUUID().toString(),
                    Map.of("reason", "CANCEL_BEFORE_PICK"))
                .status())
        .isIn(200, 202);

    // 전부 옮기기 배정 → 출발 칸 보류, E 0(H 10 그대로)
    Res created =
        move("/internal/move-allocations", moveBody("MV-1", sku, lot, "A-01-01", "B-01-01", 10));
    assertThat(created.status()).as(created.body().toString()).isEqualTo(201);
    assertThat(created.body().path("state").asString()).isEqualTo("ACTIVE");
    assertThat(created.body().path("sizeClass").asString()).isIn("S", "M", "L");
    JsonNode av = availability(sku);
    assertThat(av.path("onHand").asInt()).isEqualTo(10);
    assertThat(av.path("sellable").asInt()).isZero();
    // 같은 moveId 같은 내용 → 그대로, 다른 내용 → 409
    assertThat(
            move("/internal/move-allocations", moveBody("MV-1", sku, lot, "A-01-01", "B-01-01", 10))
                .status())
        .isEqualTo(201);
    assertThat(
            move("/internal/move-allocations", moveBody("MV-1", sku, lot, "A-01-01", "B-01-01", 9))
                .body()
                .path("code")
                .asString())
        .isEqualTo("MOVE_ID_CONFLICT");

    // 집어 올리기 6 → 카트 MOVING 6, 출발 4, E 그대로 0
    String exe = "EXE-" + UUID.randomUUID();
    Map<String, Object> pick = Map.of("executionId", exe, "cartLocation", "CRT-A-01", "qty", 6);
    Res picked = move("/internal/move-allocations/MV-1/pickups", pick);
    assertThat(picked.status()).as(picked.body().toString()).isEqualTo(200);
    assertThat(picked.body().path("onCartQty").asInt()).isEqualTo(6);
    assertThat(
            move("/internal/move-allocations/MV-1/pickups", pick).body().path("pickedQty").asInt())
        .isEqualTo(6); // 같은 실행 ID 는 한 번
    assertThat(unit(sku, "CRT-A-01", "MOVING")).isEqualTo(6);
    assertThat(unit(sku, "A-01-01", "STORED")).isEqualTo(4);
    assertThat(availability(sku).path("sellable").asInt()).isZero();
    // 다른 카트·남은 배정 초과는 거절
    assertThat(
            move(
                    "/internal/move-allocations/MV-1/pickups",
                    Map.of(
                        "executionId",
                        "EXE-" + UUID.randomUUID(),
                        "cartLocation",
                        "CRT-A-02",
                        "qty",
                        1))
                .body()
                .path("code")
                .asString())
        .isEqualTo("CART_MISMATCH");
    assertThat(
            move(
                    "/internal/move-allocations/MV-1/pickups",
                    Map.of(
                        "executionId",
                        "EXE-" + UUID.randomUUID(),
                        "cartLocation",
                        "CRT-A-01",
                        "qty",
                        5))
                .body()
                .path("code")
                .asString())
        .isEqualTo("MOVE_QTY_EXCEEDED");

    // 내려놓기 6 → 도착 STORED 6, E 6
    Res dropped =
        move(
            "/internal/move-allocations/MV-1/drops",
            Map.of("executionId", "EXE-" + UUID.randomUUID(), "toLocation", "B-01-01", "qty", 6));
    assertThat(dropped.status()).as(dropped.body().toString()).isEqualTo(200);
    assertThat(unit(sku, "B-01-01", "STORED")).isEqualTo(6);
    assertThat(availability(sku).path("sellable").asInt()).isEqualTo(6);

    // 나머지 4 를 집어 카트에 둔 채 취소 → 출발로 되돌려 놓아야 끝남
    move(
        "/internal/move-allocations/MV-1/pickups",
        Map.of("executionId", "EXE-" + UUID.randomUUID(), "cartLocation", "CRT-A-01", "qty", 2));
    Res cancelled = move("/internal/move-allocations/MV-1/cancellations", Map.of());
    assertThat(cancelled.body().path("state").asString()).isEqualTo("CANCEL_PENDING");
    assertThat(cancelled.body().path("qty").asInt()).isEqualTo(8); // 집은 양으로 줄어듦
    assertThat(availability(sku).path("sellable").asInt()).isEqualTo(8); // 집지 않은 2 복구
    Res back =
        move(
            "/internal/move-allocations/MV-1/drops",
            Map.of("executionId", "EXE-" + UUID.randomUUID(), "toLocation", "A-01-01", "qty", 2));
    assertThat(back.body().path("state").asString())
        .as(back.body().toString())
        .isEqualTo("CANCELLED");
    assertThat(availability(sku).path("sellable").asInt()).isEqualTo(10);
    assertThat(availability(sku).path("onHand").asInt()).isEqualTo(10);

    // 규칙: 다른 상품이 있는 칸, 이미 다른 칸에 있는 상품, 나눠 두기, 용량, 고회전 예외
    String other = newSku();
    handlingOn(other);
    stocked(other, 5); // A-01-01
    String otherLot =
        jdbc.queryForObject(
            "SELECT lot_id FROM stock_unit WHERE mfc_id = ? AND sku = ? LIMIT 1",
            String.class,
            mfc,
            other);
    // 칸에 여러 상품 가능(마트 진열대처럼) — 셋째 상품 전부를 sku 가 있는 B-01-01 로
    String third = newSku();
    handlingOn(third);
    stocked(third, 3);
    String thirdLot =
        jdbc.queryForObject(
            "SELECT lot_id FROM stock_unit WHERE mfc_id = ? AND sku = ? LIMIT 1",
            String.class,
            mfc,
            third);
    Res mixed =
        move(
            "/internal/move-allocations",
            moveBody("MV-2", third, thirdLot, "A-01-01", "B-01-01", 3));
    assertThat(mixed.status()).as(mixed.body().toString()).isEqualTo(201);
    // 카테고리 칸: 다른 카테고리 상품·카테고리 모르는 상품은 거절
    jdbc.update(
        "INSERT INTO sku_category (sku, category_paths, product_version, updated_at)"
            + " VALUES (?, 'CAT-FOOD/CAT-DRINK', 1, now())",
        other);
    assertThat(
            move(
                    "/internal/move-allocations",
                    moveBody("MV-7", other, otherLot, "A-01-01", "K-01-01", 2))
                .body()
                .path("code")
                .asString())
        .isEqualTo("CATEGORY_MISMATCH");
    assertThat(
            move("/internal/move-allocations", moveBody("MV-8", sku, lot, "A-01-01", "K-01-01", 1))
                .body()
                .path("code")
                .asString())
        .isEqualTo("SKU_CATEGORY_UNKNOWN");
    assertThat(
            move("/internal/move-allocations", moveBody("MV-3", sku, lot, "A-01-01", "B-01-02", 4))
                .body()
                .path("code")
                .asString())
        .isEqualTo("SKU_ALREADY_SHELVED"); // sku 는 이미 B-01-01 에 있다
    assertThat(
            move(
                    "/internal/move-allocations",
                    moveBody("MV-4", other, otherLot, "A-01-01", "B-01-02", 2))
                .body()
                .path("code")
                .asString())
        .isEqualTo("SKU_SPLIT_NOT_ALLOWED");
    assertThat(
            move(
                    "/internal/move-allocations",
                    moveBody("MV-5", other, otherLot, "A-01-01", "T-01-01", 1))
                .body()
                .path("code")
                .asString())
        .isEqualTo("LOCATION_CAPACITY_EXCEEDED");
    Res ht =
        move(
            "/internal/move-allocations",
            moveBody("MV-6", other, otherLot, "A-01-01", "H-01-01", 2));
    assertThat(ht.status()).as(ht.body().toString()).isEqualTo(201); // 고회전 선반은 나눠 둘 수 있다

    // 출하 부적격 LOT(상온 최소 잔여 30일인데 5일 남음): 카테고리 칸 거절, 회수 목록에 나옴, 기타 칸으로는 이동
    String near = newSku();
    handlingOn(near);
    stocked(
        "RCV-" + UUID.randomUUID(),
        List.of(line(near, 3, 0, "REF-NEAR", java.time.LocalDate.now().plusDays(5).toString())));
    jdbc.update(
        "INSERT INTO sku_category (sku, category_paths, product_version, updated_at)"
            + " VALUES (?, 'CAT-FOOD/CAT-SNACK', 1, now())",
        near);
    String nearLot =
        jdbc.queryForObject(
            "SELECT lot_id FROM stock_unit WHERE mfc_id = ? AND sku = ? LIMIT 1",
            String.class,
            mfc,
            near);
    assertThat(
            move(
                    "/internal/move-allocations",
                    moveBody("MV-9", near, nearLot, "A-01-01", "K-01-01", 3))
                .body()
                .path("code")
                .asString())
        .isEqualTo("LOT_NOT_SHIPPABLE");
    String op = TestJwt.operator("sv-1", List.of("MFC_SUPERVISOR"), List.of(mfc));
    JsonNode recall = get(op, "/mfcs/" + mfc + "/unshippable-lots").body().path("items");
    assertThat(recall.findValuesAsString("lotId")).contains(nearLot);
    assertThat(recall.findValuesAsString("lotId")).doesNotContain(lot); // 소비기한 없는 정상 LOT 은 아님
    // 정기 알림(남은 일 16): 기타 칸(A-01-01)에 있으면 알림 아님 → 카테고리 칸이면 OPEN(처음 본 시각 유지) → 기타 칸으로 거두면 CLEARED
    assertThat(unshippableScan.scan(mfc).added()).isZero();
    jdbc.update(
        "UPDATE location_projection SET category_id = 'CAT-FOOD' WHERE mfc_id = ? AND location_code = 'A-01-01'",
        mfc);
    var firstScan = unshippableScan.scan(mfc);
    assertThat(firstScan.added()).isEqualTo(1);
    assertThat(unshippableScan.scan(mfc).added()).isZero(); // 같은 칸·LOT 은 한 건
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM unshippable_lot_alert WHERE mfc_id = ? AND lot_id = ?"
                    + " AND state = 'OPEN' AND location_code = 'A-01-01'",
                Integer.class,
                mfc,
                nearLot))
        .isEqualTo(1);
    jdbc.update(
        "UPDATE location_projection SET category_id = NULL WHERE mfc_id = ? AND location_code = 'A-01-01'",
        mfc);
    Res misc =
        move(
            "/internal/move-allocations",
            moveBody("MV-10", near, nearLot, "A-01-01", "B-01-02", 3));
    assertThat(misc.status()).as(misc.body().toString()).isEqualTo(201); // 기타 칸(카테고리 없음)은 받는다
    var after = unshippableScan.scan(mfc);
    assertThat(after.cleared()).isEqualTo(1);
    assertThat(after.open()).isZero();
  }

  Res put(String token, String path, Object body) {
    var e =
        http.put()
            .uri(path)
            .headers(
                h -> {
                  h.setBearerAuth(token);
                  h.set("Idempotency-Key", UUID.randomUUID().toString());
                  h.set("X-Source-System", "backoffice-web");
                })
            .contentType(MediaType.APPLICATION_JSON)
            .body(mapper.writeValueAsString(body))
            .retrieve()
            .toEntity(String.class);
    return new Res(e.getStatusCode().value(), read(e.getBody()));
  }

  /**
   * 자동 선반 보충(IV-04, 사용자 결정: 시스템이 만든다): 고회전 선반 기준 → 점검이 보충 이동을 만들고, 진행 중이면 더 안 만들고, 가용이 없으면 기다린다.
   */
  @Test
  void replenishmentFillsHighTurnoverShelvesFromStorageAndWaitsWhenStockIsReserved() {
    shelf("H-02-01", "PICKING", 1000, 600, 400, true);
    shelf("B-02-01", "STORAGE", 1000, 600, 400, false);
    shelf("CRT-A-09", "CART", 0, 0, 0, false);
    reserveShelf("R-02-01", 1000, 600, 400);
    awaitLocations(7);
    String sku = newSku();
    handlingOn(sku);
    stocked(sku, 20); // A-01-01(보관)
    String sup = TestJwt.operator("sv-r", List.of("MFC_SUPERVISOR"), List.of(mfc));
    String wrk = TestJwt.operator("wk-r", List.of("MFC_WORKER"), List.of(mfc));
    String path = "/mfcs/" + mfc + "/replenishment-policies";
    Map<String, Object> policy =
        Map.of("locationCode", "H-02-01", "sku", sku, "minQty", 2, "targetQty", 10, "unitQty", 2);
    assertThat(put(wrk, path, policy).status()).isEqualTo(403);
    // (0.44.0, R-30) 일반 선반에도 기준을 둘 수 있고, 보충재고 칸(보충의 출발지)에는 둘 수 없다
    Res onReserve =
        put(
            sup,
            path,
            Map.of(
                "locationCode", "R-02-01", "sku", sku, "minQty", 2, "targetQty", 10, "unitQty", 2));
    assertThat(onReserve.status()).isEqualTo(422);
    assertThat(onReserve.body().path("code").asString()).isEqualTo("REPLENISH_ONLY_HIGH_TURNOVER");
    assertThat(put(sup, path, policy).status()).isEqualTo(200);

    // 점검: 현재 0 ≤ 최소 2 → 목표 10 만큼 보충 이동(시스템, kind REPLENISH)
    Map<String, Object> scope = Map.of("mfcId", mfc);
    Res first =
        post(
            INBOUND,
            "mfc-inbound-service",
            "/internal/replenishment-evaluations",
            UUID.randomUUID().toString(),
            scope);
    assertThat(first.status()).as(first.body().toString()).isEqualTo(200);
    assertThat(first.body().path("created").asInt()).isEqualTo(1);
    JsonNode mv = first.body().path("moves").path(0);
    assertThat(mv.path("kind").asString()).isEqualTo("REPLENISH");
    assertThat(mv.path("toLocation").asString()).isEqualTo("H-02-01");
    assertThat(mv.path("qty").asInt()).isEqualTo(10);
    // 다시 점검해도 진행 중 보충(U)이 있어 더 만들지 않는다
    Res again =
        post(
            INBOUND,
            "mfc-inbound-service",
            "/internal/replenishment-evaluations",
            UUID.randomUUID().toString(),
            scope);
    assertThat(again.body().path("created").asInt()).isZero();
    assertThat(again.body().path("moves")).hasSize(1);

    // 실행(카트 경유) 뒤 현재 10 > 최소 → 점검이 아무것도 안 만든다
    String moveId = mv.path("moveId").asString();
    move(
        "/internal/move-allocations/" + moveId + "/pickups",
        Map.of("executionId", "EXE-" + UUID.randomUUID(), "cartLocation", "CRT-A-09", "qty", 10));
    Res dropped =
        move(
            "/internal/move-allocations/" + moveId + "/drops",
            Map.of("executionId", "EXE-" + UUID.randomUUID(), "toLocation", "H-02-01", "qty", 10));
    assertThat(dropped.body().path("state").asString()).isEqualTo("COMPLETED");
    Res after =
        post(
            INBOUND,
            "mfc-inbound-service",
            "/internal/replenishment-evaluations",
            UUID.randomUUID().toString(),
            scope);
    assertThat(after.body().path("created").asInt()).isZero();
    assertThat(after.body().path("moves")).isEmpty();

    // 예약이 재고를 다 잡고 있으면(A 0) 보충하지 않고 기다린다(사용자 결정 — 예외 없음)
    String busy = newSku();
    handlingOn(busy);
    stocked(busy, 4);
    confirmedReservation("ORD-RPL", busy, 4);
    assertThat(
            put(
                    sup,
                    path,
                    Map.of(
                        "locationCode",
                        "H-02-01",
                        "sku",
                        busy,
                        "minQty",
                        1,
                        "targetQty",
                        4,
                        "unitQty",
                        1))
                .status())
        .isEqualTo(200);
    Res waiting =
        post(
            INBOUND,
            "mfc-inbound-service",
            "/internal/replenishment-evaluations",
            UUID.randomUUID().toString(),
            scope);
    assertThat(waiting.body().path("created").asInt()).isZero();
    assertThat(waiting.body().path("skipped").findValuesAsString("reason"))
        .contains("WAITING_FOR_STOCK");
  }

  /** 일반 선반(여러 상품 칸)도 모든 상품 합산 용량(0.44.1, R-30 후속): 16개 칸에 다른 상품 10개면 이 상품은 6개까지. */
  @Test
  void mixedShelfCapacityCountsOtherSkus() {
    shelf("B-08-01", "STORAGE", 100, 100, 250, false); // 50mm 정육면체 16개
    awaitLocations(4);
    String a = newSku();
    handlingOn(a);
    projectionWithDimensions(a, 50, 50, 50, null, "MEASURED");
    String lotA = inspected(a, 10);
    String b = newSku();
    handlingOn(b);
    projectionWithDimensions(b, 50, 50, 50, null, "MEASURED");
    String lotB = inspected(b, 10);
    assertThat(
            execute(
                    "PUTAWAY",
                    "RCV-DOCK",
                    "B-08-01",
                    List.of(Map.of("sku", a, "lotId", lotA, "qty", 10)))
                .status())
        .isEqualTo(201);
    Res over =
        execute(
            "PUTAWAY", "RCV-DOCK", "B-08-01", List.of(Map.of("sku", b, "lotId", lotB, "qty", 7)));
    assertThat(over.body().path("code").asString()).isEqualTo("LOCATION_CAPACITY_EXCEEDED");
    assertThat(
            execute(
                    "PUTAWAY",
                    "RCV-DOCK",
                    "B-08-01",
                    List.of(Map.of("sku", b, "lotId", lotB, "qty", 6)))
                .status())
        .isEqualTo(201);
  }

  /**
   * 보충재고 칸(0.44.0, MFC 시뮬레이터 R-30 — 사용자 결정 2026-11-20 "선반칸이 가득차면 남는 건 입고 창고에"·2026-11-21 "기본 규칙 +
   * 관리자 수정"·"보충재고 피킹은 모자랄 때만"): 선반이 차면 남는 양은 보충재고로(한 상품 한 자리 예외), 나눠 넣기 추천, 여러 상품 합산 용량, 피킹은 일반 칸
   * 먼저, 기준 없는 일반 선반은 25% 이하일 때 보충재고에서 칸 용량까지.
   */
  /**
   * 2026-11-27 LAN 부산진구: 보충재고 칸을 코드 순 앞 50개만 봐서, 작은 칸(큰 상품이 안 들어감) 210개 뒤의 큰 칸 10개에 닿지 못하고 "넣을 곳
   * 없음". 이제 전부 보되 빈 칸이어도 안 들어가는 칸은 미리 뺀다.
   */
  @Test
  void bigReserveSlotAfterManySmallOnesIsStillSuggested() {
    for (int i = 1; i <= 55; i++) {
      reserveShelf(String.format("R-08-%02d", i), 100, 100, 100); // 큰 상품(200mm)이 하나도 안 들어감
    }
    reserveShelf("R-09-01", 1000, 1000, 1000);
    shelf("B-08-01", "STORAGE", 400, 400, 400, false); // 6개(채움 0.8)
    awaitLocations(3 + 55 + 2);
    String sku = newSku();
    handlingOn(sku);
    projectionWithDimensions(sku, 200, 200, 200, null, "MEASURED");
    String lot = inspected(sku, 10);
    assertThat(
            execute(
                    "PUTAWAY",
                    "RCV-DOCK",
                    "B-08-01",
                    List.of(Map.of("sku", sku, "lotId", lot, "qty", 6)))
                .status())
        .isEqualTo(201);
    Res sug =
        get(
            INBOUND,
            "/internal/placement-suggestions?mfcId="
                + mfc
                + "&sku="
                + sku
                + "&lotId="
                + lot
                + "&qty=2");
    assertThat(sug.status()).as(sug.body().toString()).isEqualTo(200);
    assertThat(sug.body().path("placements").path(0).path("locationCode").asString())
        .isEqualTo("R-09-01");
    assertThat(sug.body().path("placements").path(0).path("qty").asInt()).isEqualTo(2);
    assertThat(sug.body().path("unplacedQty").asInt()).isZero();
  }

  @Test
  void reserveStockTakesShelfOverflowIsPickedLastAndRefillsShelves() {
    reserveShelf("R-07-01", 1000, 1000, 500); // 상품(50mm 정육면체) 3,200개
    reserveShelf("R-07-02", 100, 100, 250); // 16개 — 여러 상품 합산 용량 시험
    shelf("B-07-01", "STORAGE", 200, 100, 100, false); // 12개
    shelf("B-07-02", "STORAGE", 200, 100, 100, false); // 12개
    awaitLocations(7);
    String sku = newSku();
    handlingOn(sku);
    projectionWithDimensions(sku, 50, 50, 50, null, "MEASURED");
    String lot = inspected(sku, 40);

    // 선반을 채우면 더는 안 들어가고, 다른 일반 칸은 한 상품 한 자리로 막힌다(예전 그대로)
    assertThat(
            execute(
                    "PUTAWAY",
                    "RCV-DOCK",
                    "B-07-01",
                    List.of(Map.of("sku", sku, "lotId", lot, "qty", 12)))
                .status())
        .isEqualTo(201);
    Res full =
        execute(
            "PUTAWAY", "RCV-DOCK", "B-07-01", List.of(Map.of("sku", sku, "lotId", lot, "qty", 1)));
    assertThat(full.body().path("code").asString()).isEqualTo("LOCATION_CAPACITY_EXCEEDED");
    Res other =
        execute(
            "PUTAWAY", "RCV-DOCK", "A-01-01", List.of(Map.of("sku", sku, "lotId", lot, "qty", 1)));
    assertThat(other.body().path("code").asString()).isEqualTo("SKU_ALREADY_SHELVED");

    // 나눠 넣기 추천: 선반·기타 칸은 안 되고 보충재고 칸으로(그 온도대, 위치 코드 순)
    Res sug =
        get(
            INBOUND,
            "/internal/placement-suggestions?mfcId="
                + mfc
                + "&sku="
                + sku
                + "&lotId="
                + lot
                + "&qty=28");
    assertThat(sug.status()).as(sug.body().toString()).isEqualTo(200);
    assertThat(sug.body().path("placements").path(0).path("locationCode").asString())
        .isEqualTo("R-07-01");
    assertThat(sug.body().path("placements").path(0).path("qty").asInt()).isEqualTo(28);
    assertThat(sug.body().path("unplacedQty").asInt()).isZero();
    assertThat(sug.body().path("locationCodes").get(0).asString()).isEqualTo("R-07-01");
    assertThat(
            execute(
                    "PUTAWAY",
                    "RCV-DOCK",
                    "R-07-01",
                    List.of(Map.of("sku", sku, "lotId", lot, "qty", 20)))
                .status())
        .isEqualTo(201); // 선반과 보충재고에 함께 — 한 상품 한 자리 예외

    // 보충재고 칸 용량은 모든 상품 합: R-07-02(16개)에 다른 상품 10개가 있으면 이 상품은 6개까지
    String other2 = newSku();
    handlingOn(other2);
    projectionWithDimensions(other2, 50, 50, 50, null, "MEASURED");
    String lot2 = inspected(other2, 10);
    assertThat(
            execute(
                    "PUTAWAY",
                    "RCV-DOCK",
                    "R-07-02",
                    List.of(Map.of("sku", other2, "lotId", lot2, "qty", 10)))
                .status())
        .isEqualTo(201);
    Res over =
        execute(
            "PUTAWAY", "RCV-DOCK", "R-07-02", List.of(Map.of("sku", sku, "lotId", lot, "qty", 7)));
    assertThat(over.body().path("code").asString()).isEqualTo("LOCATION_CAPACITY_EXCEEDED");
    assertThat(
            execute(
                    "PUTAWAY",
                    "RCV-DOCK",
                    "R-07-02",
                    List.of(Map.of("sku", sku, "lotId", lot, "qty", 6)))
                .status())
        .isEqualTo(201);

    // 피킹 위치 배정: 일반 칸(B-07-01 12개) 먼저, 모자란 3개만 보충재고(한 칸으로 되는 칸 중 가용 적은 R-07-02)
    JsonNode plan = confirmedAndAllocated("ORD-RSV", sku, 15).path("parts").path(0);
    assertThat(plan.path("allocations").path(0).path("locationCode").asString())
        .isEqualTo("B-07-01");
    assertThat(plan.path("allocations").path(0).path("qty").asInt()).isEqualTo(12);
    assertThat(plan.path("allocations").path(1).path("locationCode").asString())
        .isEqualTo("R-07-02");
    assertThat(plan.path("allocations").path(1).path("qty").asInt()).isEqualTo(3);
    assertThat(plan.path("unallocatedQty").asInt()).isZero();

    // 기본 보충: 기준 없는 일반 선반 B-07-02(용량 12)에 2개(25% = 3 이하) → 보충재고에서 칸 용량까지(10개)
    String sku3 = newSku();
    handlingOn(sku3);
    projectionWithDimensions(sku3, 50, 50, 50, null, "MEASURED");
    String lot3 = inspected(sku3, 22);
    assertThat(
            execute(
                    "PUTAWAY",
                    "RCV-DOCK",
                    "B-07-02",
                    List.of(Map.of("sku", sku3, "lotId", lot3, "qty", 2)))
                .status())
        .isEqualTo(201);
    assertThat(
            execute(
                    "PUTAWAY",
                    "RCV-DOCK",
                    "R-07-01",
                    List.of(Map.of("sku", sku3, "lotId", lot3, "qty", 20)))
                .status())
        .isEqualTo(201);
    Res eval =
        post(
            INBOUND,
            "mfc-inbound-service",
            "/internal/replenishment-evaluations",
            UUID.randomUUID().toString(),
            Map.of("mfcId", mfc));
    assertThat(eval.status()).as(eval.body().toString()).isEqualTo(200);
    JsonNode refill = null;
    for (JsonNode m : eval.body().path("moves")) {
      if (m.path("sku").asString().equals(sku3)) {
        refill = m;
      }
    }
    assertThat(refill).as(eval.body().toString()).isNotNull();
    assertThat(refill.path("kind").asString()).isEqualTo("REPLENISH");
    assertThat(refill.path("fromLocation").asString()).isEqualTo("R-07-01");
    assertThat(refill.path("toLocation").asString()).isEqualTo("B-07-02");
    assertThat(refill.path("qty").asInt()).isEqualTo(10);
    // 선반이 꽉 찬 상품(sku — 12 > 3)은 보충하지 않고, 일반 선반이 없던 상품(other2)은 건너뜀
    for (JsonNode m : eval.body().path("moves")) {
      assertThat(m.path("sku").asString()).isNotIn(sku, other2);
    }
    assertThat(eval.body().path("skipped").findValuesAsString("reason")).contains("NO_HOME_SHELF");
  }

  /**
   * 기타 칸 추천은 상품 온도대만(2026-11-23, R-39 목포 재고 — 냉장 LOT 에 코드 순 앞의 상온 기타 칸 A-C1-01-1-01 을 추천해 적치가
   * TEMPERATURE_ZONE_MISMATCH 로 거절됐다).
   */
  @Test
  void miscShelfSuggestionsFollowSkuTemperatureZone() {
    shelf("A-00-01", "STORAGE", "AMBIENT", 1000, 1000, 500, false, null, false);
    shelf("C-09-01", "STORAGE", "CHILLED", 1000, 1000, 500, false, null, false);
    awaitLocations(5);
    String sku = newSku();
    handlingOn(sku);
    jdbc.update(
        "INSERT INTO sku_projection (sku, unit_type, storage_type, width_mm, depth_mm, height_mm,"
            + " dimensions_source, state, product_version, updated_at)"
            + " VALUES (?, 'E', 'CHILLED', 50, 50, 50, 'MEASURED', 'ACTIVE', 1, now())",
        sku);
    String lot = inspected(sku, 5);

    Res sug =
        get(
            INBOUND,
            "/internal/placement-suggestions?mfcId="
                + mfc
                + "&sku="
                + sku
                + "&lotId="
                + lot
                + "&qty=5&limit=10");
    assertThat(sug.status()).as(sug.body().toString()).isEqualTo(200);
    // 상온 기타 칸(A-00-01·A-01-01 — 코드 순으로 앞)은 나오지 않고 냉장 기타 칸만
    java.util.List<String> codes = new java.util.ArrayList<>();
    sug.body().path("locationCodes").forEach(n -> codes.add(n.asString()));
    assertThat(codes).as(sug.body().toString()).isNotEmpty().allMatch(c -> c.startsWith("C-"));
    java.util.List<String> placed = new java.util.ArrayList<>();
    sug.body().path("placements").forEach(n -> placed.add(n.path("locationCode").asString()));
    assertThat(placed).as(sug.body().toString()).isNotEmpty().allMatch(c -> c.startsWith("C-"));
    assertThat(
            execute(
                    "PUTAWAY",
                    "RCV-DOCK",
                    placed.get(0),
                    List.of(Map.of("sku", sku, "lotId", lot, "qty", 5)))
                .status())
        .isEqualTo(201);
  }

  /** 주문 하나 — 예약 → 확정(위치 배정은 하지 않음). */
  void confirmedOrder(String orderId, String sku, int qty) {
    Res r =
        reserve(
            UUID.randomUUID().toString(),
            Map.of(
                "orderId",
                orderId,
                "mfcId",
                mfc,
                "lines",
                List.of(Map.of("orderLineId", "L1", "sku", sku, "qty", qty))));
    assertThat(r.status()).as(r.body().toString()).isIn(200, 201, 202);
    String rid = r.body().path("resultId").asString();
    assertThat(
            post(
                    ORCH,
                    "order-orchestration-service",
                    "/internal/reservations/" + rid + "/confirmations",
                    UUID.randomUUID().toString(),
                    Map.of("orderId", orderId, "paymentAttemptId", "PAY-" + orderId))
                .status())
        .isEqualTo(200);
  }

  /**
   * 고회전 상품(2026-11-23, MFC 시뮬레이터 R-40 — 사용자 결정 "주문율 높은 상품 top20 은 F 구역에", "최근 7일 주문 줄 수"·"하루 한
   * 번"·"다음 적치부터만"): 순위에 든 상온 상품은 적치 추천이 F 구역 고회전 칸 먼저(다른 칸에 재고가 있어도), 순위 밖 상품에는 F 칸을 내놓지 않는다. 7일보다
   * 오래된 주문·확정 안 된 예약은 세지 않는다.
   */
  @Test
  void topOrderedAmbientSkusArePutAwayToZoneFHighTurnoverShelvesFirst() {
    shelf("A-F1-01-1-01", "STORAGE", "AMBIENT", 1000, 1000, 500, true, null, false);
    shelf("A-F1-01-1-02", "STORAGE", "AMBIENT", 1000, 1000, 500, true, null, false);
    shelf("A-C1-01-1-01", "STORAGE", "AMBIENT", 1000, 1000, 500, false, null, false);
    shelf("A-C1-01-1-02", "STORAGE", "AMBIENT", 1000, 1000, 500, false, null, false);
    shelf("A-C1-01-1-03", "STORAGE", "AMBIENT", 1000, 1000, 500, false, null, false);
    awaitLocations(8);
    String top = newSku();
    String old = newSku();
    String held = newSku();
    for (String s : List.of(top, old, held)) {
      handlingOn(s);
      projectionWithDimensions(s, 50, 50, 50, null, "MEASURED");
    }
    stockedAt(top, "REF-T", "2027-12-31", Map.of("A-C1-01-1-01", 20));
    stockedAt(old, "REF-O", "2027-12-31", Map.of("A-C1-01-1-02", 20));
    stockedAt(held, "REF-H", "2027-12-31", Map.of("A-C1-01-1-03", 20));
    confirmedOrder("ORD-HT1-" + mfc, top, 1);
    confirmedOrder("ORD-HT2-" + mfc, top, 1);
    confirmedOrder("ORD-OLD-" + mfc, old, 1);
    jdbc.update(
        "UPDATE reservation SET created_at = now() - interval '8 days' WHERE order_id = ?",
        "ORD-OLD-" + mfc);
    // 확정 안 된 예약(결제 전) — 세지 않는다
    assertThat(
            reserve(
                    UUID.randomUUID().toString(),
                    Map.of(
                        "orderId",
                        "ORD-HELD-" + mfc,
                        "mfcId",
                        mfc,
                        "lines",
                        List.of(Map.of("orderLineId", "L1", "sku", held, "qty", 1))))
                .status())
        .isIn(200, 201, 202);

    var ranked = highTurnoverRanking.rank(mfc);
    assertThat(ranked.skus()).containsExactly(top);

    // 순위 상품: 이미 A-C1-01-1-01 에 있어도 F 칸 먼저 — 고회전 칸은 한 상품 한 자리 예외
    String lotTop = inspected(top, 5);
    Res sug =
        get(
            INBOUND,
            "/internal/placement-suggestions?mfcId="
                + mfc
                + "&sku="
                + top
                + "&lotId="
                + lotTop
                + "&qty=5&limit=5");
    assertThat(sug.status()).as(sug.body().toString()).isEqualTo(200);
    assertThat(sug.body().path("placements").path(0).path("locationCode").asString())
        .as(sug.body().toString())
        .isEqualTo("A-F1-01-1-01");
    assertThat(
            execute(
                    "PUTAWAY",
                    "RCV-DOCK",
                    "A-F1-01-1-01",
                    List.of(Map.of("sku", top, "lotId", lotTop, "qty", 5)))
                .status())
        .isEqualTo(201);

    // 순위 밖 상품(7일보다 오래된 주문만): F 칸을 내놓지 않고 예전 그대로 그 상품 칸
    String lotOld = inspected(old, 5);
    Res sugOld =
        get(
            INBOUND,
            "/internal/placement-suggestions?mfcId="
                + mfc
                + "&sku="
                + old
                + "&lotId="
                + lotOld
                + "&qty=5&limit=5");
    java.util.List<String> codes = new java.util.ArrayList<>();
    sugOld.body().path("locationCodes").forEach(n -> codes.add(n.asString()));
    assertThat(codes).as(sugOld.body().toString()).noneMatch(c -> c.startsWith("A-F"));
    assertThat(sugOld.body().path("placements").path(0).path("locationCode").asString())
        .isEqualTo("A-C1-01-1-02");
  }

  /** 입고 적치도 진열 규칙(2026-11-08): 같은 상품은 한 자리(고회전 제외), 카테고리 칸은 그 카테고리 상품만. */
  @Test
  void putawayFollowsShelfRules() {
    shelf("B-09-01", "STORAGE", 0, 0, 0, false);
    shelf("H-09-01", "PICKING", 0, 0, 0, true);
    shelf("K-09-01", "STORAGE", 0, 0, 0, false, "CAT-DRINK");
    awaitLocations(6);
    String sku = newSku();
    handlingOn(sku);
    projection(sku, "AMBIENT");
    String receiptId = "RCV-" + UUID.randomUUID();
    assertThat(
            postReceipt(
                    UUID.randomUUID().toString(),
                    receiptOf(receiptId, List.of(line(sku, 9, 0, null, null))))
                .status())
        .isEqualTo(201);
    String lot =
        get(INBOUND, "/internal/receipts/" + receiptId)
            .body()
            .path("lines")
            .path(0)
            .path("lotId")
            .asString();
    assertThat(
            execute(
                    "INSPECT",
                    "RCV-DOCK",
                    null,
                    List.of(Map.of("sku", sku, "lotId", lot, "qty", 9, "resultQuality", "NORMAL")))
                .status())
        .isEqualTo(201);
    assertThat(
            execute(
                    "PUTAWAY",
                    "RCV-DOCK",
                    "A-01-01",
                    List.of(Map.of("sku", sku, "lotId", lot, "qty", 3)))
                .status())
        .isEqualTo(201);
    Res second =
        execute(
            "PUTAWAY", "RCV-DOCK", "B-09-01", List.of(Map.of("sku", sku, "lotId", lot, "qty", 2)));
    assertThat(second.status()).isEqualTo(409);
    assertThat(second.body().path("code").asString()).isEqualTo("SKU_ALREADY_SHELVED");
    Res category =
        execute(
            "PUTAWAY", "RCV-DOCK", "K-09-01", List.of(Map.of("sku", sku, "lotId", lot, "qty", 2)));
    assertThat(category.body().path("code").asString()).isEqualTo("SKU_CATEGORY_UNKNOWN");
    assertThat(
            execute(
                    "PUTAWAY",
                    "RCV-DOCK",
                    "H-09-01",
                    List.of(Map.of("sku", sku, "lotId", lot, "qty", 2)))
                .status())
        .isEqualTo(201); // 고회전 칸은 두 번째 자리 가능
    assertThat(
            execute(
                    "PUTAWAY",
                    "RCV-DOCK",
                    "A-01-01",
                    List.of(Map.of("sku", sku, "lotId", lot, "qty", 4)))
                .status())
        .isEqualTo(201); // 원래 자리에 더 넣기
  }

  /** SKU 투영에 상품 실물 치수(2026-11-16 — 상품 이벤트 대신 시험 준비). */
  void projectionWithDimensions(String sku, int w, int d, int h, Integer weightG, String source) {
    jdbc.update(
        "INSERT INTO sku_projection (sku, unit_type, storage_type, weight_g, width_mm, depth_mm, height_mm,"
            + " dimensions_source, state, product_version, updated_at)"
            + " VALUES (?, 'E', 'AMBIENT', ?, ?, ?, ?, ?, 'ACTIVE', 1, now())",
        sku,
        weightG,
        w,
        d,
        h,
        source);
  }

  /** 수령 → 정상 검수까지(수령 위치 UNSTOWED). 반환 = lotId. */
  String inspected(String sku, int qty) {
    String receiptId = "RCV-" + UUID.randomUUID();
    assertThat(
            postReceipt(
                    UUID.randomUUID().toString(),
                    receiptOf(receiptId, List.of(line(sku, qty, 0, null, null))))
                .status())
        .isEqualTo(201);
    String lot =
        get(INBOUND, "/internal/receipts/" + receiptId)
            .body()
            .path("lines")
            .path(0)
            .path("lotId")
            .asString();
    assertThat(
            execute(
                    "INSPECT",
                    "RCV-DOCK",
                    null,
                    List.of(
                        Map.of("sku", sku, "lotId", lot, "qty", qty, "resultQuality", "NORMAL")))
                .status())
        .isEqualTo(201);
    return lot;
  }

  /**
   * 상품 실물 치수(2026-11-16): 치수가 있는 SKU 는 더미 크기 대신 그 치수로 칸 용량을 계산한다(칸 300×200×100 × 0.8 ÷ 상품
   * 100×100×100 = 4개 — 더미 S 25·M 3·L 0 과 다르다). 어느 방향으로도 칸에 안 들어가는 상품은 용량 0.
   */
  @Test
  void productDimensionsDecideShelfCapacity() {
    shelf("D-09-01", "STORAGE", 300, 200, 100, false);
    shelf("D-09-02", "STORAGE", 1000, 600, 400, false);
    awaitLocations(5);
    String sku = newSku();
    handlingOn(sku);
    projectionWithDimensions(sku, 100, 100, 100, 600, "MEASURED");
    String lot = inspected(sku, 9);

    Res over =
        execute(
            "PUTAWAY", "RCV-DOCK", "D-09-01", List.of(Map.of("sku", sku, "lotId", lot, "qty", 5)));
    assertThat(over.status()).isEqualTo(409);
    assertThat(over.body().path("code").asString()).isEqualTo("LOCATION_CAPACITY_EXCEEDED");
    assertThat(
            execute(
                    "PUTAWAY",
                    "RCV-DOCK",
                    "D-09-01",
                    List.of(Map.of("sku", sku, "lotId", lot, "qty", 4)))
                .status())
        .isEqualTo(201);

    // 이동 배정도 같은 크기: 표시 MEASURED, 도착 칸 용량 1000×600×400 × 0.8 ÷ 1,000,000 = 192
    Res moved =
        move("/internal/move-allocations", moveBody("MV-DIM-1", sku, lot, "D-09-01", "D-09-02", 4));
    assertThat(moved.status()).as(moved.body().toString()).isEqualTo(201);
    assertThat(moved.body().path("sizeClass").asString()).isEqualTo("MEASURED");
    assertThat(moved.body().path("destinationCapacity").asInt()).isEqualTo(192);

    // 가장 긴 변 1,100mm 상품은 부피로는 들어가도 1,000mm 칸에 못 놓는다
    String longSku = newSku();
    handlingOn(longSku);
    projectionWithDimensions(longSku, 50, 1100, 50, 300, "ESTIMATED");
    String longLot = inspected(longSku, 1);
    Res tooLong =
        execute(
            "PUTAWAY",
            "RCV-DOCK",
            "D-09-02",
            List.of(Map.of("sku", longSku, "lotId", longLot, "qty", 1)));
    assertThat(tooLong.status()).isEqualTo(409);
    assertThat(tooLong.body().path("code").asString()).isEqualTo("LOCATION_CAPACITY_EXCEEDED");
  }

  /** 수령 → 검수 → 칸별 적치(같은 LOT 을 여러 칸에). 반환 = lotId. */
  String stockedAt(String sku, String lotRef, String expiry, Map<String, Integer> byShelf) {
    projection(sku, "AMBIENT");
    int total = byShelf.values().stream().mapToInt(Integer::intValue).sum();
    String receiptId = "RCV-" + UUID.randomUUID();
    assertThat(
            postReceipt(
                    UUID.randomUUID().toString(),
                    receiptOf(receiptId, List.of(line(sku, total, 0, lotRef, expiry))))
                .status())
        .isEqualTo(201);
    String lot =
        get(INBOUND, "/internal/receipts/" + receiptId)
            .body()
            .path("lines")
            .path(0)
            .path("lotId")
            .asString();
    assertThat(
            execute(
                    "INSPECT",
                    "RCV-DOCK",
                    null,
                    List.of(
                        Map.of("sku", sku, "lotId", lot, "qty", total, "resultQuality", "NORMAL")))
                .status())
        .isEqualTo(201);
    byShelf.forEach(
        (shelf, q) ->
            assertThat(
                    execute(
                            "PUTAWAY",
                            "RCV-DOCK",
                            shelf,
                            List.of(Map.of("sku", sku, "lotId", lot, "qty", q)))
                        .status())
                .isEqualTo(201));
    return lot;
  }

  int partQty(String reservationId, String state) {
    return jdbc.queryForObject(
        "SELECT COALESCE(SUM(qty), 0) FROM reservation_part WHERE reservation_id = ? AND state = ?",
        Integer.class,
        reservationId,
        state);
  }

  /**
   * 사용자 결정(2026-11-08): 격리로 모자라면 그 칸에 배정된 주문부터 보류하고(예약 순서가 아니라), 같은 SKU 다른 적격 LOT 으로 다시 잡은
   * 뒤(ADR-0042 결정 1) 남은 것만 보류.
   */
  @Test
  void quarantineBlocksOrdersAllocatedAtThatShelfFirstAndResecuresFromAnotherLot() {
    location("PAK-A-01", "PACKING", "AMBIENT", "ACTIVE", 1);
    shelf("A-01-02", "STORAGE", 0, 0, 0, true); // 같은 LOT 을 두 칸에 — 고회전 칸이라 가능(한 상품 한 자리 예외)
    awaitLocations(5);
    String sku = newSku();
    handlingOn(sku);
    String lotA =
        stockedAt(
            sku, "REF-A", "2027-06-30", new LinkedHashMap<>(Map.of("A-01-01", 5, "A-01-02", 5)));
    String lotB = stockedAt(sku, "REF-B", "2027-12-31", Map.of("A-01-01", 3));

    // X(먼저) 5 → A-01-01 배정, Y(나중) 5 → A-01-02 배정 (FEFO 로 둘 다 LOT A)
    JsonNode x = confirmedAndAllocated("ORD-SX", sku, 5);
    JsonNode y = confirmedAndAllocated("ORD-SY", sku, 5);
    assertThat(x.path("parts").path(0).path("lotId").asString()).isEqualTo(lotA);
    assertThat(x.path("parts").path(0).path("allocations").path(0).path("locationCode").asString())
        .isEqualTo("A-01-01");
    assertThat(y.path("parts").path(0).path("allocations").path(0).path("locationCode").asString())
        .isEqualTo("A-01-02");
    String rx = x.path("reservationId").asString();
    String ry = y.path("reservationId").asString();

    // A-01-01 의 LOT A 5개 격리 → 그 칸에 배정된 X 가 보류 대상(나중 예약 Y 가 아니라)
    Res q = quality("QUARANTINE", "QD-SHELF", sku, lotA, 5);
    assertThat(q.status()).as(q.body().toString()).isEqualTo(201);
    assertThat(partQty(ry, "BLOCKED")).isZero();
    assertThat(partQty(ry, "CONFIRMED")).isEqualTo(5);
    // X: LOT B(빈 3개)로 다시 잡고, 남은 2 만 보류
    assertThat(partQty(rx, "BLOCKED")).isEqualTo(2);
    assertThat(
            jdbc.queryForObject(
                "SELECT COALESCE(SUM(qty), 0) FROM reservation_part WHERE reservation_id = ?"
                    + " AND state = 'CONFIRMED' AND lot_id = ?",
                Integer.class,
                rx,
                lotB))
        .isEqualTo(3);
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM outbox_event WHERE type = 'ReservationBlocked'"
                    + " AND aggregateid = ? AND payload::text LIKE '%\"blockedQty\": 2%'",
                Integer.class, rx))
        .isEqualTo(1);
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM outbox_event WHERE type = 'ReservationBlocked' AND aggregateid = ?",
                Integer.class,
                ry))
        .isZero();
    // 총량: H13 Q5 E8 R8(Y5 + X 의 LOT B 3) A0
    JsonNode av = availability(sku);
    assertThat(av.path("quarantined").asInt()).isEqualTo(5);
    assertThat(av.path("sellable").asInt()).isEqualTo(8);
    assertThat(av.path("reserved").asInt()).isEqualTo(8);
    assertThat(av.path("available").asInt()).isZero();
  }

  /**
   * IV-9 마감세일(0.51.0): LOT 지정 줄은 그 LOT 에서만 잡고, 같은 SKU 일반 줄은 남은 것에서 FEFO(마감 LOT 을 피하지 않음). 지정 줄은 격리
   * 뒤 재확보도 그 LOT 안에서만 — 다른 LOT 에 가용이 있어도 이행부족으로 남는다. LOT 가용 조회는 요청 순서대로.
   */
  @Test
  void lotPinnedLinesStayInTheirLotThroughResecureAndLotAvailabilityFollows() {
    String sku = newSku();
    handlingOn(sku);
    String lotA = stockedAt(sku, "REF-PA", "2027-06-30", Map.of("A-01-01", 5));
    String lotB = stockedAt(sku, "REF-PB", "2027-12-31", Map.of("A-01-01", 3));

    Res la =
        get(
            ORCH,
            "/internal/lot-availability?mfcId="
                + mfc
                + "&sku="
                + sku
                + "&lotId="
                + lotB
                + "&lotId="
                + lotA
                + "&lotId=LOT-NONE");
    assertThat(la.status()).as(la.body().toString()).isEqualTo(200);
    JsonNode items = la.body().path("items");
    assertThat(items.path(0).path("lotId").asString()).isEqualTo(lotB);
    assertThat(items.path(0).path("available").asInt()).isEqualTo(3);
    assertThat(items.path(0).path("shippableAvailable").asInt()).isEqualTo(3);
    assertThat(items.path(0).path("expiryDate").asString()).isEqualTo("2027-12-31");
    assertThat(items.path(1).path("available").asInt()).isEqualTo(5);
    assertThat(items.path(2).path("found").asBoolean()).isFalse();
    assertThat(items.path(2).path("available").asInt()).isZero();

    // 지정 줄이 없는 orderLineId 면 400
    Res noLine =
        reserve(
            UUID.randomUUID().toString(),
            Map.of(
                "orderId",
                "ORD-PIN0",
                "mfcId",
                mfc,
                "lines",
                List.of(Map.of("sku", sku, "qty", 1, "lotConstraint", Map.of("lotId", lotB)))));
    assertThat(noLine.status()).isEqualTo(400);

    // L1 = LOT B 2개(지정), L2 = 일반 4개 → FEFO 로 LOT A
    Res ok =
        reserve(
            UUID.randomUUID().toString(),
            Map.of(
                "orderId",
                "ORD-PIN",
                "mfcId",
                mfc,
                "lines",
                List.of(
                    Map.of(
                        "orderLineId",
                        "L1",
                        "sku",
                        sku,
                        "qty",
                        2,
                        "lotConstraint",
                        Map.of("lotId", lotB)),
                    Map.of("orderLineId", "L2", "sku", sku, "qty", 4))));
    assertThat(ok.status()).as(ok.body().toString()).isEqualTo(201);
    String rid = ok.body().path("resultId").asString();
    assertThat(
            jdbc.queryForObject(
                "SELECT COALESCE(SUM(qty), 0) FROM reservation_part WHERE reservation_id = ?"
                    + " AND order_line_id = 'L1' AND lot_id = ?",
                Integer.class,
                rid,
                lotB))
        .isEqualTo(2);
    assertThat(
            jdbc.queryForObject(
                "SELECT COALESCE(SUM(qty), 0) FROM reservation_part WHERE reservation_id = ?"
                    + " AND order_line_id = 'L2' AND lot_id = ?",
                Integer.class,
                rid,
                lotA))
        .isEqualTo(4);

    // LOT B 는 1개 남음 — 2개 지정은 다른 LOT(A 1개 남음)을 섞지 않고 422
    Res short2 =
        reserve(
            UUID.randomUUID().toString(),
            Map.of(
                "orderId",
                "ORD-PIN2",
                "mfcId",
                mfc,
                "lines",
                List.of(
                    Map.of(
                        "orderLineId",
                        "L1",
                        "sku",
                        sku,
                        "qty",
                        2,
                        "lotConstraint",
                        Map.of("lotId", lotB)))));
    assertThat(short2.status()).isEqualTo(422);
    assertThat(short2.body().path("code").asString()).isEqualTo("INSUFFICIENT_STOCK");
    assertThat(short2.body().path("details").path(0).path("reason").asString())
        .startsWith("NO_ELIGIBLE_LOT")
        .contains("eligibleQty=1")
        .endsWith("lotId=" + lotB);

    // 확정·위치 배정 → 피킹 지시는 L1 을 LOT B 칸으로
    assertThat(
            post(
                    ORCH,
                    "order-orchestration-service",
                    "/internal/reservations/" + rid + "/confirmations",
                    UUID.randomUUID().toString(),
                    Map.of("orderId", "ORD-PIN", "paymentAttemptId", "PAY-PIN"))
                .status())
        .isEqualTo(200);
    Res a =
        post(
            INBOUND,
            "mfc-fulfillment-service",
            "/internal/reservations/" + rid + "/location-allocations",
            UUID.randomUUID().toString(),
            Map.of());
    assertThat(a.status()).as(a.body().toString()).isEqualTo(200);
    for (JsonNode part : a.body().path("parts")) {
      if (part.path("orderLineId").asString().equals("L1")) {
        assertThat(part.path("lotId").asString()).isEqualTo(lotB);
      }
    }

    // LOT B 3개 격리 → L1 2개 보류. LOT A 에 1개 가용이 있어도 지정 줄은 그리로 다시 잡지 않는다
    Res q = quality("QUARANTINE", "QD-PIN", sku, lotB, 3);
    assertThat(q.status()).as(q.body().toString()).isEqualTo(201);
    assertThat(partQty(rid, "BLOCKED")).isEqualTo(2);
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM reservation_part WHERE reservation_id = ?"
                    + " AND order_line_id = 'L1' AND lot_id = ? AND state IN ('HELD','CONFIRMED')",
                Integer.class,
                rid,
                lotA))
        .isZero();
    assertThat(availability(sku).path("available").asInt()).isEqualTo(1);
  }

  /** 결제 중(HELD) 예약이 격리로 모자라게 되면 확정을 거절한다 — 사가가 결제를 보상 취소한다. */
  @Test
  void heldReservationThatLostStockIsNotConfirmed() {
    String sku = newSku();
    handlingOn(sku);
    stocked(sku, 5);
    Res held =
        reserve(
            UUID.randomUUID().toString(),
            Map.of(
                "orderId",
                "ORD-HS",
                "mfcId",
                mfc,
                "lines",
                List.of(Map.of("orderLineId", "L1", "sku", sku, "qty", 4))));
    String rid = held.body().path("resultId").asString();
    JsonNode planPart =
        get(ORCH, "/internal/reservations/" + rid + "/pick-plan").body().path("parts").path(0);
    String lot = planPart.path("lotId").asString();
    // 피킹 계획에 LOT 번호(0.21.0, IV-4) — 피킹 PDA 대조용
    assertThat(planPart.path("lotNo").asString()).startsWith("L").hasSizeLessThanOrEqualTo(20);
    // 격리 3 → E2, R4 → 2 보류(다른 LOT 없음), 남은 HELD 2
    assertThat(quality("QUARANTINE", "QD-HS", sku, lot, 3).status()).isEqualTo(201);
    assertThat(partQty(rid, "BLOCKED")).isEqualTo(2);
    assertThat(partQty(rid, "HELD")).isEqualTo(2);
    Res confirm =
        post(
            ORCH,
            "order-orchestration-service",
            "/internal/reservations/" + rid + "/confirmations",
            UUID.randomUUID().toString(),
            Map.of("orderId", "ORD-HS", "paymentAttemptId", "PAY-HS"));
    assertThat(confirm.status()).isEqualTo(409);
    assertThat(confirm.body().path("code").asString()).isEqualTo("RESERVATION_SHORT");
  }

  /** 확정 예약 + 위치 배정(V11) — 배정 결과(PickPlan)를 돌려준다. */
  JsonNode confirmedAndAllocated(String orderId, String sku, int qty) {
    String rid =
        reserve(
                UUID.randomUUID().toString(),
                Map.of(
                    "orderId",
                    orderId,
                    "mfcId",
                    mfc,
                    "lines",
                    List.of(Map.of("orderLineId", "L1", "sku", sku, "qty", qty))))
            .body()
            .path("resultId")
            .asString();
    assertThat(
            post(
                    ORCH,
                    "order-orchestration-service",
                    "/internal/reservations/" + rid + "/confirmations",
                    UUID.randomUUID().toString(),
                    Map.of("orderId", orderId, "paymentAttemptId", "PAY-" + orderId))
                .status())
        .isEqualTo(200);
    Res a =
        post(
            INBOUND,
            "mfc-fulfillment-service",
            "/internal/reservations/" + rid + "/location-allocations",
            UUID.randomUUID().toString(),
            Map.of());
    assertThat(a.status()).as(a.body().toString()).isEqualTo(200);
    return a.body();
  }

  JsonNode snapshotLine(String sku, String location) {
    for (JsonNode n :
        get(ORCH, "/internal/snapshots?mfcId=" + mfc + "&sku=" + sku).body().path("items")) {
      if (n.path("locationCode").asString().equals(location)
          && n.path("workState").asString().equals("STORED")) {
        return n;
      }
    }
    return mapper.createObjectNode();
  }

  @Test
  void reservationsAreAllocatedToShelvesAndPickingConsumesOrMovesTheAllocation() {
    location("PAK-A-01", "PACKING", "AMBIENT", "ACTIVE", 1);
    shelf("A-01-02", "STORAGE", 0, 0, 0, true); // 같은 LOT 을 두 칸에 — 고회전 칸이라 가능(한 상품 한 자리 예외)
    awaitLocations(5);
    String sku = newSku();
    handlingOn(sku);
    projection(sku, "AMBIENT");
    // 같은 LOT 10개: A-01-01 에 7, A-01-02 에 3
    String receiptId = "RCV-" + UUID.randomUUID();
    assertThat(
            postReceipt(
                    UUID.randomUUID().toString(),
                    receiptOf(receiptId, List.of(line(sku, 10, 0, null, null))))
                .status())
        .isEqualTo(201);
    String lot =
        get(INBOUND, "/internal/receipts/" + receiptId)
            .body()
            .path("lines")
            .path(0)
            .path("lotId")
            .asString();
    assertThat(
            execute(
                    "INSPECT",
                    "RCV-DOCK",
                    null,
                    List.of(Map.of("sku", sku, "lotId", lot, "qty", 10, "resultQuality", "NORMAL")))
                .status())
        .isEqualTo(201);
    assertThat(
            execute(
                    "PUTAWAY",
                    "RCV-DOCK",
                    "A-01-01",
                    List.of(Map.of("sku", sku, "lotId", lot, "qty", 7)))
                .status())
        .isEqualTo(201);
    assertThat(
            execute(
                    "PUTAWAY",
                    "RCV-DOCK",
                    "A-01-02",
                    List.of(Map.of("sku", sku, "lotId", lot, "qty", 3)))
                .status())
        .isEqualTo(201);

    // 주문 A 5개: 한 칸(A-01-01, 7)에서 다 집을 수 있다 → 한 칸 배정
    JsonNode a = confirmedAndAllocated("ORD-ALC-A", sku, 5);
    JsonNode pa = a.path("parts").path(0);
    assertThat(pa.path("allocations").size()).isEqualTo(1);
    assertThat(pa.path("allocations").path(0).path("locationCode").asString()).isEqualTo("A-01-01");
    assertThat(pa.path("allocations").path(0).path("qty").asInt()).isEqualTo(5);
    assertThat(pa.path("unallocatedQty").asInt()).isZero();
    assertThat(pa.path("locations").path(0).path("allocatedQty").asInt()).isEqualTo(5);
    String ridA = a.path("reservationId").asString();
    // 다시 불러도 그대로(멱등)
    Res again =
        post(
            INBOUND,
            "mfc-fulfillment-service",
            "/internal/reservations/" + ridA + "/location-allocations",
            UUID.randomUUID().toString(),
            Map.of());
    assertThat(again.body().path("parts").path(0).path("allocations").size()).isEqualTo(1);
    assertThat(again.body().path("parts").path(0).path("allocations").path(0).path("qty").asInt())
        .isEqualTo(5);

    // 주문 B 4개: 남은 가용 A-01-01 2·A-01-02 3 — 한 칸으로 안 되니 많은 칸부터(A-01-02 3, A-01-01 1)
    JsonNode b = confirmedAndAllocated("ORD-ALC-B", sku, 4);
    JsonNode pb = b.path("parts").path(0);
    assertThat(pb.path("allocations").path(0).path("locationCode").asString()).isEqualTo("A-01-02");
    assertThat(pb.path("allocations").path(0).path("qty").asInt()).isEqualTo(3);
    assertThat(pb.path("allocations").path(1).path("locationCode").asString()).isEqualTo("A-01-01");
    assertThat(pb.path("allocations").path(1).path("qty").asInt()).isEqualTo(1);
    String ridB = b.path("reservationId").asString();

    // 위치별 가용: A-01-01 7 − 배정 6 = 1, A-01-02 3 − 3 = 0
    JsonNode s1 = snapshotLine(sku, "A-01-01");
    assertThat(s1.path("allocatedQty").asInt()).isEqualTo(6);
    assertThat(s1.path("pickableQty").asInt()).isEqualTo(1);
    assertThat(snapshotLine(sku, "A-01-02").path("pickableQty").asInt()).isZero();

    // B 가 A-01-01 에서 2개(배정 1 + 남는 1) → 허용, A-01-02 배정은 2 로 줄어든다
    Map<String, Object> two = Map.of("orderLineId", "L1", "sku", sku, "lotId", lot, "qty", 2);
    assertThat(pickPack("PICK", ridB, "A-01-01", "PAK-A-01", List.of(two)).status()).isEqualTo(201);
    JsonNode pb2 =
        get(ORCH, "/internal/reservations/" + ridB + "/pick-plan").body().path("parts").path(0);
    assertThat(pb2.path("allocations").size()).isEqualTo(1);
    assertThat(pb2.path("allocations").path(0).path("locationCode").asString())
        .isEqualTo("A-01-02");
    assertThat(pb2.path("allocations").path(0).path("qty").asInt()).isEqualTo(2);
    // A-01-01 에 남은 5 는 A 몫 — B 가 더 집으면 거절
    Map<String, Object> one = Map.of("orderLineId", "L1", "sku", sku, "lotId", lot, "qty", 1);
    Res steal = pickPack("PICK", ridB, "A-01-01", "PAK-A-01", List.of(one));
    assertThat(steal.status()).isEqualTo(409);
    assertThat(steal.body().path("code").asString()).isEqualTo("LOCATION_ALLOCATED_TO_OTHER");

    // A 는 배정대로 5개 → 배정 소진
    Map<String, Object> five = Map.of("orderLineId", "L1", "sku", sku, "lotId", lot, "qty", 5);
    assertThat(pickPack("PICK", ridA, "A-01-01", "PAK-A-01", List.of(five)).status())
        .isEqualTo(201);
    JsonNode pa2 =
        get(ORCH, "/internal/reservations/" + ridA + "/pick-plan").body().path("parts").path(0);
    assertThat(pa2.path("allocations").size()).isZero();
    assertThat(pa2.path("unallocatedQty").asInt()).isZero();
    JsonNode s2 = snapshotLine(sku, "A-01-02");
    assertThat(s2.path("qty").asInt()).isEqualTo(3);
    assertThat(s2.path("allocatedQty").asInt()).isEqualTo(2);
    assertThat(s2.path("pickableQty").asInt()).isEqualTo(1);
  }

  /**
   * 위치 배정은 실사로 잠긴 칸을 고르지 않는다(0.36.0): 계획 잠금 칸을 건너 다른 칸, mfc-location COUNT_LOCKED 까지 모두 잠기면 전처럼
   * 미배정.
   */
  @Test
  void locationAllocationSkipsCountLockedLocations() {
    String s1 = TestJwt.operator("pls1", List.of("MFC_SUPERVISOR"), List.of(mfc));
    shelf("A-01-02", "STORAGE", 0, 0, 0, true); // 같은 LOT 을 두 칸에 — 고회전 칸
    awaitLocations(4);
    String sku = newSku();
    handlingOn(sku);
    projection(sku, "AMBIENT");
    String receiptId = "RCV-" + UUID.randomUUID();
    assertThat(
            postReceipt(
                    UUID.randomUUID().toString(),
                    receiptOf(receiptId, List.of(line(sku, 10, 0, null, null))))
                .status())
        .isEqualTo(201);
    String lot =
        get(INBOUND, "/internal/receipts/" + receiptId)
            .body()
            .path("lines")
            .path(0)
            .path("lotId")
            .asString();
    assertThat(
            execute(
                    "INSPECT",
                    "RCV-DOCK",
                    null,
                    List.of(Map.of("sku", sku, "lotId", lot, "qty", 10, "resultQuality", "NORMAL")))
                .status())
        .isEqualTo(201);
    assertThat(
            execute(
                    "PUTAWAY",
                    "RCV-DOCK",
                    "A-01-01",
                    List.of(Map.of("sku", sku, "lotId", lot, "qty", 7)))
                .status())
        .isEqualTo(201);
    assertThat(
            execute(
                    "PUTAWAY",
                    "RCV-DOCK",
                    "A-01-02",
                    List.of(Map.of("sku", sku, "lotId", lot, "qty", 3)))
                .status())
        .isEqualTo(201);

    // 잠금 없으면 3개는 한 칸 중 가용 적은 A-01-02 — 그 칸을 실사 계획으로 잠그면 A-01-01
    Res planned =
        count(s1, "/count-plans", Map.of("locationCodes", List.of("A-01-02"), "reason", "순환 실사"));
    assertThat(planned.status()).as(planned.body().toString()).isEqualTo(201);
    JsonNode xr = confirmedAndAllocated("ORD-PLK-X", sku, 3);
    JsonNode x = xr.path("parts").path(0);
    assertThat(x.path("allocations").size()).isEqualTo(1);
    assertThat(x.path("allocations").path(0).path("locationCode").asString()).isEqualTo("A-01-01");
    assertThat(x.path("allocations").path(0).path("qty").asInt()).isEqualTo(3);
    assertThat(x.path("unallocatedQty").asInt()).isZero();

    // A-01-01 도 mfc-location COUNT_LOCKED → 고를 칸이 없다: 예전 부족과 같이 200·전부 미배정
    location("A-01-01", "STORAGE", "AMBIENT", "COUNT_LOCKED", 2);
    awaitSql(
        "SELECT count(*) FROM location_projection WHERE mfc_id = '"
            + mfc
            + "' AND location_code = 'A-01-01' AND state = 'COUNT_LOCKED'",
        1);
    JsonNode y = confirmedAndAllocated("ORD-PLK-Y", sku, 2).path("parts").path(0);
    assertThat(y.path("allocations").size()).isZero();
    assertThat(y.path("unallocatedQty").asInt()).isEqualTo(2);
    // 이미 배정된 X 의 몫은 잠겨도 그대로
    JsonNode x2 =
        get(ORCH, "/internal/reservations/" + xr.path("reservationId").asString() + "/pick-plan")
            .body()
            .path("parts")
            .path(0);
    assertThat(x2.path("allocations").path(0).path("qty").asInt()).isEqualTo(3);
  }

  /** 피킹 도착지 = 장바구니, 포장 = 장바구니 → 패킹대(2026-11-17 PDA 요청 P1·P2). */
  @Test
  void pickIntoCartThenPackMovesCartToPackingStation() {
    location("PAK-A-01", "PACKING", "AMBIENT", "ACTIVE", 1);
    location("CRT-A-01", "CART", "AMBIENT", "ACTIVE", 1);
    awaitLocations(5);
    String sku = newSku();
    handlingOn(sku);
    stocked(sku, 10);
    String reservationId =
        reserve(
                UUID.randomUUID().toString(),
                Map.of(
                    "orderId",
                    "ORD-CART",
                    "mfcId",
                    mfc,
                    "lines",
                    List.of(Map.of("orderLineId", "L1", "sku", sku, "qty", 3))))
            .body()
            .path("resultId")
            .asString();
    assertThat(
            post(
                    ORCH,
                    "order-orchestration-service",
                    "/internal/reservations/" + reservationId + "/confirmations",
                    UUID.randomUUID().toString(),
                    Map.of("orderId", "ORD-CART", "paymentAttemptId", "PAY-C"))
                .status())
        .isEqualTo(200);
    String lot =
        get(ORCH, "/internal/reservations/" + reservationId + "/pick-plan")
            .body()
            .path("parts")
            .path(0)
            .path("lotId")
            .asString();
    Map<String, Object> three = Map.of("orderLineId", "L1", "sku", sku, "lotId", lot, "qty", 3);
    Map<String, Object> two = Map.of("orderLineId", "L1", "sku", sku, "lotId", lot, "qty", 2);

    // 선반 → 장바구니 PICKED 3
    assertThat(pickPack("PICK", reservationId, "A-01-01", "CRT-A-01", List.of(three)).status())
        .isEqualTo(201);
    assertThat(unitQty(sku, "CRT-A-01", "PICKED")).isEqualTo(3);

    // 장바구니 안에서 포장(도착지 없음)·선반으로 포장은 거절 — 포장된 물건은 포장 구역에만
    Res inCart = pickPack("PACK", reservationId, "CRT-A-01", null, List.of(two));
    assertThat(inCart.status()).isEqualTo(409);
    assertThat(inCart.body().path("code").asString()).isEqualTo("LOCATION_ZONE_MISMATCH");
    assertThat(pickPack("PACK", reservationId, "CRT-A-01", "A-01-01", List.of(two)).status())
        .isEqualTo(409);

    // 장바구니 → 패킹대 PACKED 2(장바구니에 PICKED 1 남음), 총량 불변 H10/E10/R3/A7
    assertThat(pickPack("PACK", reservationId, "CRT-A-01", "PAK-A-01", List.of(two)).status())
        .isEqualTo(201);
    assertThat(unitQty(sku, "CRT-A-01", "PICKED")).isEqualTo(1);
    assertThat(unitQty(sku, "PAK-A-01", "PACKED")).isEqualTo(2);
    JsonNode av = availability(sku);
    assertThat(av.path("onHand").asInt()).isEqualTo(10);
    assertThat(av.path("reserved").asInt()).isEqualTo(3);
    assertThat(av.path("available").asInt()).isEqualTo(7);

    // 집품 뒤 취소: 장바구니의 PICKED 1 + 패킹대의 PACKED 2 를 각 위치로
    Res cancelled =
        post(
            INBOUND,
            "mfc-fulfillment-service",
            "/internal/reservations/" + reservationId + "/cancel-returns",
            UUID.randomUUID().toString(),
            Map.of(
                "reason",
                "CANCEL_AFTER_PICK",
                "returns",
                List.of(
                    Map.of(
                        "orderLineId",
                        "L1",
                        "sku",
                        sku,
                        "lotId",
                        lot,
                        "locationCode",
                        "CRT-A-01",
                        "workState",
                        "PICKED",
                        "qty",
                        1),
                    Map.of(
                        "orderLineId",
                        "L1",
                        "sku",
                        sku,
                        "lotId",
                        lot,
                        "locationCode",
                        "PAK-A-01",
                        "workState",
                        "PACKED",
                        "qty",
                        2))));
    assertThat(cancelled.status()).as(cancelled.body().toString()).isEqualTo(200);
    assertThat(unitQty(sku, "CRT-A-01", "CANCEL_RETURN_PENDING")).isEqualTo(1);
    assertThat(unitQty(sku, "PAK-A-01", "CANCEL_RETURN_PENDING")).isEqualTo(2);
  }

  int unitQty(String sku, String location, String workState) {
    Integer q =
        jdbc.queryForObject(
            "SELECT coalesce(sum(qty), 0) FROM stock_unit WHERE mfc_id = ? AND sku = ?"
                + " AND location_code = ? AND work_state = ?",
            Integer.class,
            mfc,
            sku,
            location,
            workState);
    return q == null ? 0 : q;
  }

  @Test
  void pickAndPackMoveReservedUnitsWithoutChangingTotals() {
    location("PAK-A-01", "PACKING", "AMBIENT", "ACTIVE", 1);
    awaitLocations(4);
    String sku = newSku();
    handlingOn(sku);
    stocked(sku, 10);
    Res held =
        reserve(
            UUID.randomUUID().toString(),
            Map.of(
                "orderId",
                "ORD-PICK",
                "mfcId",
                mfc,
                "lines",
                List.of(Map.of("orderLineId", "L1", "sku", sku, "qty", 4))));
    String reservationId = held.body().path("resultId").asString();

    // 확정 전에는 집품 못 한다
    JsonNode plan = get(ORCH, "/internal/reservations/" + reservationId + "/pick-plan").body();
    JsonNode part = plan.path("parts").path(0);
    String lot = part.path("lotId").asString();
    assertThat(part.path("qty").asInt()).isEqualTo(4);
    assertThat(part.path("locations").path(0).path("locationCode").asString()).isEqualTo("A-01-01");
    assertThat(part.path("locations").path(0).path("qty").asInt()).isEqualTo(10);
    Map<String, Object> line = Map.of("orderLineId", "L1", "sku", sku, "lotId", lot, "qty", 3);
    assertThat(pickPack("PICK", reservationId, "A-01-01", "PAK-A-01", List.of(line)).status())
        .isEqualTo(409);
    assertThat(
            post(
                    ORCH,
                    "order-orchestration-service",
                    "/internal/reservations/" + reservationId + "/confirmations",
                    UUID.randomUUID().toString(),
                    Map.of("orderId", "ORD-PICK", "paymentAttemptId", "PAY-P"))
                .status())
        .isEqualTo(200);

    // 포장 구역이 아닌 도착지, 예약에 없는 LOT, 남은 양 초과는 거절
    assertThat(pickPack("PICK", reservationId, "A-01-01", "C-01-01", List.of(line)).status())
        .isEqualTo(409);
    Res wrongLot =
        pickPack(
            "PICK",
            reservationId,
            "A-01-01",
            "PAK-A-01",
            List.of(Map.of("orderLineId", "L1", "sku", sku, "lotId", "LOT-NONE", "qty", 1)));
    assertThat(wrongLot.status()).isIn(400, 422);
    Res tooMany =
        pickPack(
            "PICK",
            reservationId,
            "A-01-01",
            "PAK-A-01",
            List.of(Map.of("orderLineId", "L1", "sku", sku, "lotId", lot, "qty", 5)));
    assertThat(tooMany.status()).isEqualTo(422);
    assertThat(tooMany.body().path("code").asString()).isEqualTo("PICK_QTY_EXCEEDED");

    // 3 집품 → 총량 불변(H10/E10/R4/A6), 선반 7·포장대 PICKED 3
    assertThat(pickPack("PICK", reservationId, "A-01-01", "PAK-A-01", List.of(line)).status())
        .isEqualTo(201);
    JsonNode av = availability(sku);
    assertThat(av.path("onHand").asInt()).isEqualTo(10);
    assertThat(av.path("sellable").asInt()).isEqualTo(10);
    assertThat(av.path("reserved").asInt()).isEqualTo(4);
    assertThat(av.path("available").asInt()).isEqualTo(6);
    JsonNode after = get(ORCH, "/internal/reservations/" + reservationId + "/pick-plan").body();
    assertThat(after.path("parts").path(0).path("pickedQty").asInt()).isEqualTo(3);
    assertThat(after.path("parts").path(0).path("locations").path(0).path("qty").asInt())
        .isEqualTo(7);

    // 포장은 집품한 만큼만, 같은 포장대에서 PICKED → PACKED
    Map<String, Object> pack = Map.of("orderLineId", "L1", "sku", sku, "lotId", lot, "qty", 4);
    assertThat(pickPack("PACK", reservationId, "PAK-A-01", null, List.of(pack)).status())
        .isEqualTo(422);
    assertThat(pickPack("PACK", reservationId, "PAK-A-01", null, List.of(line)).status())
        .isEqualTo(201);
    assertThat(
            jdbc.queryForObject(
                "SELECT qty FROM stock_unit WHERE mfc_id = ? AND sku = ? AND location_code ="
                    + " 'PAK-A-01' AND work_state = 'PACKED'",
                Integer.class,
                mfc,
                sku))
        .isEqualTo(3);
    assertThat(availability(sku).path("available").asInt()).isEqualTo(6);

    // 집품 뒤에는 단순 해제 불가(IV-08 전)
    Res release =
        post(
            ORCH,
            "order-orchestration-service",
            "/internal/reservations/" + reservationId + "/releases",
            UUID.randomUUID().toString(),
            Map.of("reason", "CANCEL_BEFORE_PICK"));
    assertThat(release.status()).isEqualTo(409);
    assertThat(release.body().path("code").asString()).isEqualTo("RESERVATION_PICKED");

    // 집품 뒤 취소(IV-08, ADR-0046): 포장한 3개를 위치와 함께 빠짐없이 — 모자라면 409
    String cr = "/internal/reservations/" + reservationId + "/cancel-returns";
    Map<String, Object> partial =
        Map.of(
            "reason",
            "CANCEL_AFTER_PICK",
            "returns",
            List.of(
                Map.of(
                    "orderLineId",
                    "L1",
                    "sku",
                    sku,
                    "lotId",
                    lot,
                    "locationCode",
                    "PAK-A-01",
                    "workState",
                    "PACKED",
                    "qty",
                    2)));
    Res mismatch =
        post(INBOUND, "mfc-fulfillment-service", cr, UUID.randomUUID().toString(), partial);
    assertThat(mismatch.status()).isEqualTo(409);
    assertThat(mismatch.body().path("code").asString()).isEqualTo("RETURN_MISMATCH");
    Map<String, Object> all =
        Map.of(
            "reason",
            "CANCEL_AFTER_PICK",
            "returns",
            List.of(
                Map.of(
                    "orderLineId",
                    "L1",
                    "sku",
                    sku,
                    "lotId",
                    lot,
                    "locationCode",
                    "PAK-A-01",
                    "workState",
                    "PACKED",
                    "qty",
                    3)));
    Res cancelled = post(INBOUND, "mfc-fulfillment-service", cr, UUID.randomUUID().toString(), all);
    assertThat(cancelled.status()).as(cancelled.body().toString()).isEqualTo(200);
    assertThat(cancelled.body().path("appliedQty").asInt()).isEqualTo(4); // 집품 3 + 안 집은 1
    // 포장분은 취소 복귀 대기(판매 제외), 예약 0 — H10/E7/R0/A7
    JsonNode afterCancel = availability(sku);
    assertThat(afterCancel.path("onHand").asInt()).isEqualTo(10);
    assertThat(afterCancel.path("sellable").asInt()).isEqualTo(7);
    assertThat(afterCancel.path("reserved").asInt()).isZero();
    assertThat(afterCancel.path("available").asInt()).isEqualTo(7);
    assertThat(get(ORCH, "/internal/reservations/" + reservationId).body().path("state").asString())
        .isEqualTo("RELEASED");
    // 다시 와도 변화 없음
    assertThat(
            post(INBOUND, "mfc-fulfillment-service", cr, UUID.randomUUID().toString(), all)
                .status())
        .isEqualTo(200);

    // 복귀 칸 규칙(#59): 추천 첫 칸 = 원래 칸(A-01-01), 다른 선반으로는 같은 상품 한 자리 규칙으로 409
    shelf("B-09-01", "STORAGE", 1000, 600, 400, false);
    awaitSql(
        "SELECT count(*) FROM location_projection WHERE mfc_id = '"
            + mfc
            + "' AND location_code = 'B-09-01'",
        1);
    JsonNode suggest =
        get(
                INBOUND,
                "/internal/placement-suggestions?mfcId="
                    + mfc
                    + "&sku="
                    + sku
                    + "&lotId="
                    + lot
                    + "&qty=3")
            .body();
    assertThat(suggest.path("locationCodes").path(0).asString())
        .as(suggest.toString())
        .isEqualTo("A-01-01");
    Res elsewhere =
        execute(
            "MOVE",
            "PAK-A-01",
            "B-09-01",
            List.of(Map.of("sku", sku, "lotId", lot, "qty", 3, "resultQuality", "NORMAL")));
    assertThat(elsewhere.status()).isEqualTo(409);
    assertThat(elsewhere.body().path("code").asString()).isEqualTo("SKU_ALREADY_SHELVED");

    // 선반 복귀(MOVE) → 판매 가능 회복 E10/A10
    Res back =
        execute(
            "MOVE",
            "PAK-A-01",
            "A-01-01",
            List.of(Map.of("sku", sku, "lotId", lot, "qty", 3, "resultQuality", "NORMAL")));
    assertThat(back.status()).as(back.body().toString()).isEqualTo(201);
    assertThat(availability(sku).path("sellable").asInt()).isEqualTo(10);
    assertThat(availability(sku).path("available").asInt()).isEqualTo(10);
  }

  Res handover(String packageId, String authId, int fence, String reservationId, Object line) {
    return handover(packageId, authId, fence, reservationId, line, "PAK-A-01");
  }

  Res handover(
      String packageId,
      String authId,
      int fence,
      String reservationId,
      Object line,
      String locationCode) {
    Map<String, Object> b = new LinkedHashMap<>();
    b.put("packageId", packageId);
    b.put("handoverId", "HOV-" + packageId);
    b.put("handoverAuthorizationId", authId);
    b.put("fenceVersion", fence);
    b.put("mfcId", mfc);
    b.put("orderId", "ORD-HOV");
    b.put("reservationId", reservationId);
    b.put("shipmentId", "ORD-HOV-S1");
    b.put("deliveryId", "DLV-1");
    b.put("riderId", "R-1");
    b.put("locationCode", locationCode);
    b.put("lines", List.of(line));
    return post(
        INBOUND,
        "mfc-fulfillment-service",
        "/internal/package-handovers",
        UUID.randomUUID().toString(),
        b);
  }

  /** 라이더 인계(IV-08 인계, ADR-0047): H10/E10/R4/A6 에서 포장 3+1 인계 → H6/E6/R0/A6, 같은 포장은 한 번. */
  @Test
  void handoverPostsPackedUnitsOutOncePerPackage() {
    location("PAK-A-01", "PACKING", "AMBIENT", "ACTIVE", 1);
    location("DSP-A-01", "DISPATCH_STAGING", "AMBIENT", "ACTIVE", 1);
    awaitLocations(5);
    String sku = newSku();
    handlingOn(sku);
    stocked(sku, 10);
    String rid = confirmedReservation("ORD-HOV", sku, 4);
    String lot =
        get(ORCH, "/internal/reservations/" + rid + "/pick-plan")
            .body()
            .path("parts")
            .path(0)
            .path("lotId")
            .asString();
    Map<String, Object> four = Map.of("orderLineId", "L1", "sku", sku, "lotId", lot, "qty", 4);
    Map<String, Object> three = Map.of("orderLineId", "L1", "sku", sku, "lotId", lot, "qty", 3);
    Map<String, Object> one = Map.of("orderLineId", "L1", "sku", sku, "lotId", lot, "qty", 1);
    assertThat(pickPack("PICK", rid, "A-01-01", "PAK-A-01", List.of(four)).status()).isEqualTo(201);
    assertThat(pickPack("PACK", rid, "PAK-A-01", null, List.of(three)).status()).isEqualTo(201);

    // 출하대기 랙(0.29.0, F-12): 포장분 PACKED 위치만 PAK → DSP, 총량·예약 그대로. 랙이 아닌 곳은 409
    Res wrongRack = pickPack("STAGE", null, "PAK-A-01", "A-01-01", List.of(three));
    assertThat(wrongRack.status()).isEqualTo(409);
    assertThat(wrongRack.body().path("code").asString()).isEqualTo("LOCATION_ZONE_MISMATCH");
    Res staged = pickPack("STAGE", null, "PAK-A-01", "DSP-A-01", List.of(three));
    assertThat(staged.status()).as(staged.body().toString()).isEqualTo(201);
    assertThat(
            jdbc.queryForObject(
                "SELECT COALESCE(SUM(qty), 0) FROM stock_unit WHERE mfc_id = ? AND sku = ?"
                    + " AND location_code = 'DSP-A-01' AND work_state = 'PACKED'",
                Integer.class,
                mfc,
                sku))
        .isEqualTo(3);
    // LOT 번호 일괄 조회(0.30.0, ADR-0070) — 모르는 ID 는 빠진다, 다른 센터 운영자 403
    String op = TestJwt.operator("lotno-1", List.of("MFC_WORKER"), List.of(mfc));
    Res nums = get(op, "/mfcs/" + mfc + "/lot-numbers?lotIds=" + lot + "&lotIds=LOT-none");
    assertThat(nums.status()).as(nums.body().toString()).isEqualTo(200);
    assertThat(nums.body().path("items")).hasSize(1);
    assertThat(nums.body().path("items").path(0).path("lotNo").asString()).startsWith("L");
    assertThat(nums.body().path("items").path(0).path("sku").asString()).isEqualTo(sku);
    String outsider = TestJwt.operator("lotno-x", List.of("MFC_WORKER"), List.of("MFC-ELSE"));
    assertThat(get(outsider, "/mfcs/" + mfc + "/lot-numbers?lotIds=" + lot).status())
        .isEqualTo(403);
    JsonNode afterStage = availability(sku);
    assertThat(afterStage.path("onHand").asInt()).isEqualTo(10);
    assertThat(afterStage.path("reserved").asInt()).isEqualTo(4);
    assertThat(afterStage.path("available").asInt()).isEqualTo(6);

    // 포장 1(3개)을 랙에서 인계 → H7/E7/R1/A6
    Res first = handover("PKG-1", "HAU-1", 1, rid, three, "DSP-A-01");
    assertThat(first.status()).as(first.body().toString()).isEqualTo(201);
    String commitId = first.body().path("resultId").asString();
    // 품질 사고 고객 영향(0.31.0, R6): 이 LOT 을 집품·인계한 주문 줄 — 인계 3·집품 4, 다른 센터는 없음
    JsonNode lo =
        get(QUALITY, "/internal/lot-orders?mfcId=" + mfc + "&lotIds=" + lot + ",LOT-none").body();
    assertThat(lo.path("truncated").asBoolean()).isFalse();
    assertThat(lo.path("items")).hasSize(1);
    assertThat(lo.path("items").path(0).path("orderId").asString()).isEqualTo("ORD-HOV");
    assertThat(lo.path("items").path(0).path("orderLineId").asString()).isEqualTo("L1");
    assertThat(lo.path("items").path(0).path("handedQty").asInt()).isEqualTo(3);
    assertThat(lo.path("items").path(0).path("pickedQty").asInt()).isEqualTo(4);
    assertThat(
            get(QUALITY, "/internal/lot-orders?mfcId=MFC-ELSE&lotIds=" + lot).body().path("items"))
        .isEmpty();
    JsonNode av = availability(sku);
    assertThat(av.path("onHand").asInt()).isEqualTo(7);
    assertThat(av.path("sellable").asInt()).isEqualTo(7);
    assertThat(av.path("reserved").asInt()).isEqualTo(1);
    assertThat(av.path("available").asInt()).isEqualTo(6);
    // 같은 포장·같은 fence 는 다른 요청 ID 로도 한 번(처음 commitId), 다른 fence 는 409
    Res again = handover("PKG-1", "HAU-1", 1, rid, three, "DSP-A-01");
    assertThat(again.status()).isEqualTo(201);
    assertThat(again.body().path("resultId").asString()).isEqualTo(commitId);
    assertThat(availability(sku).path("onHand").asInt()).isEqualTo(7);
    Res otherFence = handover("PKG-1", "HAU-9", 2, rid, three, "DSP-A-01");
    assertThat(otherFence.status()).isEqualTo(409);
    assertThat(otherFence.body().path("code").asString()).isEqualTo("FENCE_VERSION_MISMATCH");
    // 아직 포장 안 한 양은 인계 못 한다
    Res notPacked = handover("PKG-2", "HAU-2", 1, rid, one);
    assertThat(notPacked.status()).isEqualTo(409);
    assertThat(notPacked.body().path("code").asString()).isEqualTo("HANDOVER_QTY_EXCEEDED");

    // 나머지 1 포장·인계 → H6/E6/R0/A6, 예약 소진
    assertThat(pickPack("PACK", rid, "PAK-A-01", null, List.of(one)).status()).isEqualTo(201);
    assertThat(handover("PKG-2", "HAU-2", 1, rid, one).status()).isEqualTo(201);
    JsonNode done = availability(sku);
    assertThat(done.path("onHand").asInt()).isEqualTo(6);
    assertThat(done.path("sellable").asInt()).isEqualTo(6);
    assertThat(done.path("reserved").asInt()).isZero();
    assertThat(done.path("available").asInt()).isEqualTo(6);
    assertThat(get(ORCH, "/internal/reservations/" + rid).body().path("state").asString())
        .isEqualTo("CONSUMED");
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM outbox_event WHERE type = 'PackageHandedOverPosted'"
                    + " AND aggregateid IN ('PKG-1', 'PKG-2')",
                Integer.class))
        .isEqualTo(2);
  }

  static final String QUALITY = TestJwt.service("mfc-quality-service");

  Res quality(String type, String approvalRef, String sku, String lot, int qty) {
    Map<String, Object> b = new LinkedHashMap<>();
    b.put("postingType", type);
    b.put("mfcId", mfc);
    b.put("qualityDecisionId", "QD-" + UUID.randomUUID());
    b.put("approvalRef", approvalRef);
    b.put(
        "lines", List.of(Map.of("sku", sku, "lotId", lot, "locationCode", "A-01-01", "qty", qty)));
    return post(
        QUALITY,
        "mfc-quality-service",
        "/internal/quality-postings",
        UUID.randomUUID().toString(),
        b);
  }

  /** 품질 격리 → 넘치는 예약만 나중 예약부터 보류(BLOCKED) → 해제(E+) → 폐기(H−, Q−). */
  @Test
  void qualityQuarantineBlocksNewestReservationsThenReleaseAndDispose() {
    String sku = newSku();
    handlingOn(sku);
    stocked(sku, 10);
    String older = confirmedReservation("ORD-Q1", sku, 3);
    String newer = confirmedReservation("ORD-Q2", sku, 4);
    String lot =
        get(ORCH, "/internal/reservations/" + older + "/pick-plan")
            .body()
            .path("parts")
            .path(0)
            .path("lotId")
            .asString();
    assertThat(availability(sku).path("available").asInt()).isEqualTo(3);

    // 근거 없으면 거절
    Res noRef = quality("QUARANTINE", " ", sku, lot, 1);
    assertThat(noRef.body().path("code").asString()).isEqualTo("APPROVAL_REQUIRED");

    // 격리 6 → E4, R7 이 넘치는 3 은 나중 예약(ORD-Q2)에서 보류 → H10 Q6 E4 R4 A0
    Res q = quality("QUARANTINE", "QD-1", sku, lot, 6);
    assertThat(q.status()).as(q.body().toString()).isEqualTo(201);
    JsonNode av = availability(sku);
    assertThat(av.path("onHand").asInt()).isEqualTo(10);
    assertThat(av.path("quarantined").asInt()).isEqualTo(6);
    assertThat(av.path("sellable").asInt()).isEqualTo(4);
    assertThat(av.path("reserved").asInt()).isEqualTo(4);
    assertThat(av.path("available").asInt()).isZero();
    assertThat(
            jdbc.queryForObject(
                "SELECT COALESCE(SUM(qty), 0) FROM reservation_part WHERE reservation_id = ?"
                    + " AND state = 'BLOCKED' AND blocked_reason = 'QUALITY_HOLD'",
                Integer.class,
                newer))
        .isEqualTo(3);
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM reservation_part WHERE reservation_id = ? AND state = 'BLOCKED'",
                Integer.class,
                older))
        .isZero();
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM outbox_event WHERE type = 'ReservationBlocked'"
                    + " AND aggregateid = ?",
                Integer.class,
                newer))
        .isEqualTo(1);

    // 해제 2 → Q4 E6 A2 (보류된 예약은 그대로 — 자동 재배분 없음)
    assertThat(quality("RELEASE", "QD-2", sku, lot, 2).status()).isEqualTo(201);
    av = availability(sku);
    assertThat(av.path("quarantined").asInt()).isEqualTo(4);
    assertThat(av.path("sellable").asInt()).isEqualTo(6);
    assertThat(av.path("available").asInt()).isEqualTo(2);

    // 스냅샷: 단위 행(정상 6·격리 4) 두 줄을 한 줄씩 페이지로
    JsonNode p1 = get(ORCH, "/internal/snapshots?mfcId=" + mfc + "&sku=" + sku + "&size=1").body();
    assertThat(p1.path("items").size()).isEqualTo(1);
    String cursor = p1.path("page").path("nextCursor").asString();
    assertThat(cursor).isNotBlank();
    JsonNode p2 =
        get(ORCH, "/internal/snapshots?mfcId=" + mfc + "&sku=" + sku + "&size=1&cursor=" + cursor)
            .body();
    assertThat(p2.path("items").size()).isEqualTo(1);
    assertThat(p2.path("page").path("nextCursor").asString("")).isEmpty();
    assertThat(
            get(ORCH, "/internal/snapshots?mfcId=" + mfc + "&locationCode=NOPE")
                .body()
                .path("items")
                .size())
        .isZero();
    assertThat(
            get(ORCH, "/internal/snapshots?mfcId=" + mfc + "&locationCode=A-01-01")
                .body()
                .path("items")
                .size())
        .isGreaterThan(0);
    assertThat(
            List.of(
                p1.path("items").path(0).path("qualityState").asString(),
                p2.path("items").path(0).path("qualityState").asString()))
        .containsExactlyInAnyOrder("NORMAL", "QUARANTINED");
    // 폐기 4 → H6 Q0, 격리보다 많이 폐기는 거절
    assertThat(quality("DISPOSE", "DSP-1", sku, lot, 5).status()).isEqualTo(422);
    assertThat(quality("DISPOSE", "DSP-1", sku, lot, 4).status()).isEqualTo(201);
    av = availability(sku);
    assertThat(av.path("onHand").asInt()).isEqualTo(6);
    assertThat(av.path("quarantined").asInt()).isZero();
    assertThat(av.path("sellable").asInt()).isEqualTo(6);
  }

  Res count(String token, String path, Object body) {
    return post(token, "mfc-pda", "/mfcs/" + mfc + path, UUID.randomUUID().toString(), body);
  }

  /**
   * 순환 실사(IV-11): 잠금 위치만, 장부 숨김 → 첫 계수 차이 → 다른 작업자 재계수 → 시작·계수자 아닌 센터 관리자 승인(근거) → 조정 + 조사 보류 해소.
   */
  @Test
  void cycleCountNeedsRecountByAnotherWorkerAndSupervisorApproval() {
    String w1 = TestJwt.operator("cw1", List.of("MFC_WORKER"), List.of(mfc));
    String w2 = TestJwt.operator("cw2", List.of("MFC_WORKER"), List.of(mfc));
    String s1 = TestJwt.operator("cs1", List.of("MFC_SUPERVISOR"), List.of(mfc));
    String sku = newSku();
    handlingOn(sku);
    stocked(sku, 10);
    String rid = confirmedReservation("ORD-CNT", sku, 4);
    String lot =
        get(ORCH, "/internal/reservations/" + rid + "/pick-plan")
            .body()
            .path("parts")
            .path(0)
            .path("lotId")
            .asString();
    // 결품 보고 2 → 조사 보류(E−2), 같은 LOT 에서 재확보
    assertThat(shortage("RPT-CNT", rid, sku, lot, 2, "SHORT").status()).isEqualTo(201);
    assertThat(availability(sku).path("sellable").asInt()).isEqualTo(8);

    // 잠기지 않은 위치는 실사 못 한다
    Res notLocked = count(w1, "/count-sessions", Map.of("locationCodes", List.of("A-01-01")));
    assertThat(notLocked.status()).isEqualTo(409);
    assertThat(notLocked.body().path("code").asString()).isEqualTo("LOCATION_NOT_LOCKED");
    location("A-01-01", "STORAGE", "AMBIENT", "COUNT_LOCKED", 2);
    awaitSql(
        "SELECT count(*) FROM location_projection WHERE mfc_id = '"
            + mfc
            + "' AND location_code = 'A-01-01' AND state = 'COUNT_LOCKED'",
        1);

    // (0.16.0, BR-52 R19-1) 계수표 상품명·바코드 — SKU 사본(상품 사건 대신 열을 직접 채움, 선행 0 보존)
    jdbc.update(
        "UPDATE sku_projection SET product_name = ?, barcodes = ? WHERE sku = ?",
        "실사 우유",
        String.join("\n", "08801115114154", "8801115114154"),
        sku);
    Res created = count(w1, "/count-sessions", Map.of("locationCodes", List.of("A-01-01")));
    assertThat(created.status()).as(created.body().toString()).isEqualTo(201);
    String sid = created.body().path("sessionId").asString();
    String base = "/count-sessions/" + sid;
    assertThat(created.body().path("state").asString()).isEqualTo("COUNTING");
    assertThat(created.body().path("sheet").path(0).path("lotId").asString()).isEqualTo(lot);
    assertThat(created.body().path("sheet").path(0).path("productName").asString())
        .isEqualTo("실사 우유");
    assertThat(created.body().path("sheet").path(0).path("barcodes").path(0).asString())
        .isEqualTo("08801115114154");
    assertThat(created.body().path("sheet").path(0).path("barcodes")).hasSize(2);
    assertThat(created.body().path("sheet").path(0).has("qty")).isFalse();
    assertThat(created.body().path("differences").isNull()).isTrue();
    // 같은 위치 두 번째 실사는 막는다
    assertThat(
            count(w2, "/count-sessions", Map.of("locationCodes", List.of("A-01-01")))
                .body()
                .path("code")
                .asString())
        .isEqualTo("COUNT_IN_PROGRESS");

    Map<String, Object> seven =
        Map.of(
            "lines",
            List.of(Map.of("locationCode", "A-01-01", "sku", sku, "lotId", lot, "countedQty", 7)));
    Res first = count(w1, base + "/counts", seven);
    assertThat(first.status()).as(first.body().toString()).isEqualTo(200);
    assertThat(first.body().path("state").asString()).isEqualTo("RECOUNT_REQUIRED");
    assertThat(first.body().path("differences").isNull()).isTrue();
    // 재계수는 다른 작업자
    assertThat(count(w1, base + "/counts", seven).body().path("code").asString())
        .isEqualTo("SAME_COUNTER");
    Res second = count(w2, base + "/counts", seven);
    assertThat(second.body().path("state").asString()).isEqualTo("PENDING_APPROVAL");
    // MB-1(0.26.0): 실사 목록 — 승인 대기는 기본 목록에, 끝난 것만 고르면 없다
    JsonNode open = get(w1, "/mfcs/" + mfc + "/count-sessions").body().path("items");
    assertThat(open.findValuesAsString("sessionId")).contains(sid);
    assertThat(
            get(w1, "/mfcs/" + mfc + "/count-sessions?state=ADJUSTED")
                .body()
                .path("items")
                .findValuesAsString("sessionId"))
        .doesNotContain(sid);
    JsonNode diff = second.body().path("differences").path(0);
    assertThat(diff.path("bookQty").asInt()).isEqualTo(10);
    assertThat(diff.path("heldQty").asInt()).isEqualTo(2);
    assertThat(diff.path("countedQty").asInt()).isEqualTo(7);
    assertThat(diff.path("deltaQty").asInt()).isEqualTo(-3);
    // F-7(0.23.0): 작업자 처리 내역 — 첫 계수 cw1·재계수 cw2(계수 시각 V22)
    java.time.Instant now = java.time.Instant.now();
    String window = "&from=" + now.minusSeconds(600) + "&to=" + now.plusSeconds(600);
    JsonNode a1 =
        get(INBOUND, "/internal/work-activities?mfcId=" + mfc + "&operatorId=cw1" + window)
            .body()
            .path("items");
    assertThat(a1).hasSize(1);
    assertThat(a1.path(0).path("activityType").asString()).isEqualTo("COUNT");
    assertThat(a1.path(0).path("qty").asInt()).isEqualTo(7);
    JsonNode a2 =
        get(INBOUND, "/internal/work-activities?mfcId=" + mfc + "&operatorId=cw2" + window)
            .body()
            .path("items");
    assertThat(a2.path(0).path("activityType").asString()).isEqualTo("RECOUNT");
    assertThat(
            get(
                    INBOUND,
                    "/internal/work-activities?mfcId="
                        + mfc
                        + "&operatorId=cw1&from="
                        + now
                        + "&to="
                        + now.plusSeconds(3 * 86400))
                .status())
        .as("48시간 넘으면 400")
        .isEqualTo(400);

    // 작업자·계수자는 승인 못 하고, 근거 없는 승인도 안 된다
    assertThat(count(w2, base + "/approvals", Map.of("action", "APPROVE")).status()).isEqualTo(403);
    String w1s = TestJwt.operator("cw1", List.of("MFC_SUPERVISOR"), List.of(mfc));
    assertThat(
            count(w1s, base + "/approvals", Map.of("action", "APPROVE", "approvalRef", "A-1"))
                .body()
                .path("code")
                .asString())
        .isEqualTo("SELF_APPROVAL");
    assertThat(
            count(s1, base + "/approvals", Map.of("action", "APPROVE"))
                .body()
                .path("code")
                .asString())
        .isEqualTo("APPROVAL_REQUIRED");
    Res ok = count(s1, base + "/approvals", Map.of("action", "APPROVE", "approvalRef", "ADJ-1"));
    assertThat(ok.status()).as(ok.body().toString()).isEqualTo(200);
    assertThat(ok.body().path("state").asString()).isEqualTo("ADJUSTED");
    // H10 → 7, 보류 해소(없는 2 + 찾지 못한 1 손실) → E7, R4 그대로
    JsonNode av = availability(sku);
    assertThat(av.path("onHand").asInt()).isEqualTo(7);
    assertThat(av.path("sellable").asInt()).isEqualTo(7);
    assertThat(av.path("reserved").asInt()).isEqualTo(4);
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM stock_hold WHERE source_ref = 'RPT-CNT' AND state = 'RESOLVED'"
                    + " AND resolved_ref = ?",
                Integer.class,
                sid))
        .isEqualTo(1);
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM outbox_event WHERE type = 'StockAdjusted' AND aggregateid = ?",
                Integer.class,
                sid))
        .isEqualTo(1);
    // 같은 승인 다시 → 한 번만
    assertThat(
            count(s1, base + "/approvals", Map.of("action", "APPROVE", "approvalRef", "ADJ-1"))
                .body()
                .path("state")
                .asString())
        .isEqualTo("ADJUSTED");
    assertThat(availability(sku).path("onHand").asInt()).isEqualTo(7);

    // 다음 실사가 장부와 같으면(보류 없음) 승인 없이 끝
    String sid2 =
        count(w1, "/count-sessions", Map.of("locationCodes", List.of("A-01-01")))
            .body()
            .path("sessionId")
            .asString();
    assertThat(
            count(w1, "/count-sessions/" + sid2 + "/counts", seven).body().path("state").asString())
        .isEqualTo("MATCHED");
  }

  /**
   * 실사 계획·서버 잠금(0.34.0, BR-52 R14 — 사용자 결정 2026-11-20 "관리자가 계획·서버 잠금"): 센터 관리자가 칸을 고르면 칸마다 실사 하나,
   * mfc-location 잠금 없이 이 서비스가 그 칸을 잠그고(이동 409 LOCATION_CLOSED), 끝나거나 취소되면 풀린다. 목록 밖 상품(R19-6)·예외
   * 보고(R19-7)·capacity 후보 조회.
   */
  @Test
  void rotationCountPlanPicksLeastRecentlyCountedShelvesFirst() {
    String s1 = TestJwt.operator("ps1", List.of("MFC_SUPERVISOR"), List.of(mfc));
    location("B-01-01", "STORAGE", "AMBIENT", "ACTIVE", 1);
    location("P-01-01", "PICKING", "AMBIENT", "ACTIVE", 1);
    location("D-01-01", "STORAGE", "AMBIENT", "RETIRED", 1);
    awaitLocations(6);
    // A-01-01 은 어제 실사를 끝냈다(MATCHED) — 한 번도 안 한 칸이 먼저
    jdbc.update(
        "INSERT INTO count_session (session_id, mfc_id, state, location_codes, created_by, book,"
            + " baseline_at, updated_at) VALUES (?, ?, 'MATCHED', '[\"A-01-01\"]'::jsonb, 'ps9',"
            + " '[]'::jsonb, now() - interval '1 day', now())",
        "CNT-IT-" + UUID.randomUUID(),
        mfc);

    Res both =
        count(s1, "/count-plans", Map.of("locationCodes", List.of("A-01-01"), "rotationSize", 2));
    assertThat(both.status()).isEqualTo(400);

    // 한 번도 안 한 칸(위치 코드 순) 2개 — 수령·폐지 칸은 안 고른다
    Res first = count(s1, "/count-plans", Map.of("rotationSize", 2));
    assertThat(first.status()).as(first.body().toString()).isEqualTo(201);
    assertThat(locationsOf(first.body())).containsExactlyInAnyOrder("B-01-01", "C-01-01");
    assertThat(first.body().path("reason").asString()).isEqualTo("순환 실사");

    // 기본 20칸 — 열린 실사 칸은 빼고 남은 것: 안 한 칸 → 오래전에 한 칸
    Res second = count(s1, "/count-plans", Map.of());
    assertThat(second.status()).as(second.body().toString()).isEqualTo(201);
    assertThat(locationsOf(second.body())).containsExactlyInAnyOrder("P-01-01", "A-01-01");

    Res none = count(s1, "/count-plans", Map.of("rotationSize", 5));
    assertThat(none.status()).isEqualTo(422);
    assertThat(none.body().path("code").asString()).isEqualTo("NO_COUNT_LOCATIONS");
  }

  private static List<String> locationsOf(JsonNode plan) {
    List<String> out = new java.util.ArrayList<>();
    plan.path("sessions").forEach(x -> out.add(x.path("locationCode").asString()));
    return out;
  }

  @Test
  void countPlanLocksLocationsUntilSessionsEndAndTakesUnexpectedLines() {
    String w1 = TestJwt.operator("pw1", List.of("MFC_WORKER"), List.of(mfc));
    String w2 = TestJwt.operator("pw2", List.of("MFC_WORKER"), List.of(mfc));
    String s1 = TestJwt.operator("ps1", List.of("MFC_SUPERVISOR"), List.of(mfc));
    String s2 = TestJwt.operator("ps2", List.of("MFC_SUPERVISOR"), List.of(mfc));
    shelf("B-01-01", "STORAGE", 1000, 600, 400, false);
    awaitLocations(4);
    String sku = newSku();
    handlingOn(sku);
    stocked(sku, 10); // A-01-01
    String lot =
        jdbc.queryForObject(
            "SELECT lot_id FROM stock_unit WHERE mfc_id = ? AND sku = ? LIMIT 1",
            String.class,
            mfc,
            sku);
    // 다른 상품 — 소비기한 있는 LOT, 바코드는 사본에 직접
    String other = newSku();
    handlingOn(other);
    stocked("RCV-" + UUID.randomUUID(), List.of(line(other, 3, 0, "MFG-P1", "2027-01-31")));
    String otherLot =
        jdbc.queryForObject(
            "SELECT lot_id FROM stock_unit WHERE mfc_id = ? AND sku = ? LIMIT 1",
            String.class,
            mfc,
            other);
    String barcode = "0880" + other.hashCode();
    jdbc.update("UPDATE sku_projection SET barcodes = ? WHERE sku = ?", barcode, other);

    // 작업자는 계획 못 함, 모르는 칸은 422(모두 또는 전무)
    assertThat(count(w1, "/count-plans", Map.of("locationCodes", List.of("A-01-01"))).status())
        .isEqualTo(403);
    Res unknown = count(s1, "/count-plans", Map.of("locationCodes", List.of("A-01-01", "Z-9")));
    assertThat(unknown.status()).isEqualTo(422);
    assertThat(unknown.body().path("code").asString()).isEqualTo("LOCATION_NOT_REGISTERED");

    // mfc-location COUNT_LOCKED 없이 계획 → 칸마다 실사
    Res planned =
        count(
            s1,
            "/count-plans",
            Map.of(
                "locationCodes",
                List.of("A-01-01", "B-01-01"),
                "reason",
                "순환 실사",
                "assigneeId",
                "pw1"));
    assertThat(planned.status()).as(planned.body().toString()).isEqualTo(201);
    String planId = planned.body().path("planId").asString();
    assertThat(planned.body().path("assigneeId").asString()).isEqualTo("pw1");
    assertThat(planned.body().path("state").asString()).isEqualTo("OPEN");
    assertThat(planned.body().path("sessions")).hasSize(2);
    assertThat(planned.body().path("lockedLocationCodes").toString())
        .contains("A-01-01", "B-01-01");
    String sa = null;
    String sb = null;
    for (JsonNode s : planned.body().path("sessions")) {
      if (s.path("locationCode").asString().equals("A-01-01")) {
        sa = s.path("sessionId").asString();
      } else {
        sb = s.path("sessionId").asString();
      }
    }
    assertThat(get(w1, "/mfcs/" + mfc + "/count-sessions/" + sa).body().path("planId").asString())
        .isEqualTo(planId);
    // 겹치는 계획은 막는다
    assertThat(
            count(s2, "/count-plans", Map.of("locationCodes", List.of("B-01-01")))
                .body()
                .path("code")
                .asString())
        .isEqualTo("COUNT_IN_PROGRESS");
    // 서버 잠금: 잠긴 칸을 출발로 하는 이동은 409
    Res locked =
        move("/internal/move-allocations", moveBody("MV-PL1", sku, lot, "A-01-01", "B-01-01", 1));
    assertThat(locked.status()).isEqualTo(409);
    assertThat(locked.body().path("code").asString()).isEqualTo("LOCATION_CLOSED");
    // capacity 후보: 두 실사 모두 계수 단계
    JsonNode work = get(INBOUND, "/internal/count-work?mfcId=" + mfc).body().path("items");
    assertThat(work.findValuesAsString("sessionId")).containsExactlyInAnyOrder(sa, sb);
    // (0.40.0) 계획 담당자 — capacity 가 그 사람에게 먼저
    assertThat(work.findValuesAsString("assigneeId")).containsOnly("pw1");

    // R19-7: A 칸 접근 불가 → 후보에서 빠짐(관리자에게)
    Res ex =
        count(
            w1,
            "/count-sessions/" + sa + "/exceptions",
            Map.of("reason", "LOCATION_INACCESSIBLE", "locationCode", "A-01-01", "note", "카트가 막음"));
    assertThat(ex.status()).as(ex.body().toString()).isEqualTo(200);
    assertThat(ex.body().path("exceptions").path(0).path("reason").asString())
        .isEqualTo("LOCATION_INACCESSIBLE");
    assertThat(ex.body().path("exceptions").path(0).path("reportedBy").asString()).isEqualTo("pw1");
    assertThat(
            get(INBOUND, "/internal/count-work?mfcId=" + mfc)
                .body()
                .path("items")
                .findValuesAsString("sessionId"))
        .containsExactly(sb);
    assertThat(
            count(
                    w1,
                    "/count-sessions/" + sa + "/exceptions",
                    Map.of("reason", "LOCATION_INACCESSIBLE", "locationCode", "B-01-01"))
                .status())
        .as("이 실사의 칸이 아니면 400")
        .isEqualTo(400);

    // 0.35.0 다시 시작(사용자 결정 2026-11-20 "꼭 해당 작업자에게 배정되지 않아도 돼"): 작업자는 못 함, 관리자가 예외 해결 → 다시 후보(누구든)
    assertThat(count(w1, "/count-sessions/" + sa + "/resumption", Map.of()).status())
        .isEqualTo(403);
    Res resumed = count(s2, "/count-sessions/" + sa + "/resumption", Map.of("note", "통로 정리함"));
    assertThat(resumed.status()).as(resumed.body().toString()).isEqualTo(200);
    assertThat(resumed.body().path("state").asString()).isEqualTo("COUNTING");
    JsonNode solved = resumed.body().path("exceptions").path(0);
    assertThat(solved.path("resolvedBy").asString()).isEqualTo("ps2");
    assertThat(solved.path("resolvedAt").isNull()).isFalse();
    assertThat(solved.path("resolutionNote").asString()).isEqualTo("통로 정리함");
    assertThat(solved.path("reportedBy").asString()).isEqualTo("pw1");
    JsonNode back = get(INBOUND, "/internal/count-work?mfcId=" + mfc).body().path("items");
    assertThat(back.findValuesAsString("sessionId")).containsExactlyInAnyOrder(sa, sb);
    for (JsonNode w : back) {
      if (w.path("sessionId").asString().equals(sa)) {
        assertThat(w.path("excludedOperatorIds")).as("보고자 우선·제외 없음").isEmpty();
      }
    }
    JsonNode planNow = get(s1, "/mfcs/" + mfc + "/count-plans/" + planId).body();
    for (JsonNode ps : planNow.path("sessions")) {
      if (ps.path("sessionId").asString().equals(sa)) {
        assertThat(ps.path("exceptionCount").asInt()).isEqualTo(1);
        assertThat(ps.path("openExceptionCount").asInt()).isZero();
      }
    }
    // 잠금은 그대로
    assertThat(
            move(
                    "/internal/move-allocations",
                    moveBody("MV-PL1R", sku, lot, "A-01-01", "B-01-01", 1))
                .body()
                .path("code")
                .asString())
        .isEqualTo("LOCATION_CLOSED");
    // 열린 예외가 없으면 그대로(재시도 안전)
    Res again = count(s1, "/count-sessions/" + sa + "/resumption", Map.of());
    assertThat(again.status()).isEqualTo(200);
    assertThat(again.body().path("exceptions").path(0).path("resolvedBy").asString())
        .isEqualTo("ps2");
    // 다시 막힘 → 새 예외만 열림, 다시 후보에서 빠짐
    assertThat(
            count(
                    w2,
                    "/count-sessions/" + sa + "/exceptions",
                    Map.of("reason", "LOCATION_INACCESSIBLE", "locationCode", "A-01-01"))
                .status())
        .isEqualTo(200);
    assertThat(
            get(INBOUND, "/internal/count-work?mfcId=" + mfc)
                .body()
                .path("items")
                .findValuesAsString("sessionId"))
        .containsExactly(sb);

    // R19-6: B 칸(장부 없음)에서 목록 밖 상품 — 바코드+소비기한으로 LOT 이 정해진 줄, 모르는 바코드 줄
    Map<String, Object> found =
        Map.of(
            "lines",
            List.of(),
            "unexpectedLines",
            List.of(
                Map.of(
                    "locationCode",
                    "B-01-01",
                    "barcode",
                    barcode,
                    "expiryDate",
                    "2027-01-31",
                    "qty",
                    2),
                Map.of("locationCode", "B-01-01", "barcode", "0000000000000", "qty", 1)));
    Res first = count(w1, "/count-sessions/" + sb + "/counts", found);
    assertThat(first.status()).as(first.body().toString()).isEqualTo(200);
    assertThat(first.body().path("state").asString()).isEqualTo("RECOUNT_REQUIRED");
    assertThat(first.body().path("unresolvedLines").isNull()).isTrue();
    JsonNode recountWork = get(INBOUND, "/internal/count-work?mfcId=" + mfc).body().path("items");
    assertThat(recountWork).hasSize(1);
    assertThat(recountWork.path(0).path("sessionId").asString()).isEqualTo(sb);
    assertThat(recountWork.path(0).path("state").asString()).isEqualTo("RECOUNT_REQUIRED");
    assertThat(recountWork.path(0).path("excludedOperatorIds").path(0).asString()).isEqualTo("pw1");
    Res second = count(w2, "/count-sessions/" + sb + "/counts", found);
    assertThat(second.body().path("state").asString()).isEqualTo("PENDING_APPROVAL");
    JsonNode d = second.body().path("differences").path(0);
    assertThat(d.path("sku").asString()).isEqualTo(other);
    assertThat(d.path("lotId").asString()).isEqualTo(otherLot);
    assertThat(d.path("deltaQty").asInt()).isEqualTo(2);
    JsonNode un = second.body().path("unresolvedLines");
    assertThat(un).hasSize(1);
    assertThat(un.path(0).path("cause").asString()).isEqualTo("SKU_UNKNOWN");
    assertThat(un.path(0).path("barcode").asString()).isEqualTo("0000000000000");
    // 계획한 사람은 승인 못 함(요청자·승인자 분리), 다른 관리자가 승인 → 찾은 2 반영, B 칸 잠금 풀림
    assertThat(
            count(
                    s1,
                    "/count-sessions/" + sb + "/approvals",
                    Map.of("action", "APPROVE", "approvalRef", "ADJ-P1"))
                .body()
                .path("code")
                .asString())
        .isEqualTo("SELF_APPROVAL");
    Res ok =
        count(
            s2,
            "/count-sessions/" + sb + "/approvals",
            Map.of("action", "APPROVE", "approvalRef", "ADJ-P1"));
    assertThat(ok.status()).as(ok.body().toString()).isEqualTo(200);
    assertThat(ok.body().path("state").asString()).isEqualTo("ADJUSTED");
    assertThat(unit(other, "B-01-01", "STORED")).isEqualTo(2);
    JsonNode afterB = get(s1, "/mfcs/" + mfc + "/count-plans/" + planId).body();
    assertThat(afterB.path("state").asString()).isEqualTo("OPEN");
    assertThat(afterB.path("lockedLocationCodes").toString())
        .contains("A-01-01")
        .doesNotContain("B-01-01");

    // (0.43.0) 정하지 못한 줄은 승인 때 발견품 조사로 — 장부는 그대로(B 칸은 정해진 2 만)
    JsonNode fi = get(w1, "/mfcs/" + mfc + "/count-found-items").body().path("items");
    assertThat(fi).as(fi.toString()).hasSize(1);
    JsonNode item = fi.path(0);
    String foundId = item.path("foundId").asString();
    assertThat(item.path("state").asString()).isEqualTo("OPEN");
    assertThat(item.path("cause").asString()).isEqualTo("SKU_UNKNOWN");
    assertThat(item.path("barcode").asString()).isEqualTo("0000000000000");
    assertThat(item.path("locationCode").asString()).isEqualTo("B-01-01");
    assertThat(item.path("sessionId").asString()).isEqualTo(sb);
    assertThat(item.path("qty").asInt()).isEqualTo(1);
    assertThat(item.path("seenCount").asInt()).isEqualTo(1);
    assertThat(unit(other, "B-01-01", "STORED")).isEqualTo(2);
    String resolution = "/count-found-items/" + foundId + "/resolutions";
    // 작업자는 못 끝냄, 참조 없는 EXISTING_LOT 400, 원인 불명 폐기 → RESOLVED, 다시는 409
    assertThat(count(w1, resolution, Map.of("outcome", "DISPOSED", "note", "x")).status())
        .isEqualTo(403);
    assertThat(count(s1, resolution, Map.of("outcome", "EXISTING_LOT", "note", "찾음")).status())
        .isEqualTo(400);
    Res done = count(s1, resolution, Map.of("outcome", "DISPOSED", "note", "표기 없음·원인 불명 — 폐기"));
    assertThat(done.status()).as(done.body().toString()).isEqualTo(200);
    assertThat(done.body().path("state").asString()).isEqualTo("RESOLVED");
    assertThat(done.body().path("outcome").asString()).isEqualTo("DISPOSED");
    assertThat(done.body().path("resolvedBy").asString()).isEqualTo("ps1");
    Res twice = count(s2, resolution, Map.of("outcome", "DISPOSED", "note", "또"));
    assertThat(twice.status()).isEqualTo(409);
    assertThat(twice.body().path("code").asString()).isEqualTo("FOUND_ITEM_ALREADY_RESOLVED");
    assertThat(get(w1, "/mfcs/" + mfc + "/count-found-items").body().path("items")).isEmpty();
    assertThat(
            get(w1, "/mfcs/" + mfc + "/count-found-items?state=RESOLVED")
                .body()
                .path("items")
                .findValuesAsString("foundId"))
        .containsExactly(foundId);
    assertThat(unit(other, "B-01-01", "STORED")).isEqualTo(2);

    // 계획 취소 → 남은 실사 CANCELLED, 잠금 풀림(이동이 잠금 때문에 막히지 않음)
    assertThat(count(w1, "/count-plans/" + planId + "/cancellation", Map.of()).status())
        .isEqualTo(403);
    Res cancelled = count(s1, "/count-plans/" + planId + "/cancellation", Map.of("reason", "칸 막힘"));
    assertThat(cancelled.status()).as(cancelled.body().toString()).isEqualTo(200);
    assertThat(cancelled.body().path("state").asString()).isEqualTo("CANCELLED");
    assertThat(cancelled.body().path("lockedLocationCodes")).isEmpty();
    JsonNode sessA = get(w1, "/mfcs/" + mfc + "/count-sessions/" + sa).body();
    assertThat(sessA.path("state").asString()).isEqualTo("CANCELLED");
    assertThat(sessA.path("cancelReason").asString()).isEqualTo("칸 막힘");
    assertThat(get(s1, "/mfcs/" + mfc + "/count-sessions/" + sb).body().path("state").asString())
        .isEqualTo("ADJUSTED");
    Res free =
        move("/internal/move-allocations", moveBody("MV-PL2", sku, lot, "A-01-01", "B-01-01", 1));
    assertThat(free.body().path("code").asString()).isNotEqualTo("LOCATION_CLOSED");
    assertThat(get(INBOUND, "/internal/count-work?mfcId=" + mfc).body().path("items")).isEmpty();
    // 취소된 실사는 다시 시작 못 함(409)
    assertThat(count(s2, "/count-sessions/" + sa + "/resumption", Map.of()).status())
        .isEqualTo(409);
    // 끝난 실사 취소는 409, 취소된 것은 그대로
    assertThat(count(s1, "/count-sessions/" + sb + "/cancellation", Map.of()).status())
        .isEqualTo(409);
    assertThat(
            count(s1, "/count-sessions/" + sa + "/cancellation", Map.of())
                .body()
                .path("state")
                .asString())
        .isEqualTo("CANCELLED");
  }

  /**
   * 실사 승인 보류 비교(2026-11-08 검토 #12): 실사 시작 뒤 생긴 결품 조사 보류는 이 실사가 본 적이 없다 — 승인이 그 보류를 같이 풀면 안 되므로 단위
   * 수량이 같아도 보류가 바뀌었으면 BOOK_CHANGED, 보류는 열린 채로 남는다.
   */
  @Test
  void countApprovalRejectsHoldCreatedAfterCountStarted() {
    String w1 = TestJwt.operator("hw1", List.of("MFC_WORKER"), List.of(mfc));
    String w2 = TestJwt.operator("hw2", List.of("MFC_WORKER"), List.of(mfc));
    String s1 = TestJwt.operator("hs1", List.of("MFC_SUPERVISOR"), List.of(mfc));
    String sku = newSku();
    handlingOn(sku);
    stocked(sku, 10);
    String rid = confirmedReservation("ORD-CNTH", sku, 4);
    // 작업 실행(적치) 반영은 InventoryExecutionApplied 로 알린다(mfc-inbound 보충 즉시 점검, 남은 일 15)
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM outbox_event WHERE type = 'InventoryExecutionApplied'"
                    + " AND topic = 'mfc.inventory.v1' AND payload #>> '{payload,mfcId}' = ?"
                    + " AND payload #>> '{payload,executionType}' = 'PUTAWAY'"
                    + " AND payload #>> '{payload,result}' = 'SUCCESS'",
                Integer.class,
                mfc))
        .isEqualTo(1);
    String lot =
        get(ORCH, "/internal/reservations/" + rid + "/pick-plan")
            .body()
            .path("parts")
            .path(0)
            .path("lotId")
            .asString();
    location("A-01-01", "STORAGE", "AMBIENT", "COUNT_LOCKED", 2);
    awaitSql(
        "SELECT count(*) FROM location_projection WHERE mfc_id = '"
            + mfc
            + "' AND location_code = 'A-01-01' AND state = 'COUNT_LOCKED'",
        1);
    Res created = count(w1, "/count-sessions", Map.of("locationCodes", List.of("A-01-01")));
    assertThat(created.status()).as(created.body().toString()).isEqualTo(201);
    String base = "/count-sessions/" + created.body().path("sessionId").asString();
    Map<String, Object> nine =
        Map.of(
            "lines",
            List.of(Map.of("locationCode", "A-01-01", "sku", sku, "lotId", lot, "countedQty", 9)));
    assertThat(count(w1, base + "/counts", nine).body().path("state").asString())
        .isEqualTo("RECOUNT_REQUIRED");
    Res second = count(w2, base + "/counts", nine);
    assertThat(second.body().path("state").asString()).isEqualTo("PENDING_APPROVAL");
    assertThat(second.body().path("differences").path(0).path("heldQty").asInt()).isZero();

    // 승인 전에 결품 보고 → 조사 보류 1 (단위 수량 H 는 그대로 10)
    Res report = shortage("RPT-CNTH", rid, sku, lot, 1, "SHORT");
    assertThat(report.status()).as(report.body().toString()).isEqualTo(201);
    assertThat(availability(sku).path("onHand").asInt()).isEqualTo(10);

    Res approve =
        count(s1, base + "/approvals", Map.of("action", "APPROVE", "approvalRef", "ADJ-H1"));
    assertThat(approve.status()).as(approve.body().toString()).isEqualTo(409);
    assertThat(approve.body().path("code").asString()).isEqualTo("BOOK_CHANGED");
    // 아무것도 바뀌지 않음: 보류는 열린 채, 재고 그대로, 조정 사건 없음
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM stock_hold WHERE source_ref = 'RPT-CNTH' AND state = 'OPEN'",
                Integer.class))
        .isEqualTo(1);
    JsonNode av = availability(sku);
    assertThat(av.path("onHand").asInt()).isEqualTo(10);
    assertThat(av.path("sellable").asInt()).isEqualTo(9);
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM outbox_event WHERE type = 'StockAdjusted' AND aggregateid = ?",
                Integer.class,
                created.body().path("sessionId").asString()))
        .isZero();
  }

  /**
   * IV-11(2026-11-30): 판매 가능 발행 — /internal/availability 와 같은 값, 바뀐 SKU 만 버전
   * +1·SkuAvailabilityChanged, 값이 그대로면 사건 없음, 내보내기는 마지막으로 낸 값.
   */
  @Test
  void availabilityPublisherEmitsOnlyChangedSkusWithTheSameValueAsTheQuery() {
    String sku = newSku();
    projection(sku, "AMBIENT");
    handlingOn(sku);
    stocked(sku, 10);
    availabilityPublisher.publish(mfc);
    java.util.function.Function<String, Integer> events =
        k ->
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM outbox_event WHERE type = 'SkuAvailabilityChanged' AND"
                    + " aggregateid = ?",
                Integer.class,
                k);
    String key = mfc + ":" + sku;
    assertThat(events.apply(key)).isEqualTo(1);
    JsonNode p =
        mapper
            .readTree(
                jdbc.queryForObject(
                    "SELECT payload::text FROM outbox_event WHERE type = 'SkuAvailabilityChanged'"
                        + " AND aggregateid = ? AND topic = 'mfc.inventory.v1'",
                    String.class,
                    key))
            .path("payload");
    JsonNode q = availability(sku);
    assertThat(p.path("availableQty").asInt()).isEqualTo(10).isEqualTo(q.path("available").asInt());
    assertThat(p.path("shippableAvailableQty").isNull())
        .isEqualTo(q.path("shippableAvailable").isNull());
    if (!q.path("shippableAvailable").isNull()) {
      assertThat(p.path("shippableAvailableQty").asInt())
          .isEqualTo(q.path("shippableAvailable").asInt());
    }
    assertThat(p.path("handlingEnabled").asBoolean()).isTrue();
    assertThat(p.path("version").asInt()).isEqualTo(1);
    // 그대로면 사건 없음 — 확인 신호(SkuAvailabilityCheckpoint)는 주기마다 하나씩(최신성 — 조용함과 멈춤 구분)
    java.util.function.Supplier<Integer> checkpoints =
        () ->
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM outbox_event WHERE type = 'SkuAvailabilityCheckpoint' AND"
                    + " aggregateid = ?",
                Integer.class,
                mfc);
    int cp = checkpoints.get();
    availabilityPublisher.publish(mfc);
    assertThat(events.apply(key)).isEqualTo(1);
    assertThat(checkpoints.get()).isEqualTo(cp + 1);
    // 예약 4 → A 6, 버전 2
    confirmedReservation("ORD-AVP", sku, 4);
    availabilityPublisher.publish(mfc);
    assertThat(events.apply(key)).isEqualTo(2);
    Res ex =
        get(
            ORCH,
            "/internal/availability-exports?mfcId="
                + mfc
                + "&after="
                + sku.substring(0, sku.length() - 1)
                + "&size=500");
    assertThat(ex.status()).isEqualTo(200);
    JsonNode row = null;
    for (JsonNode it : ex.body().path("items")) {
      if (sku.equals(it.path("sku").asString())) {
        row = it;
      }
    }
    assertThat(row).as(ex.body().toString()).isNotNull();
    assertThat(row.path("availableQty").asInt()).isEqualTo(6);
    assertThat(row.path("version").asInt()).isEqualTo(2);
  }

  /**
   * 출하 가능 null 읽기(2026-12-01 지시서 v2 §2.2): 마지막으로 낸 값이 null(판정 불가)이고 지금 계산이 0 이면 바뀐 것 — 새 버전. 전에는
   * null 여부를 다른 칸을 읽은 뒤 봐서 null 이 0 으로 읽혀 발행하지 않았다(이 시험은 옛 코드면 실패).
   */
  @Test
  void availabilityPublisherTreatsStoredNullAsDifferentFromZero() {
    String sku = newSku();
    projection(sku, "AMBIENT");
    handlingOn(sku); // 재고 없음 → A 0
    availabilityPublisher.publish(mfc);
    String key = mfc + ":" + sku;
    Integer shippable =
        jdbc.queryForObject(
            "SELECT shippable_available_qty FROM sku_availability_publication WHERE mfc_id = ? AND"
                + " sku = ?",
            Integer.class,
            mfc,
            sku);
    org.junit.jupiter.api.Assumptions.assumeTrue(
        shippable != null && shippable == 0, "재고 없는 SKU 의 출하 가능이 0 이어야 이 경우를 만든다");
    jdbc.update(
        "UPDATE sku_availability_publication SET shippable_available_qty = NULL WHERE mfc_id = ? AND"
            + " sku = ?",
        mfc,
        sku);
    availabilityPublisher.publish(mfc);
    assertThat(
            jdbc.queryForObject(
                "SELECT version FROM sku_availability_publication WHERE mfc_id = ? AND sku = ?",
                Long.class,
                mfc,
                sku))
        .as("null → 0 은 새 버전")
        .isEqualTo(2L);
    // 다시 돌리면(0 그대로) 사건 없음
    availabilityPublisher.publish(mfc);
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM outbox_event WHERE type = 'SkuAvailabilityChanged' AND"
                    + " aggregateid = ?",
                Integer.class,
                key))
        .isEqualTo(2);
  }

  /** InventorySnapshotPublished(남은 일 17): 센터 × SKU H·Q·E·R·A, 센터마다 버전 +1, 같은 트랜잭션 outbox. */
  @Test
  void snapshotPublishesCenterSkuBalancesWithIncreasingVersion() {
    String sku = newSku();
    handlingOn(sku);
    stocked(sku, 10);
    confirmedReservation("ORD-SNP", sku, 4);
    var first = snapshots.publish(mfc, "EVENT");
    assertThat(first.version()).isEqualTo(1);
    assertThat(first.parts()).isEqualTo(1);
    String payload =
        jdbc.queryForObject(
            "SELECT payload::text FROM outbox_event WHERE type = 'InventorySnapshotPublished'"
                + " AND topic = 'mfc.inventory.v1' AND payload #>> '{payload,snapshotId}' = ?",
            String.class,
            first.snapshotId());
    JsonNode p = mapper.readTree(payload).path("payload");
    assertThat(p.path("centerType").asString()).isEqualTo("MFC");
    assertThat(p.path("centerId").asString()).isEqualTo(mfc);
    assertThat(p.path("trigger").asString()).isEqualTo("EVENT");
    JsonNode line = null;
    for (JsonNode l : p.path("lines")) {
      if (sku.equals(l.path("sku").asString())) {
        line = l;
      }
    }
    assertThat(line).as(p.toString()).isNotNull();
    assertThat(line.path("onHandQty").asInt()).isEqualTo(10);
    assertThat(line.path("saleableQty").asInt()).isEqualTo(10);
    assertThat(line.path("reservedQty").asInt()).isEqualTo(4);
    assertThat(line.path("heldQty").asInt()).isZero();
    assertThat(line.path("availableQty").asInt()).isEqualTo(6);
    assertThat(line.has("safetyQty")).isFalse(); // 안전량 정책 미결 — 0 으로 채우지 않음
    assertThat(snapshots.publish(mfc, "PERIODIC").version()).isEqualTo(2);
  }

  /**
   * 보류분 자동 재확보(#5 안 C): 결품 보고로 BLOCKED 가 남은 확정 예약 → 재고가 들어오면(입고 적치) 주기 작업이 같은 SKU 적격 LOT 으로 다시 잡고
   * ReservationBlockCleared(남은 보류 0). 피킹이 시작된(위치 배정이 불린) 예약은 건드리지 않는다.
   */
  @Test
  void blockedPartIsResecuredWhenStockReturnsBeforePicking() {
    String sku = newSku();
    handlingOn(sku);
    stocked(sku, 3);
    String rid = confirmedReservation("ORD-BRS", sku, 3);
    String lot =
        get(ORCH, "/internal/reservations/" + rid + "/pick-plan")
            .body()
            .path("parts")
            .path(0)
            .path("lotId")
            .asString();
    // 파손 1 → 격리, 다른 LOT 없음 → BLOCKED 1
    assertThat(shortage("RPT-BRS", rid, sku, lot, 1, "DAMAGED").status()).isEqualTo(201);
    assertThat(blockedQty(rid)).isEqualTo(1);
    blockedResecurer.run(); // 아직 재고 없음 — 그대로(run 은 모든 센터를 본다)
    assertThat(blockedQty(rid)).isEqualTo(1);

    stocked(sku, 2); // 재고가 돌아옴
    blockedResecurer.run();
    assertThat(blockedQty(rid)).isZero();
    String cleared =
        jdbc.queryForObject(
            "SELECT payload #>> '{payload,remainingBlockedQty}' FROM outbox_event"
                + " WHERE type = 'ReservationBlockCleared' AND aggregateid = ?",
            String.class,
            rid);
    assertThat(cleared).isEqualTo("0");

    // 피킹 시작 뒤에는 자동 재확보 안 함
    String rid2 = confirmedReservation("ORD-BRS2", sku, 1);
    String lot2 =
        get(ORCH, "/internal/reservations/" + rid2 + "/pick-plan")
            .body()
            .path("parts")
            .path(0)
            .path("lotId")
            .asString();
    assertThat(
            post(
                    ORCH,
                    "mfc-fulfillment-service",
                    "/internal/reservations/" + rid2 + "/location-allocations",
                    UUID.randomUUID().toString(),
                    Map.of())
                .status())
        .isLessThan(300);
    assertThat(shortage("RPT-BRS2", rid2, sku, lot2, 1, "DAMAGED").status()).isEqualTo(201);
    int before = blockedQty(rid2);
    stocked(sku, 2);
    blockedResecurer.run();
    assertThat(blockedQty(rid2)).isEqualTo(before);
  }

  int blockedQty(String rid) {
    Integer n =
        jdbc.queryForObject(
            "SELECT COALESCE(SUM(qty), 0) FROM reservation_part WHERE reservation_id = ?"
                + " AND state = 'BLOCKED'",
            Integer.class,
            rid);
    return n == null ? 0 : n;
  }

  Res shortage(
      String reportId, String reservationId, String sku, String lot, int qty, String reason) {
    Map<String, Object> b = new LinkedHashMap<>();
    b.put("reportId", reportId);
    b.put("mfcId", mfc);
    b.put("reservationId", reservationId);
    b.put("orderLineId", "L1");
    b.put("sku", sku);
    b.put("lotId", lot);
    b.put("locationCode", "A-01-01");
    b.put("qty", qty);
    b.put("reason", reason);
    return post(
        INBOUND,
        "mfc-fulfillment-service",
        "/internal/shortage-reports",
        UUID.randomUUID().toString(),
        b);
  }

  String confirmedReservation(String orderId, String sku, int qty) {
    Res held =
        reserve(
            UUID.randomUUID().toString(),
            Map.of(
                "orderId",
                orderId,
                "mfcId",
                mfc,
                "lines",
                List.of(Map.of("orderLineId", "L1", "sku", sku, "qty", qty))));
    assertThat(held.status()).as(held.body().toString()).isEqualTo(201);
    String id = held.body().path("resultId").asString();
    assertThat(
            post(
                    ORCH,
                    "order-orchestration-service",
                    "/internal/reservations/" + id + "/confirmations",
                    UUID.randomUUID().toString(),
                    Map.of("orderId", orderId, "paymentAttemptId", "PAY-" + orderId))
                .status())
        .isEqualTo(200);
    return id;
  }

  @Test
  void shortageHoldsMissingUnitsAndResecuresSameSkuEligibleLot() {
    java.time.LocalDate today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Seoul"));
    String sku = newSku();
    handlingOn(sku);
    stocked(
        "RCV-" + UUID.randomUUID(),
        List.of(
            line(sku, 3, 0, "LOT-X", today.plusDays(60).toString()),
            line(sku, 5, 0, "LOT-Y", today.plusDays(90).toString())));
    String rid = confirmedReservation("ORD-SH1", sku, 2);
    JsonNode part =
        get(ORCH, "/internal/reservations/" + rid + "/pick-plan").body().path("parts").path(0);
    String lotX = part.path("lotId").asString();

    // 남은 예약보다 많이 보고 → 422
    assertThat(shortage("SR-0", rid, sku, lotX, 3, "SHORT").status()).isEqualTo(422);

    // 1개 못 찾음(SHORT) → 분실 조사 보류(H 그대로, E−1), 같은 SKU 적격 LOT 에서 1개 재확보 → 이행부족 0
    Res r = shortage("SR-1", rid, sku, lotX, 1, "SHORT");
    assertThat(r.status()).as(r.body().toString()).isEqualTo(201);
    assertThat(r.body().path("heldQty").asInt()).isEqualTo(1);
    assertThat(r.body().path("resecuredQty").asInt()).isEqualTo(1);
    assertThat(r.body().path("blockedQty").asInt()).isZero();
    JsonNode av = availability(sku);
    assertThat(av.path("onHand").asInt()).isEqualTo(8);
    assertThat(av.path("quarantined").asInt()).isZero();
    assertThat(av.path("sellable").asInt()).isEqualTo(7);
    assertThat(av.path("reserved").asInt()).isEqualTo(2);
    // 보류분은 피킹 지시 위치 잔량에서 빠진다
    JsonNode plan = get(ORCH, "/internal/reservations/" + rid + "/pick-plan").body();
    int lotXAtShelf = 0;
    int confirmed = 0;
    for (JsonNode p : plan.path("parts")) {
      if ("CONFIRMED".equals(p.path("state").asString())) {
        confirmed += p.path("qty").asInt();
      }
      if (lotX.equals(p.path("lotId").asString()) && p.path("locations").size() > 0) {
        lotXAtShelf = p.path("locations").path(0).path("qty").asInt();
      }
    }
    assertThat(confirmed).isEqualTo(2);
    assertThat(lotXAtShelf).isEqualTo(2);
    // 같은 보고 다시 → 같은 결과, 다른 내용 → 409
    assertThat(shortage("SR-1", rid, sku, lotX, 1, "SHORT").body().path("commitId").asString())
        .isEqualTo(r.body().path("commitId").asString());
    assertThat(shortage("SR-1", rid, sku, lotX, 1, "DAMAGED").status()).isEqualTo(409);
  }

  /** 변질(0.32.0 SPOILED): 파손처럼 실물이 있는 이상품 — 격리, 보류(분실 조사)가 아님. */
  @Test
  void spoiledIsQuarantinedLikeDamaged() {
    java.time.LocalDate today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Seoul"));
    String sku = newSku();
    handlingOn(sku);
    stocked(
        "RCV-" + UUID.randomUUID(),
        List.of(line(sku, 2, 0, "LOT-SP", today.plusDays(60).toString())));
    String rid = confirmedReservation("ORD-SP1", sku, 2);
    String lot =
        get(ORCH, "/internal/reservations/" + rid + "/pick-plan")
            .body()
            .path("parts")
            .path(0)
            .path("lotId")
            .asString();
    Res r = shortage("SR-SP", rid, sku, lot, 1, "SPOILED");
    assertThat(r.status()).as(r.body().toString()).isEqualTo(201);
    assertThat(r.body().path("quarantinedQty").asInt()).isEqualTo(1);
    assertThat(r.body().path("heldQty").asInt()).isZero();
    JsonNode av = availability(sku);
    assertThat(av.path("onHand").asInt()).isEqualTo(2);
    assertThat(av.path("quarantined").asInt()).isEqualTo(1);
    assertThat(shortage("SR-BAD", rid, sku, lot, 1, "ROTTEN").status()).isEqualTo(400);
  }

  @Test
  void damagedWithNothingToResecureBecomesBlockedShortfall() {
    java.time.LocalDate today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Seoul"));
    String sku = newSku();
    handlingOn(sku);
    stocked(
        "RCV-" + UUID.randomUUID(),
        List.of(line(sku, 2, 0, "LOT-D", today.plusDays(60).toString())));
    String rid = confirmedReservation("ORD-SH2", sku, 2);
    String lot =
        get(ORCH, "/internal/reservations/" + rid + "/pick-plan")
            .body()
            .path("parts")
            .path(0)
            .path("lotId")
            .asString();
    Res r = shortage("SR-2", rid, sku, lot, 2, "DAMAGED");
    assertThat(r.status()).as(r.body().toString()).isEqualTo(201);
    assertThat(r.body().path("quarantinedQty").asInt()).isEqualTo(2);
    assertThat(r.body().path("resecuredQty").asInt()).isZero();
    assertThat(r.body().path("blockedQty").asInt()).isEqualTo(2);
    // 파손은 실제 있는 이상품 — 격리(Q), E·R 에서 빠짐, H 그대로
    JsonNode av = availability(sku);
    assertThat(av.path("onHand").asInt()).isEqualTo(2);
    assertThat(av.path("quarantined").asInt()).isEqualTo(2);
    assertThat(av.path("sellable").asInt()).isZero();
    assertThat(av.path("reserved").asInt()).isZero();
    JsonNode parts = get(ORCH, "/internal/reservations/" + rid).body().path("parts");
    assertThat(parts.toString()).contains("\"BLOCKED\"");
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM outbox_event WHERE type = 'ReservationBlocked' AND aggregateid = ?",
                Integer.class,
                rid))
        .isEqualTo(1);

    // 주문에서 결품 수량을 취소하면 이행부족 해제(ADR-0045) — 현물·R 변화 없음, 더 많이는 409
    String path = "/internal/reservations/" + rid + "/shortfall-releases";
    Map<String, Object> rel =
        Map.of("orderLineId", "L1", "qty", 2, "reason", "OUT_OF_STOCK_CANCELLED");
    String key = UUID.randomUUID().toString();
    Res released = post(ORCH, "order-orchestration-service", path, key, rel);
    assertThat(released.status()).as(released.body().toString()).isEqualTo(200);
    assertThat(post(ORCH, "order-orchestration-service", path, key, rel).status()).isEqualTo(200);
    assertThat(get(ORCH, "/internal/reservations/" + rid).body().path("parts").toString())
        .doesNotContain("\"BLOCKED\"");
    assertThat(availability(sku).path("quarantined").asInt()).isEqualTo(2);
    assertThat(
            post(
                    ORCH,
                    "order-orchestration-service",
                    path,
                    UUID.randomUUID().toString(),
                    Map.of("orderLineId", "L1", "qty", 1, "reason", "OUT_OF_STOCK_CANCELLED"))
                .status())
        .isEqualTo(409);
  }

  /**
   * 관리자 부분 종료(0.41.0, R-29 ADR-0079): 결품 사가가 사유 PARTIAL_CLOSE_CANCELLED 로 부르면 아직 집지 않은 확정 예약을 해제 —
   * R−q, 판매 가능 +q, 현물 그대로(IV-08 피킹 전 취소).
   */
  @Test
  void partialCloseReleasesUnpickedConfirmedReservation() {
    java.time.LocalDate today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Seoul"));
    String sku = newSku();
    handlingOn(sku);
    stocked(
        "RCV-" + UUID.randomUUID(),
        List.of(line(sku, 5, 0, "LOT-PC", today.plusDays(60).toString())));
    String rid = confirmedReservation("ORD-PC1", sku, 3);
    assertThat(availability(sku).path("reserved").asInt()).isEqualTo(3);
    String path = "/internal/reservations/" + rid + "/shortfall-releases";
    Map<String, Object> rel =
        Map.of("orderLineId", "L1", "qty", 2, "reason", "PARTIAL_CLOSE_CANCELLED");
    String key = UUID.randomUUID().toString();
    Res released = post(ORCH, "order-orchestration-service", path, key, rel);
    assertThat(released.status()).as(released.body().toString()).isEqualTo(200);
    assertThat(released.body().path("appliedQty").asInt()).isEqualTo(2);
    // 같은 키 다시 → 재생(두 번 빼지 않음)
    assertThat(post(ORCH, "order-orchestration-service", path, key, rel).status()).isEqualTo(200);
    JsonNode av = availability(sku);
    assertThat(av.path("onHand").asInt()).isEqualTo(5);
    assertThat(av.path("reserved").asInt()).isEqualTo(1);
    assertThat(av.path("sellable").asInt()).isEqualTo(5);
    // 남은 집지 않은 예약(1)보다 많이 → 409, 같은 사유가 아닌 결품 해제(BLOCKED 없음)도 409
    assertThat(
            post(
                    ORCH,
                    "order-orchestration-service",
                    path,
                    UUID.randomUUID().toString(),
                    Map.of("orderLineId", "L1", "qty", 2, "reason", "PARTIAL_CLOSE_CANCELLED"))
                .status())
        .isEqualTo(409);
    assertThat(
            post(
                    ORCH,
                    "order-orchestration-service",
                    path,
                    UUID.randomUUID().toString(),
                    Map.of("orderLineId", "L1", "qty", 1, "reason", "OUT_OF_STOCK_CANCELLED"))
                .status())
        .isEqualTo(409);
    assertThat(
            post(
                    ORCH,
                    "order-orchestration-service",
                    path,
                    UUID.randomUUID().toString(),
                    Map.of("orderLineId", "L1", "qty", 1, "reason", "PARTIAL_CLOSE_CANCELLED"))
                .status())
        .isEqualTo(200);
    assertThat(availability(sku).path("reserved").asInt()).isZero();
  }

  @Test
  void inspectionSplitsTheReceivedLotByManufacturerLotAndExpiry() {
    // 수령은 상품·수량만(LOT 미확정) → 품질검사에서 제조 LOT·소비기한별로 나누고 격리분을 가른다
    String sku = newSku();
    projection(sku, "AMBIENT");
    String receiptId = "RCV-" + UUID.randomUUID();
    assertThat(postReceipt(UUID.randomUUID().toString(), receipt(receiptId, sku, 6, 0)).status())
        .isEqualTo(201);
    String pending =
        get(INBOUND, "/internal/receipts/" + receiptId)
            .body()
            .path("lines")
            .path(0)
            .path("lotId")
            .asString();
    java.time.LocalDate today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Seoul"));
    Map<String, Object> a = new LinkedHashMap<>();
    a.put("sku", sku);
    a.put("lotId", pending);
    a.put("qty", 3);
    a.put("resultQuality", "NORMAL");
    a.put("sourceLotRef", "MFG-A");
    a.put("expiryDate", today.plusDays(60).toString());
    Map<String, Object> b = new LinkedHashMap<>(a);
    b.put("qty", 2);
    b.put("sourceLotRef", "MFG-B");
    b.put("expiryDate", today.plusDays(90).toString());
    Map<String, Object> c = new LinkedHashMap<>();
    c.put("sku", sku);
    c.put("lotId", pending);
    c.put("qty", 1);
    c.put("resultQuality", "QUARANTINED");
    Res inspected = execute("INSPECT", "RCV-DOCK", null, List.of(a, b, c));
    assertThat(inspected.status()).isEqualTo(201);
    JsonNode entries =
        get(INBOUND, "/internal/commits/" + inspected.body().path("resultId").asString())
            .body()
            .path("entries");
    java.util.Set<String> normalLots = new java.util.TreeSet<>();
    for (JsonNode e : entries) {
      if ("H".equals(e.path("symbol").asString())
          && e.path("delta").asInt() > 0
          && "NORMAL".equals(e.path("qualityState").asString())) {
        normalLots.add(e.path("lotId").asString());
      }
    }
    assertThat(normalLots).hasSize(2).doesNotContain(pending);
    JsonNode av = availability(sku);
    assertThat(av.path("onHand").asInt()).isEqualTo(6);
    assertThat(av.path("quarantined").asInt()).isEqualTo(1);
    assertThat(av.path("sellable").asInt()).isZero();
    // 같은 제조 LOT·기한은 다음 수령에서도 같은 LOT
    String receipt2 = "RCV-" + UUID.randomUUID();
    postReceipt(UUID.randomUUID().toString(), receipt(receipt2, sku, 1, 0));
    String pending2 =
        get(INBOUND, "/internal/receipts/" + receipt2)
            .body()
            .path("lines")
            .path(0)
            .path("lotId")
            .asString();
    Map<String, Object> again = new LinkedHashMap<>(a);
    again.put("lotId", pending2);
    again.put("qty", 1);
    Res second = execute("INSPECT", "RCV-DOCK", null, List.of(again));
    JsonNode e2 =
        get(INBOUND, "/internal/commits/" + second.body().path("resultId").asString())
            .body()
            .path("entries");
    String reused = null;
    for (JsonNode e : e2) {
      if (e.path("delta").asInt() > 0) {
        reused = e.path("lotId").asString();
      }
    }
    assertThat(normalLots).contains(reused);
  }

  @Test
  void correctionMovesLotAndLocationWithoutChangingTotalsButNotReservedQuantity() {
    // 이관처럼 추적 미확인 LOT 5개(선반) + 예약 2 → 3개만 정정 가능(R ≤ E)
    String sku = newSku();
    handlingOn(sku);
    stocked(sku, 5);
    assertThat(
            reserve(UUID.randomUUID().toString(), reserveBody("ORD-COR", Map.of(sku, 2))).status())
        .isEqualTo(201);
    String op = TestJwt.operator("op", List.of("MFC_SUPERVISOR"), List.of(mfc));
    // MB-3(2026-11-18): 위치·LOT 정정은 MFC_SUPERVISOR 만 — 같은 센터 작업자 403
    assertThat(
            post(
                    TestJwt.operator("wrk", List.of("MFC_WORKER"), List.of(mfc)),
                    "mfc-backoffice-web",
                    "/mfcs/" + mfc + "/stock-corrections",
                    UUID.randomUUID().toString(),
                    Map.of(
                        "reason",
                        "x",
                        "approvalRef",
                        "A-1",
                        "lines",
                        List.of(
                            Map.of(
                                "sku",
                                "E-00000001",
                                "lotId",
                                "LOT-X",
                                "fromLocation",
                                "A-01-01",
                                "qualityState",
                                "NORMAL",
                                "workState",
                                "STORED",
                                "qty",
                                1,
                                "toLocation",
                                "A-01-02"))))
                .status())
        .isEqualTo(403);
    JsonNode stock = get(op, "/mfcs/" + mfc + "/stock?sku=" + sku).body();
    assertThat(stock.path("lots")).hasSize(1);
    String lot = stock.path("lots").path(0).path("lotId").asString();
    assertThat(stock.path("lots").path(0).path("tracking").asString()).isEqualTo("UNTRACKED");
    assertThat(stock.path("lots").path(0).path("available").asInt()).isEqualTo(3);
    String expiry = java.time.LocalDate.now().plusDays(40).toString();
    Map<String, Object> line = new LinkedHashMap<>();
    line.put("sku", sku);
    line.put("lotId", lot);
    line.put("fromLocation", "A-01-01");
    line.put("qualityState", "NORMAL");
    line.put("workState", "STORED");
    line.put("qty", 4);
    line.put("toSourceLotRef", "SEED-LOT-1");
    line.put("toExpiryDate", expiry);
    Map<String, Object> body =
        Map.of("reason", "시드 LOT 정정", "approvalRef", "seed-v2", "lines", List.of(line));
    String path = "/mfcs/" + mfc + "/stock-corrections";
    Res tooMuch = post(op, "backoffice-web", path, UUID.randomUUID().toString(), body);
    assertThat(tooMuch.status()).isEqualTo(409);
    assertThat(tooMuch.body().path("code").asString()).isEqualTo("INVARIANT_VIOLATION");
    line.put("qty", 3);
    Res ok = post(op, "backoffice-web", path, UUID.randomUUID().toString(), body);
    assertThat(ok.status()).as(ok.body().toString()).isEqualTo(201);
    JsonNode after = get(op, "/mfcs/" + mfc + "/stock?sku=" + sku).body();
    assertThat(after.path("lots")).hasSize(2);
    JsonNode av = availability(sku);
    assertThat(av.path("onHand").asInt()).isEqualTo(5);
    assertThat(av.path("sellable").asInt()).isEqualTo(5);
    assertThat(av.path("reserved").asInt()).isEqualTo(2);
    assertThat(
            get(INBOUND, "/internal/commits/" + ok.body().path("resultId").asString())
                .body()
                .path("commitType")
                .asString())
        .isEqualTo("CORRECTION");
    // 다른 센터 운영자·근거 없음
    String other = TestJwt.operator("op2", List.of(), List.of("MFC-OTHER"));
    assertThat(post(other, "backoffice-web", path, UUID.randomUUID().toString(), body).status())
        .isEqualTo(403);
    assertThat(
            post(
                    op,
                    "backoffice-web",
                    path,
                    UUID.randomUUID().toString(),
                    Map.of("reason", "x", "approvalRef", "", "lines", List.of(line)))
                .status())
        .isEqualTo(422);

    // LOT 라벨(0.20.0): 정정으로 생긴 추적 LOT(기한 있음)이 먼저, 추적 미확인 LOT 은 뒤. 값 = LOT:{lotId}
    jdbc.update(
        "UPDATE sku_projection SET product_name = ?, barcodes = ? WHERE sku = ?",
        "라벨 우유",
        "08801155720019\n8801155720019",
        sku);
    Res found = get(op, "/mfcs/" + mfc + "/lot-labels?sku=" + sku);
    assertThat(found.status()).as(found.body().toString()).isEqualTo(200);
    JsonNode items = found.body().path("items");
    assertThat(items).hasSize(2);
    JsonNode tracked = items.path(0);
    String trackedLot = tracked.path("lotId").asString();
    assertThat(trackedLot).isNotEqualTo(lot);
    assertThat(tracked.path("labelValue").asString()).isEqualTo("LOT:" + trackedLot);
    assertThat(tracked.path("tracking").asString()).isEqualTo("TRACKED");
    assertThat(tracked.path("sourceLotRef").asString()).isEqualTo("SEED-LOT-1");
    assertThat(tracked.path("expiryDate").asString()).isEqualTo(expiry);
    assertThat(tracked.path("onHand").asInt()).isEqualTo(3);
    assertThat(tracked.path("productName").asString()).isEqualTo("라벨 우유");
    assertThat(tracked.path("barcodes")).hasSize(2);
    assertThat(tracked.path("qtyAtLocation").isNull()).isTrue();
    assertThat(items.path(1).path("lotId").asString()).isEqualTo(lot);
    assertThat(items.path(1).path("tracking").asString()).isEqualTo("UNTRACKED");
    assertThat(items.path(1).path("receivedAt").isNull()).isFalse();
    // 위치로 찾기 — 그 위치 수량
    JsonNode atLoc =
        get(op, "/mfcs/" + mfc + "/lot-labels?locationCode=A-01-01&sku=" + sku)
            .body()
            .path("items");
    assertThat(atLoc).hasSize(2);
    assertThat(atLoc.path(0).path("qtyAtLocation").asInt()).isEqualTo(3);
    // 단건(찍은 라벨 해석·재출력)
    Res one = get(op, "/mfcs/" + mfc + "/lot-labels/" + trackedLot);
    assertThat(one.status()).isEqualTo(200);
    assertThat(one.body().path("labelValue").asString()).isEqualTo("LOT:" + trackedLot);
    assertThat(one.body().path("onHand").asInt()).isEqualTo(3);
    // GS1-128(0.21.0, IV-4): lotNo·gs1 — (01) 바코드 GTIN-14, (17) 기한, (10) lotNo
    String lotNo = one.body().path("lotNo").asString();
    assertThat(lotNo).matches("L\\d{12,}");
    String yymmdd = expiry.substring(2, 4) + expiry.substring(5, 7) + expiry.substring(8, 10);
    String gs1 = "(01)08801155720019(17)" + yymmdd + "(10)" + lotNo;
    assertThat(one.body().path("gs1").asString()).isEqualTo(gs1);
    assertThat(items.path(1).path("lotNo").asString()).isNotEqualTo(lotNo).startsWith("L");
    assertThat(items.path(1).path("gs1").asString()).doesNotContain("(17)");
    // 찍은 값으로 찾기 — 괄호 꼴·스캐너 원문(]C1)·예전 QR
    String resolve = "/mfcs/" + mfc + "/lot-resolutions?code=";
    Res byHri = get(op, resolve + gs1);
    assertThat(byHri.status()).as(byHri.body().toString()).isEqualTo(200);
    assertThat(byHri.body().path("lotId").asString()).isEqualTo(trackedLot);
    String raw = "]C10108801155720019" + "17" + yymmdd + "10" + lotNo;
    assertThat(get(op, resolve + raw).body().path("lotId").asString()).isEqualTo(trackedLot);
    assertThat(get(op, resolve + "LOT:" + trackedLot).body().path("lotNo").asString())
        .isEqualTo(lotNo);
    // 다른 상품·다른 기한 → 422, 없는 번호 404, 틀린 값 400
    Res otherGtin = get(op, resolve + "(01)02990000000000(10)" + lotNo);
    assertThat(otherGtin.status()).isEqualTo(422);
    assertThat(otherGtin.body().path("code").asString()).isEqualTo("GS1_MISMATCH");
    assertThat(get(op, resolve + "(17)991231(10)" + lotNo).status()).isEqualTo(422);
    assertThat(get(op, resolve + "(10)L000000000000").status()).isEqualTo(404);
    assertThat(get(op, resolve + "(99)X").status()).isEqualTo(400);
    // 재고 상세에도 lotNo
    JsonNode stockLots = get(op, "/mfcs/" + mfc + "/stock?sku=" + sku).body().path("lots");
    assertThat(stockLots.findValuesAsString("lotNo")).contains(lotNo);
    // MB-1(0.26.0): 센터 재고 목록 — 상품 코드 없이, 쪽 나누기(size 1 → 커서), 거르기
    JsonNode all = get(op, "/mfcs/" + mfc + "/stock-units?size=200").body().path("items");
    assertThat(all.findValuesAsString("sku")).contains(sku);
    assertThat(all.findValuesAsString("lotNo")).contains(lotNo);
    int total = all.size();
    java.util.Set<String> seen = new java.util.HashSet<>();
    String cur = null;
    int pages = 0;
    do {
      JsonNode pg =
          get(op, "/mfcs/" + mfc + "/stock-units?size=1" + (cur == null ? "" : "&cursor=" + cur))
              .body();
      for (JsonNode it : pg.path("items")) {
        seen.add(
            it.path("locationCode").asString()
                + "|"
                + it.path("lotId").asString()
                + "|"
                + it.path("qualityState").asString()
                + "|"
                + it.path("workState").asString());
      }
      cur = pg.path("nextCursor").isNull() ? null : pg.path("nextCursor").asString(null);
      pages++;
    } while (cur != null && pages < 50);
    assertThat(seen).hasSize(total);
    JsonNode unitsAtLoc =
        get(op, "/mfcs/" + mfc + "/stock-units?locationCode=A-01-01&sku=" + sku)
            .body()
            .path("items");
    assertThat(unitsAtLoc.findValuesAsString("locationCode")).containsOnly("A-01-01");
    assertThat(get(op, "/mfcs/" + mfc + "/stock-units?cursor=not-a-cursor").status())
        .isEqualTo(400);
    assertThat(get(other, "/mfcs/" + mfc + "/stock-units").status()).isEqualTo(403);
    // 시뮬레이터 R-15(0.33.0): 위치 앞부분·구역·온도대(이 서비스의 위치 사본) 거르기, 항목 zone·temperatureZone, asOf
    Res byPrefix = get(op, "/mfcs/" + mfc + "/stock-units?size=200&locationPrefix=A-01");
    assertThat(byPrefix.status()).as(byPrefix.body().toString()).isEqualTo(200);
    assertThat(byPrefix.body().path("asOf").asString()).isNotBlank();
    JsonNode prefixed = byPrefix.body().path("items");
    assertThat(prefixed.findValuesAsString("sku")).contains(sku);
    assertThat(prefixed.findValuesAsString("locationCode")).allMatch(c -> c.startsWith("A-01"));
    assertThat(prefixed.findValuesAsString("zone")).containsOnly("STORAGE");
    assertThat(prefixed.findValuesAsString("temperatureZone")).containsOnly("AMBIENT");
    JsonNode ambientShelves =
        get(op, "/mfcs/" + mfc + "/stock-units?size=200&zone=STORAGE&temperatureZone=AMBIENT")
            .body()
            .path("items");
    assertThat(ambientShelves.findValuesAsString("locationCode")).containsOnly("A-01-01");
    assertThat(ambientShelves.size()).isEqualTo(prefixed.size());
    assertThat(
            get(op, "/mfcs/" + mfc + "/stock-units?temperatureZone=FROZEN")
                .body()
                .path("items")
                .size())
        .isZero();
    assertThat(
            get(op, "/mfcs/" + mfc + "/stock-units?locationPrefix=Z-").body().path("items").size())
        .isZero();
    // 시뮬레이터 R-16(0.33.0): 여러 SKU 재고 상세 — 요청 순서, 같은 값 한 번, 재고 없는 SKU 는 빈 목록
    String empty = newSku();
    Res many = get(op, "/mfcs/" + mfc + "/stocks?sku=" + sku + "&sku=" + empty + "&sku=" + sku);
    assertThat(many.status()).as(many.body().toString()).isEqualTo(200);
    assertThat(many.body().path("mfcId").asString()).isEqualTo(mfc);
    assertThat(many.body().path("asOf").asString()).isNotBlank();
    JsonNode stocks = many.body().path("items");
    assertThat(stocks).hasSize(2);
    assertThat(stocks.path(0).path("sku").asString()).isEqualTo(sku);
    assertThat(stocks.path(0).path("lots")).hasSize(2);
    assertThat(stocks.path(0).path("productName").asString()).isEqualTo("라벨 우유");
    assertThat(stocks.path(0).path("units").size())
        .isEqualTo(get(op, "/mfcs/" + mfc + "/stock?sku=" + sku).body().path("units").size());
    assertThat(stocks.path(1).path("sku").asString()).isEqualTo(empty);
    assertThat(stocks.path(1).path("lots")).isEmpty();
    assertThat(stocks.path(1).path("units")).isEmpty();
    StringBuilder tooMany = new StringBuilder("/mfcs/" + mfc + "/stocks?sku=E-00000000");
    for (int i = 1; i <= 100; i++) {
      tooMany.append("&sku=E-").append(String.format("%08d", i));
    }
    assertThat(get(op, tooMany.toString()).status()).isEqualTo(400);
    assertThat(get(op, "/mfcs/" + mfc + "/stocks").status()).isEqualTo(400);
    assertThat(get(other, "/mfcs/" + mfc + "/stocks?sku=" + sku).status()).isEqualTo(403);
    assertThat(get(op, "/mfcs/" + mfc + "/lot-labels/LOT-NONE").status()).isEqualTo(404);
    assertThat(get(op, "/mfcs/" + mfc + "/lot-labels").status()).isEqualTo(400);
    assertThat(get(other, "/mfcs/" + mfc + "/lot-labels/" + trackedLot).status()).isEqualTo(403);
  }

  @Test
  void concurrentReservationsOnLastUnitsOnlyOneSucceeds() throws Exception {
    // TC-09: H5/E5/R0/A5 에 주문 A4·B4 동시 → 하나만 성공(R4/A1)
    String sku = newSku();
    handlingOn(sku);
    stocked(sku, 5);
    int rounds = 2;
    ExecutorService pool = Executors.newFixedThreadPool(rounds);
    try {
      CountDownLatch start = new CountDownLatch(1);
      List<Future<Res>> futures = new ArrayList<>();
      for (int i = 0; i < rounds; i++) {
        String order = "ORD-C" + i;
        Callable<Res> c =
            () -> {
              start.await();
              return reserve(UUID.randomUUID().toString(), reserveBody(order, Map.of(sku, 4)));
            };
        futures.add(pool.submit(c));
      }
      start.countDown();
      List<Integer> statuses = new ArrayList<>();
      for (Future<Res> f : futures) {
        statuses.add(f.get().status());
      }
      assertThat(statuses).containsExactlyInAnyOrder(201, 422);
    } finally {
      pool.shutdownNow();
    }
    JsonNode a = availability(sku);
    assertThat(a.path("reserved").asInt()).isEqualTo(4);
    assertThat(a.path("available").asInt()).isEqualTo(1);
  }

  @Test
  void expiredHoldIsSweptAndPublished() throws Exception {
    String sku = newSku();
    handlingOn(sku);
    stocked(sku, 3);
    Res ok = reserve(UUID.randomUUID().toString(), reserveBody("ORD-EXP", Map.of(sku, 2)));
    assertThat(ok.status()).isEqualTo(201);
    String reservationId = ok.body().path("resultId").asString();
    assertThat(availability(sku).path("available").asInt()).isEqualTo(1);

    // 만료 시각을 과거로(TTL 최소 1분이라 시험에서 앞당김) → 만료 작업이 EXPIRED, R−q
    jdbc.update(
        "UPDATE reservation SET expires_at = ? WHERE reservation_id = ?",
        Timestamp.from(Instant.now().minusSeconds(1)),
        reservationId);
    Instant until = Instant.now().plus(Duration.ofSeconds(30));
    JsonNode rv = get(ORCH, "/internal/reservations/" + reservationId).body();
    while (!"EXPIRED".equals(rv.path("state").asString()) && Instant.now().isBefore(until)) {
      Thread.sleep(300);
      rv = get(ORCH, "/internal/reservations/" + reservationId).body();
    }
    assertThat(rv.path("state").asString()).isEqualTo("EXPIRED");
    assertThat(rv.path("version").asInt()).isEqualTo(2);
    assertThat(availability(sku).path("reserved").asInt()).isZero();
    assertThat(availability(sku).path("available").asInt()).isEqualTo(3);
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM outbox_event WHERE topic = 'mfc.inventory.v1'"
                    + " AND type = 'InventoryHoldExpired' AND aggregateid = ?",
                Integer.class,
                reservationId))
        .isEqualTo(1);

    // 만료된 예약 확정 → 409, 해제 → 변화 없는 성공
    Res confirm =
        post(
            ORCH,
            "order-orchestration-service",
            "/internal/reservations/" + reservationId + "/confirmations",
            UUID.randomUUID().toString(),
            Map.of("orderId", "ORD-EXP"));
    assertThat(confirm.status()).isEqualTo(409);
    Res release =
        post(
            ORCH,
            "order-orchestration-service",
            "/internal/reservations/" + reservationId + "/releases",
            UUID.randomUUID().toString(),
            Map.of("reason", "PAYMENT_FAILED"));
    assertThat(release.status()).isEqualTo(200);
    assertThat(release.body().path("appliedQty").asInt()).isZero();
    assertThat(availability(sku).path("available").asInt()).isEqualTo(3);
  }

  Res qualityAt(String type, String ref, String sku, String lot, String loc, String work, int qty) {
    Map<String, Object> b = new LinkedHashMap<>();
    b.put("postingType", type);
    b.put("mfcId", mfc);
    b.put("qualityDecisionId", "QD-" + UUID.randomUUID());
    b.put("approvalRef", ref);
    b.put(
        "lines",
        List.of(
            Map.of("sku", sku, "lotId", lot, "locationCode", loc, "qty", qty, "workState", work)));
    return post(
        QUALITY,
        "mfc-quality-service",
        "/internal/quality-postings",
        UUID.randomUUID().toString(),
        b);
  }

  int unitQ(String sku, String location, String quality, String work) {
    return jdbc.queryForObject(
        "SELECT COALESCE(SUM(qty), 0) FROM stock_unit WHERE mfc_id = ? AND sku = ? AND location_code = ?"
            + " AND quality_state = ? AND work_state = ?",
        Integer.class,
        mfc,
        sku,
        location,
        quality,
        work);
  }

  /**
   * 격리 이동(0.35.0, IV-6): 수령 구역 격리품 → 격리 구역(온도대 = 보관 유형). 품질 해제·폐기는 처음 위치를 보내도 옮겨진 격리품을 따라가고, 격리
   * 구역에서 해제한 것은 UNSTOWED(적치 뒤 판매).
   */
  @Test
  void quarantineMoveToQuarantineZoneAndQualityFollowsTheStock() {
    location("QRT-A-01", "QUARANTINE", "AMBIENT", "ACTIVE", 1);
    location("QRT-C-01", "QUARANTINE", "CHILLED", "ACTIVE", 1);
    awaitLocations(5);
    String sku = newSku();
    handlingOn(sku);
    projection(sku, "AMBIENT");
    String receiptId = "RCV-" + UUID.randomUUID();
    assertThat(postReceipt(UUID.randomUUID().toString(), receipt(receiptId, sku, 0, 4)).status())
        .isEqualTo(201);
    String lot =
        get(INBOUND, "/internal/receipts/" + receiptId)
            .body()
            .path("lines")
            .path(0)
            .path("lotId")
            .asString();
    assertThat(unitQ(sku, "RCV-DOCK", "QUARANTINED", "UNSTOWED")).isEqualTo(4);

    // 추천 = 격리 구역·같은 온도대
    JsonNode sug =
        get(
                INBOUND,
                "/internal/placement-suggestions?mfcId="
                    + mfc
                    + "&sku="
                    + sku
                    + "&lotId="
                    + lot
                    + "&qty=4&purpose=QUARANTINE")
            .body();
    assertThat(sug.path("locationCodes").size()).isEqualTo(1);
    assertThat(sug.path("locationCodes").path(0).asString()).isEqualTo("QRT-A-01");

    var lines = List.<Map<String, Object>>of(Map.of("sku", sku, "lotId", lot, "qty", 4));
    Res shelf = execute("QUARANTINE_MOVE", "RCV-DOCK", "A-01-01", lines);
    assertThat(shelf.body().path("code").asString()).isEqualTo("LOCATION_ZONE_MISMATCH");
    Res chilled = execute("QUARANTINE_MOVE", "RCV-DOCK", "QRT-C-01", lines);
    assertThat(chilled.body().path("code").asString()).isEqualTo("TEMPERATURE_ZONE_MISMATCH");
    Res moved = execute("QUARANTINE_MOVE", "RCV-DOCK", "QRT-A-01", lines);
    assertThat(moved.status()).as(moved.body().toString()).isEqualTo(201);
    assertThat(unitQ(sku, "RCV-DOCK", "QUARANTINED", "UNSTOWED")).isZero();
    assertThat(unitQ(sku, "QRT-A-01", "QUARANTINED", "STORED")).isEqualTo(4);
    JsonNode av = availability(sku);
    assertThat(av.path("onHand").asInt()).isEqualTo(4);
    assertThat(av.path("quarantined").asInt()).isEqualTo(4);
    assertThat(av.path("sellable").asInt()).isZero();

    // mfc-quality 는 처음 위치(수령 구역·UNSTOWED)를 보낸다 — 격리 구역에서 빠진다
    Res rel = qualityAt("RELEASE", "QD-R", sku, lot, "RCV-DOCK", "UNSTOWED", 1);
    assertThat(rel.status()).as(rel.body().toString()).isEqualTo(201);
    assertThat(unitQ(sku, "QRT-A-01", "NORMAL", "UNSTOWED")).isEqualTo(1);
    av = availability(sku);
    assertThat(av.path("quarantined").asInt()).isEqualTo(3);
    assertThat(av.path("sellable").asInt()).isZero(); // 적치 전
    assertThat(qualityAt("DISPOSE", "DSP-R", sku, lot, "RCV-DOCK", "UNSTOWED", 4).status())
        .isEqualTo(422);
    assertThat(qualityAt("DISPOSE", "DSP-R", sku, lot, "RCV-DOCK", "UNSTOWED", 3).status())
        .isEqualTo(201);
    av = availability(sku);
    assertThat(av.path("onHand").asInt()).isEqualTo(1);
    assertThat(av.path("quarantined").asInt()).isZero();
    // 해제분은 격리 구역에서 선반으로 적치
    Res put =
        execute(
            "PUTAWAY",
            "QRT-A-01",
            "A-01-01",
            List.<Map<String, Object>>of(Map.of("sku", sku, "lotId", lot, "qty", 1)));
    assertThat(put.status()).as(put.body().toString()).isEqualTo(201);
    assertThat(availability(sku).path("sellable").asInt()).isEqualTo(1);
  }

  /**
   * 이동 현장 예외(0.35.0, 사용자 결정 2026-11-20 "PICK 결품처럼"): 아직 집지 않은 몫 — SHORT 는 출발 칸 분실 조사 보류, DAMAGED 는
   * 출발 칸 격리, 이동 수량이 줄어 남은 것만 옮기면 끝난다. E 순변화 없음.
   */
  @Test
  void moveExceptionHoldsOrQuarantinesUnpickedShareAndShrinksTheMove() {
    shelf("B-01-01", "STORAGE", 1000, 600, 400, false);
    shelf("CRT-A-01", "CART", 0, 0, 0, false);
    shelf("H-01-01", "PICKING", 1000, 600, 400, true);
    awaitLocations(6);
    String sku = newSku();
    handlingOn(sku);
    stocked(sku, 10);
    String lot =
        jdbc.queryForObject(
            "SELECT lot_id FROM stock_unit WHERE mfc_id = ? AND sku = ? LIMIT 1",
            String.class,
            mfc,
            sku);
    String moveId = "MV-EX-" + UUID.randomUUID().toString().substring(0, 8);
    Res created =
        move("/internal/move-allocations", moveBody(moveId, sku, lot, "A-01-01", "B-01-01", 10));
    assertThat(created.status()).as(created.body().toString()).isEqualTo(201);
    String path = "/internal/move-allocations/" + moveId + "/exceptions";
    String rep1 = "EXC-" + UUID.randomUUID();
    Res shortRes = move(path, Map.of("reportId", rep1, "reason", "SHORT", "qty", 2));
    assertThat(shortRes.status()).as(shortRes.body().toString()).isEqualTo(201);
    assertThat(shortRes.body().path("heldQty").asInt()).isEqualTo(2);
    assertThat(shortRes.body().path("move").path("qty").asInt()).isEqualTo(8);
    assertThat(
            jdbc.queryForObject(
                "SELECT COALESCE(SUM(qty), 0) FROM stock_hold WHERE mfc_id = ? AND sku = ?"
                    + " AND reason = 'SHORT' AND state = 'OPEN' AND location_code = 'A-01-01'",
                Integer.class,
                mfc,
                sku))
        .isEqualTo(2);
    // 같은 보고 다시 → 같은 결과, 다른 내용 → 409
    assertThat(
            move(path, Map.of("reportId", rep1, "reason", "SHORT", "qty", 2))
                .body()
                .path("commitId")
                .asString())
        .isEqualTo(shortRes.body().path("commitId").asString());
    assertThat(move(path, Map.of("reportId", rep1, "reason", "SHORT", "qty", 1)).status())
        .isEqualTo(409);

    Res dmg =
        move(path, Map.of("reportId", "EXC-" + UUID.randomUUID(), "reason", "DAMAGED", "qty", 3));
    assertThat(dmg.status()).as(dmg.body().toString()).isEqualTo(201);
    assertThat(dmg.body().path("quarantinedQty").asInt()).isEqualTo(3);
    assertThat(dmg.body().path("move").path("qty").asInt()).isEqualTo(5);
    assertThat(unitQ(sku, "A-01-01", "QUARANTINED", "STORED")).isEqualTo(3);
    JsonNode av = availability(sku);
    assertThat(av.path("onHand").asInt()).isEqualTo(10);
    assertThat(av.path("quarantined").asInt()).isEqualTo(3);
    assertThat(av.path("sellable").asInt()).isZero(); // 이동 5 + 분실 보류 2 + 격리 3
    // 남은 배정 초과
    assertThat(
            move(path, Map.of("reportId", "EXC-" + UUID.randomUUID(), "reason", "SHORT", "qty", 6))
                .body()
                .path("code")
                .asString())
        .isEqualTo("MOVE_QTY_EXCEEDED");
    // 남은 5 를 옮기면 끝
    Res picked =
        move(
            "/internal/move-allocations/" + moveId + "/pickups",
            Map.of(
                "executionId", "EXE-" + UUID.randomUUID(), "cartLocation", "CRT-A-01", "qty", 5));
    assertThat(picked.status()).as(picked.body().toString()).isEqualTo(200);
    Res drop =
        move(
            "/internal/move-allocations/" + moveId + "/drops",
            Map.of("executionId", "EXE-" + UUID.randomUUID(), "toLocation", "B-01-01", "qty", 5));
    assertThat(drop.body().path("state").asString()).isEqualTo("COMPLETED");
    assertThat(availability(sku).path("sellable").asInt()).isEqualTo(5);

    // 아무것도 안 집은 이동이 예외로 0 이 되면 CANCELLED
    String move2 = "MV-EX2-" + UUID.randomUUID().toString().substring(0, 8);
    Res m2 = move("/internal/move-allocations", moveBody(move2, sku, lot, "B-01-01", "H-01-01", 5));
    assertThat(m2.status()).as(m2.body().toString()).isEqualTo(201);
    Res gone =
        move(
            "/internal/move-allocations/" + move2 + "/exceptions",
            Map.of("reportId", "EXC-" + UUID.randomUUID(), "reason", "BLOCKED", "qty", 5));
    assertThat(gone.status()).as(gone.body().toString()).isEqualTo(201);
    assertThat(gone.body().path("move").path("state").asString()).isEqualTo("CANCELLED");
  }

  /**
   * 예약 없는 재고 예외(0.35.0 — 입고 적치): 적치 전(UNSTOWED) 못 찾음은 E 변화 없이 그 양을 적치 못 하게, 선반(STORED) 파손은 격리(E−q).
   */
  @Test
  void stockExceptionOnPutawayStockHoldsUnstowedAndQuarantinesShelf() {
    String sku = newSku();
    handlingOn(sku);
    projection(sku, "AMBIENT");
    String receiptId = "RCV-" + UUID.randomUUID();
    assertThat(postReceipt(UUID.randomUUID().toString(), receipt(receiptId, sku, 6, 0)).status())
        .isEqualTo(201);
    String lot =
        get(INBOUND, "/internal/receipts/" + receiptId)
            .body()
            .path("lines")
            .path(0)
            .path("lotId")
            .asString();
    Res insp =
        execute(
            "INSPECT",
            "RCV-DOCK",
            null,
            List.<Map<String, Object>>of(
                Map.of("sku", sku, "lotId", lot, "qty", 6, "resultQuality", "NORMAL")));
    assertThat(insp.status()).as(insp.body().toString()).isEqualTo(201);
    Map<String, Object> b = new LinkedHashMap<>();
    b.put("reportId", "EXC-" + UUID.randomUUID());
    b.put("mfcId", mfc);
    b.put("sku", sku);
    b.put("lotId", lot);
    b.put("locationCode", "RCV-DOCK");
    b.put("workState", "UNSTOWED");
    b.put("reason", "SHORT");
    b.put("qty", 2);
    b.put("sourceRef", "TSK-1");
    Res held =
        post(
            INBOUND,
            "mfc-inbound-service",
            "/internal/stock-exceptions",
            UUID.randomUUID().toString(),
            b);
    assertThat(held.status()).as(held.body().toString()).isEqualTo(201);
    assertThat(held.body().path("heldQty").asInt()).isEqualTo(2);
    JsonNode av = availability(sku);
    assertThat(av.path("onHand").asInt()).isEqualTo(6);
    assertThat(av.path("sellable").asInt()).isZero();
    var all = List.<Map<String, Object>>of(Map.of("sku", sku, "lotId", lot, "qty", 6));
    assertThat(execute("PUTAWAY", "RCV-DOCK", "A-01-01", all).status()).isEqualTo(422);
    var four = List.<Map<String, Object>>of(Map.of("sku", sku, "lotId", lot, "qty", 4));
    assertThat(execute("PUTAWAY", "RCV-DOCK", "A-01-01", four).status()).isEqualTo(201);
    assertThat(availability(sku).path("sellable").asInt()).isEqualTo(4);

    Map<String, Object> d = new LinkedHashMap<>(b);
    d.put("reportId", "EXC-" + UUID.randomUUID());
    d.put("locationCode", "A-01-01");
    d.put("workState", "STORED");
    d.put("reason", "DAMAGED");
    d.put("qty", 1);
    Res dmg =
        post(
            INBOUND,
            "mfc-inbound-service",
            "/internal/stock-exceptions",
            UUID.randomUUID().toString(),
            d);
    assertThat(dmg.status()).as(dmg.body().toString()).isEqualTo(201);
    assertThat(dmg.body().path("quarantinedQty").asInt()).isEqualTo(1);
    av = availability(sku);
    assertThat(av.path("quarantined").asInt()).isEqualTo(1);
    assertThat(av.path("sellable").asInt()).isEqualTo(3);
  }

  /**
   * (0.37.0, 사용자 결정 2026-11-20) 수령장(UNSTOWED) 분실 조사 보류는 센터 관리자 재고 정정으로 — 찾음 = 보류 해제(다시 적치), 못 찾음 =
   * 손실.
   */
  @Test
  void supervisorCorrectionResolvesDockHoldIntoFoundAndLost() {
    String sku = newSku();
    handlingOn(sku);
    projection(sku, "AMBIENT");
    String receiptId = "RCV-" + UUID.randomUUID();
    assertThat(postReceipt(UUID.randomUUID().toString(), receipt(receiptId, sku, 5, 0)).status())
        .isEqualTo(201);
    String lot =
        get(INBOUND, "/internal/receipts/" + receiptId)
            .body()
            .path("lines")
            .path(0)
            .path("lotId")
            .asString();
    assertThat(
            execute(
                    "INSPECT",
                    "RCV-DOCK",
                    null,
                    List.<Map<String, Object>>of(
                        Map.of("sku", sku, "lotId", lot, "qty", 5, "resultQuality", "NORMAL")))
                .status())
        .isEqualTo(201);
    String reportId = "EXC-" + UUID.randomUUID();
    Map<String, Object> b = new LinkedHashMap<>();
    b.put("reportId", reportId);
    b.put("mfcId", mfc);
    b.put("sku", sku);
    b.put("lotId", lot);
    b.put("locationCode", "RCV-DOCK");
    b.put("workState", "UNSTOWED");
    b.put("reason", "SHORT");
    b.put("qty", 3);
    assertThat(
            post(
                    INBOUND,
                    "mfc-inbound-service",
                    "/internal/stock-exceptions",
                    UUID.randomUUID().toString(),
                    b)
                .status())
        .isEqualTo(201);
    var three = List.<Map<String, Object>>of(Map.of("sku", sku, "lotId", lot, "qty", 3));
    assertThat(execute("PUTAWAY", "RCV-DOCK", "A-01-01", three).status()).isEqualTo(422);

    String path = "/mfcs/" + mfc + "/stock-corrections";
    String sup = TestJwt.operator("sup-h", List.of("MFC_SUPERVISOR"), List.of(mfc));
    Map<String, Object> res = new LinkedHashMap<>();
    res.put("sku", sku);
    res.put("lotId", lot);
    res.put("locationCode", "RCV-DOCK");
    res.put("foundQty", 1);
    res.put("lostQty", 1);
    Map<String, Object> body =
        Map.of("reason", "수령장 분실 조사 정리", "approvalRef", "A-H1", "holdResolutions", List.of(res));
    // 작업자 403, 열린 보류(3)와 합이 다르면 409
    assertThat(
            post(
                    TestJwt.operator("wrk-h", List.of("MFC_WORKER"), List.of(mfc)),
                    "mfc-backoffice-web",
                    path,
                    UUID.randomUUID().toString(),
                    body)
                .status())
        .isEqualTo(403);
    Res mismatch = post(sup, "mfc-backoffice-web", path, UUID.randomUUID().toString(), body);
    assertThat(mismatch.status()).isEqualTo(409);
    assertThat(mismatch.body().path("code").asString()).isEqualTo("HOLD_QTY_MISMATCH");

    res.put("foundQty", 2);
    String key = UUID.randomUUID().toString();
    Res ok = post(sup, "mfc-backoffice-web", path, key, body);
    assertThat(ok.status()).as(ok.body().toString()).isEqualTo(201);
    // 못 찾은 1 → H−1, 적치 전이라 E 는 그대로(0)
    JsonNode av = availability(sku);
    assertThat(av.path("onHand").asInt()).isEqualTo(4);
    assertThat(av.path("sellable").asInt()).isZero();
    // 같은 키 = 같은 결과, 보류는 이미 풀려 두 번 반영되지 않는다
    assertThat(post(sup, "mfc-backoffice-web", path, key, body).body().path("resultId").asString())
        .isEqualTo(ok.body().path("resultId").asString());
    Res none = post(sup, "mfc-backoffice-web", path, UUID.randomUUID().toString(), body);
    assertThat(none.status()).isEqualTo(409);
    assertThat(none.body().path("code").asString()).isEqualTo("NO_OPEN_HOLD");
    // 찾은 2 + 원래 보류 밖 2 = 4 모두 적치 가능
    var four = List.<Map<String, Object>>of(Map.of("sku", sku, "lotId", lot, "qty", 4));
    assertThat(execute("PUTAWAY", "RCV-DOCK", "A-01-01", four).status()).isEqualTo(201);
    av = availability(sku);
    assertThat(av.path("onHand").asInt()).isEqualTo(4);
    assertThat(av.path("sellable").asInt()).isEqualTo(4);
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM stock_hold WHERE source_ref = ? AND state = 'RESOLVED'"
                    + " AND resolved_ref = ?",
                Integer.class,
                reportId,
                "CORRECTION:" + key))
        .isEqualTo(1);
    String resolved =
        jdbc.queryForObject(
            "SELECT payload::text FROM outbox_event WHERE type = 'StockHoldResolved' AND aggregateid = ?",
            String.class,
            key);
    assertThat(resolved).contains(reportId).contains("\"foundQty\": 2").contains("\"lostQty\": 1");
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM outbox_event WHERE type = 'StockAdjusted' AND aggregateid = ?",
                Integer.class,
                key))
        .isEqualTo(1);
  }

  /** 열린 분실 조사 보류 목록(0.38.0) — 선반 PICK 결품 보류(COUNT)·수령장 보류(CORRECTION), 정정으로 풀면 사라진다. */
  @Test
  void openStockHoldsListShelfAndDockHoldsUntilResolved() {
    // 선반 보류: 적치 5 → 확정 예약 2 → PICK 결품 SHORT 1 (A-01-01 NORMAL·STORED)
    String shelfSku = newSku();
    handlingOn(shelfSku);
    stocked(shelfSku, 5);
    String rid = confirmedReservation("ORD-HL-" + UUID.randomUUID(), shelfSku, 2);
    String shelfLot =
        get(ORCH, "/internal/reservations/" + rid + "/pick-plan")
            .body()
            .path("parts")
            .path(0)
            .path("lotId")
            .asString();
    String pickReport = "SR-HL-" + UUID.randomUUID();
    assertThat(shortage(pickReport, rid, shelfSku, shelfLot, 1, "SHORT").status()).isEqualTo(201);

    // 수령장 보류: 수령 5 → 검수 → 적치 전 재고 예외 SHORT 3 (RCV-DOCK NORMAL·UNSTOWED)
    String dockSku = newSku();
    handlingOn(dockSku);
    projection(dockSku, "AMBIENT");
    String receiptId = "RCV-" + UUID.randomUUID();
    assertThat(
            postReceipt(UUID.randomUUID().toString(), receipt(receiptId, dockSku, 5, 0)).status())
        .isEqualTo(201);
    String dockLot =
        get(INBOUND, "/internal/receipts/" + receiptId)
            .body()
            .path("lines")
            .path(0)
            .path("lotId")
            .asString();
    assertThat(
            execute(
                    "INSPECT",
                    "RCV-DOCK",
                    null,
                    List.<Map<String, Object>>of(
                        Map.of(
                            "sku", dockSku, "lotId", dockLot, "qty", 5, "resultQuality", "NORMAL")))
                .status())
        .isEqualTo(201);
    String dockReport = "EXC-HL-" + UUID.randomUUID();
    Map<String, Object> ex = new LinkedHashMap<>();
    ex.put("reportId", dockReport);
    ex.put("mfcId", mfc);
    ex.put("sku", dockSku);
    ex.put("lotId", dockLot);
    ex.put("locationCode", "RCV-DOCK");
    ex.put("workState", "UNSTOWED");
    ex.put("reason", "SHORT");
    ex.put("qty", 3);
    assertThat(
            post(
                    INBOUND,
                    "mfc-inbound-service",
                    "/internal/stock-exceptions",
                    UUID.randomUUID().toString(),
                    ex)
                .status())
        .isEqualTo(201);

    // 그 센터 작업자(역할 무관)도 본다 — 위치 순: A-01-01(선반) → RCV-DOCK(수령장)
    String op = TestJwt.operator("wrk-hl", List.of("MFC_WORKER"), List.of(mfc));
    String path = "/mfcs/" + mfc + "/stock-holds";
    Res all = get(op, path + "?size=200");
    assertThat(all.status()).as(all.body().toString()).isEqualTo(200);
    assertThat(all.body().path("asOf").asString()).isNotBlank();
    JsonNode items = all.body().path("items");
    assertThat(items.size()).as(all.body().toString()).isEqualTo(2);
    JsonNode shelf = items.path(0);
    assertThat(shelf.path("locationCode").asString()).isEqualTo("A-01-01");
    assertThat(shelf.path("sku").asString()).isEqualTo(shelfSku);
    assertThat(shelf.path("lotId").asString()).isEqualTo(shelfLot);
    assertThat(shelf.path("qualityState").asString()).isEqualTo("NORMAL");
    assertThat(shelf.path("workState").asString()).isEqualTo("STORED");
    assertThat(shelf.path("heldQty").asInt()).isEqualTo(1);
    assertThat(shelf.path("unitQty").asInt()).isEqualTo(5);
    assertThat(shelf.path("resolution").asString()).isEqualTo("COUNT");
    assertThat(shelf.path("zone").asString()).isEqualTo("STORAGE");
    assertThat(shelf.path("firstHeldAt").asString()).isNotBlank();
    JsonNode shelfSrc = shelf.path("sources");
    assertThat(shelfSrc.size()).isEqualTo(1);
    assertThat(shelfSrc.path(0).path("reportId").asString()).isEqualTo(pickReport);
    assertThat(shelfSrc.path(0).path("kind").asString()).isEqualTo("PICK_SHORTAGE");
    assertThat(shelfSrc.path(0).path("reason").asString()).isEqualTo("SHORT");
    assertThat(shelfSrc.path(0).path("qty").asInt()).isEqualTo(1);
    JsonNode dock = items.path(1);
    assertThat(dock.path("locationCode").asString()).isEqualTo("RCV-DOCK");
    assertThat(dock.path("sku").asString()).isEqualTo(dockSku);
    assertThat(dock.path("workState").asString()).isEqualTo("UNSTOWED");
    assertThat(dock.path("heldQty").asInt()).isEqualTo(3);
    assertThat(dock.path("unitQty").asInt()).isEqualTo(5);
    assertThat(dock.path("resolution").asString()).isEqualTo("CORRECTION");
    assertThat(dock.path("lotNo").asString()).isNotBlank();
    assertThat(dock.path("sources").path(0).path("reportId").asString()).isEqualTo(dockReport);
    assertThat(dock.path("sources").path(0).path("kind").asString()).isEqualTo("STOCK_EXCEPTION");

    // 거르기·쪽 나누기, 틀린 커서 400, 다른 센터 403
    JsonNode unstowed = get(op, path + "?workState=UNSTOWED").body().path("items");
    assertThat(unstowed.size()).isEqualTo(1);
    assertThat(unstowed.path(0).path("sku").asString()).isEqualTo(dockSku);
    assertThat(get(op, path + "?sku=" + shelfSku).body().path("items").size()).isEqualTo(1);
    assertThat(get(op, path + "?locationCode=RCV-DOCK").body().path("items").size()).isEqualTo(1);
    Res first = get(op, path + "?size=1");
    assertThat(first.body().path("items").size()).isEqualTo(1);
    String cur = first.body().path("nextCursor").asString();
    assertThat(cur).isNotBlank();
    Res second = get(op, path + "?size=1&cursor=" + cur);
    assertThat(second.body().path("items").path(0).path("locationCode").asString())
        .isEqualTo("RCV-DOCK");
    assertThat(second.body().path("nextCursor").isNull()).isTrue();
    assertThat(get(op, path + "?cursor=not-a-cursor").status()).isEqualTo(400);
    String other = TestJwt.operator("sup-x", List.of("MFC_SUPERVISOR"), List.of("MFC-OTHER-1"));
    assertThat(get(other, path).status()).isEqualTo(403);

    // 수령장 줄 = 정정 holdResolutions 한 줄(sku·lotId·locationCode 그대로, found + lost = heldQty) → 목록에서 사라짐
    Map<String, Object> res = new LinkedHashMap<>();
    res.put("sku", dock.path("sku").asString());
    res.put("lotId", dock.path("lotId").asString());
    res.put("locationCode", dock.path("locationCode").asString());
    res.put("foundQty", 2);
    res.put("lostQty", dock.path("heldQty").asInt() - 2);
    String sup = TestJwt.operator("sup-hl", List.of("MFC_SUPERVISOR"), List.of(mfc));
    String corrections = "/mfcs/" + mfc + "/stock-corrections";
    Res ok =
        post(
            sup,
            "mfc-backoffice-web",
            corrections,
            UUID.randomUUID().toString(),
            Map.of("reason", "수령장 보류 정리", "approvalRef", "A-HL", "holdResolutions", List.of(res)));
    assertThat(ok.status()).as(ok.body().toString()).isEqualTo(201);
    JsonNode left = get(op, path).body().path("items");
    assertThat(left.size()).isEqualTo(1);
    assertThat(left.path(0).path("locationCode").asString()).isEqualTo("A-01-01");
    // 선반 줄은 정정으로 풀 수 없다(정정은 UNSTOWED 보류만) — 실사가 푼다
    Map<String, Object> shelfRes = new LinkedHashMap<>();
    shelfRes.put("sku", shelfSku);
    shelfRes.put("lotId", shelfLot);
    shelfRes.put("locationCode", "A-01-01");
    shelfRes.put("foundQty", 1);
    shelfRes.put("lostQty", 0);
    Res shelfTry =
        post(
            sup,
            "mfc-backoffice-web",
            corrections,
            UUID.randomUUID().toString(),
            Map.of(
                "reason", "선반 보류", "approvalRef", "A-HL2", "holdResolutions", List.of(shelfRes)));
    assertThat(shelfTry.status()).isEqualTo(409);
    assertThat(shelfTry.body().path("code").asString()).isEqualTo("NO_OPEN_HOLD");
  }

  Res lotSaleHold(String action, String lotId, String incidentId) {
    return post(
        QUALITY,
        "mfc-quality-service",
        "/internal/lot-sale-holds" + ("release".equals(action) ? "/releases" : ""),
        UUID.randomUUID().toString(),
        Map.of("mfcId", mfc, "lotId", lotId, "sourceRef", incidentId));
  }

  int openQualityHeld(String lotId) {
    return jdbc.queryForObject(
        "SELECT COALESCE(SUM(qty), 0) FROM stock_hold WHERE state = 'OPEN' AND reason = 'QUALITY'"
            + " AND mfc_id = ? AND lot_id = ?",
        Integer.class,
        mfc,
        lotId);
  }

  /**
   * 품질 사고 LOT 판매 보류(0.39.0, IV-09 범위 불명 보류): 걸면 그 LOT 정상 재고가 E 에서 빠지고(격리 아님) 넘는 예약은 다른 LOT 으로 재확보,
   * 보류 중 새로 들어온 같은 LOT 도 주기 작업이 막고, 격리하면 그만큼 보류가 줄고, 마지막 사고가 풀면 E 로 돌아온다. 분실 조사 보류 목록·실사 대상이 아니다.
   */
  @Test
  void incidentLotSaleHoldTakesLotOutOfSaleUntilLastIncidentReleases() {
    java.time.LocalDate today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Seoul"));
    String sku = newSku();
    handlingOn(sku);
    stocked(
        "RCV-" + UUID.randomUUID(),
        List.of(
            line(sku, 5, 0, "LOT-SH-A", today.plusDays(40).toString()),
            line(sku, 5, 0, "LOT-SH-B", today.plusDays(80).toString())));
    String rid = confirmedReservation("ORD-SH", sku, 3);
    String lotA =
        get(ORCH, "/internal/reservations/" + rid + "/pick-plan")
            .body()
            .path("parts")
            .path(0)
            .path("lotId")
            .asString();
    assertThat(availability(sku).path("available").asInt()).isEqualTo(7);

    // 걸기 — LOT A 5 개 판매 보류(격리 아님), 예약 3 은 LOT B 로 재확보 → H10 Q0 E5 R3 A2
    Res placed = lotSaleHold("place", lotA, "QIN-1");
    assertThat(placed.status()).as(placed.body().toString()).isEqualTo(200);
    assertThat(placed.body().path("state").asString()).isEqualTo("ACTIVE");
    assertThat(placed.body().path("heldQty").asInt()).isEqualTo(5);
    JsonNode av = availability(sku);
    assertThat(av.path("onHand").asInt()).isEqualTo(10);
    assertThat(av.path("quarantined").asInt()).isZero();
    assertThat(av.path("sellable").asInt()).isEqualTo(5);
    assertThat(av.path("reserved").asInt()).isEqualTo(3);
    assertThat(
            jdbc.queryForObject(
                "SELECT COALESCE(SUM(qty), 0) FROM reservation_part WHERE reservation_id = ?"
                    + " AND state IN ('HELD', 'CONFIRMED') AND lot_id <> ?",
                Integer.class,
                rid,
                lotA))
        .isEqualTo(3);
    // 같은 걸기를 다시 — 같은 결과, 더 막지 않음
    assertThat(lotSaleHold("place", lotA, "QIN-1").body().path("heldQty").asInt()).isEqualTo(5);
    // 보류분은 판매 불가 — 새 예약이 5 를 넘으면 거절
    assertThat(
            reserve(UUID.randomUUID().toString(), reserveBody("ORD-SH2", Map.of(sku, 3))).status())
        .isEqualTo(422);
    // 분실 조사 보류 목록에는 안 나온다
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM stock_hold WHERE state = 'OPEN' AND lot_id = ?"
                    + " AND reason NOT IN ('MOVE', 'QUALITY')",
                Integer.class,
                lotA))
        .isZero();

    // 보류 중 같은 LOT 이 더 들어오면 주기 작업이 막는다
    stocked(
        "RCV-" + UUID.randomUUID(),
        List.of(line(sku, 2, 0, "LOT-SH-A", today.plusDays(40).toString())));
    assertThat(availability(sku).path("sellable").asInt()).isEqualTo(7);
    lotSaleHolds.sweep();
    assertThat(openQualityHeld(lotA)).isEqualTo(7);
    assertThat(availability(sku).path("sellable").asInt()).isEqualTo(5);

    // 격리 2 → 보류가 그만큼 줄고 E 는 그대로(이미 빠져 있음)
    Res q = quality("QUARANTINE", "QD-SH", sku, lotA, 2);
    assertThat(q.status()).as(q.body().toString()).isEqualTo(201);
    assertThat(openQualityHeld(lotA)).isEqualTo(5);
    av = availability(sku);
    assertThat(av.path("quarantined").asInt()).isEqualTo(2);
    assertThat(av.path("sellable").asInt()).isEqualTo(5);

    // 두 번째 사고가 같은 LOT — 첫 사고를 풀어도 보류 그대로, 마지막이 풀 때 E 로
    assertThat(lotSaleHold("place", lotA, "QIN-2").body().path("activeSources").asInt())
        .isEqualTo(2);
    Res r1 = lotSaleHold("release", lotA, "QIN-1");
    assertThat(r1.status()).as(r1.body().toString()).isEqualTo(200);
    assertThat(r1.body().path("state").asString()).isEqualTo("RELEASED");
    assertThat(r1.body().path("heldQty").asInt()).isEqualTo(5);
    // 푼 사고를 다시 걸어도 되살리지 않는다
    assertThat(lotSaleHold("place", lotA, "QIN-1").body().path("state").asString())
        .isEqualTo("RELEASED");
    Res r2 = lotSaleHold("release", lotA, "QIN-2");
    assertThat(r2.body().path("heldQty").asInt()).isZero();
    assertThat(r2.body().path("activeSources").asInt()).isZero();
    av = availability(sku);
    assertThat(av.path("onHand").asInt()).isEqualTo(12);
    assertThat(av.path("quarantined").asInt()).isEqualTo(2);
    assertThat(av.path("sellable").asInt()).isEqualTo(10);
    // 풀린 뒤 주기 작업은 다시 막지 않는다
    lotSaleHolds.sweep();
    assertThat(openQualityHeld(lotA)).isZero();
    // 모르는 LOT 은 404
    assertThat(lotSaleHold("place", "LOT-NOPE", "QIN-3").status()).isEqualTo(404);
  }

  /**
   * 지금 값 내보내기(0.55.0, 지시서 1011 C-3): 발행 전에도 지금 계산한 값을 주고, 취급 설정 행 유무(ON·OFF·NONE)를 나눈다. 아무것도 발행하지
   * 않는다.
   */
  @Test
  void currentAvailabilityExportComputesWithoutPublishing() {
    String on = newSku();
    String none = newSku();
    String off = newSku();
    projection(on, "AMBIENT");
    projection(none, "AMBIENT");
    projection(off, "AMBIENT");
    handlingOn(on);
    jdbc.update(
        "INSERT INTO center_sku_handling (center_id, sku, handling_enabled, changed_by, updated_at,"
            + " row_version) VALUES (?,?,false,'it',now(),1)",
        mfc,
        off);
    int before =
        jdbc.queryForObject(
            "SELECT COUNT(*) FROM outbox_event WHERE type = 'SkuAvailabilityChanged'",
            Integer.class);
    java.util.Map<String, JsonNode> rows = new java.util.HashMap<>();
    String after = null;
    while (true) {
      Res r =
          get(
              ORCH,
              "/internal/availability-current-exports?mfcId="
                  + mfc
                  + "&size=500"
                  + (after == null ? "" : "&after=" + after));
      assertThat(r.status()).as(r.body().toString()).isEqualTo(200);
      for (JsonNode it : r.body().path("items")) {
        rows.put(it.path("sku").asString(), it);
      }
      after = r.body().path("nextCursor").isNull() ? null : r.body().path("nextCursor").asString();
      if (after == null) {
        break;
      }
    }
    assertThat(rows.get(on).path("handlingRow").asString()).isEqualTo("ON");
    assertThat(rows.get(on).path("handlingEnabled").asBoolean()).isTrue();
    assertThat(rows.get(off).path("handlingRow").asString()).isEqualTo("OFF");
    assertThat(rows.get(none).path("handlingRow").asString()).isEqualTo("NONE");
    assertThat(rows.get(on).path("availableQty").asInt()).isZero(); // 재고 없음
    // 발행하지 않는다
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM outbox_event WHERE type = 'SkuAvailabilityChanged'",
                Integer.class))
        .isEqualTo(before);
  }
}
