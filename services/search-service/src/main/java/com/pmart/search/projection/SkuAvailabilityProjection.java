package com.pmart.search.projection;

import com.pmart.common.messaging.EventEnvelope;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;

/**
 * SkuAvailabilityChanged(IV-11, mfc.inventory.v1)·내보내기 한 줄 → sku-availability 문서. 값은 원천 그대로 —
 * 판정(품절·LOW·불명)은 조회 쪽(상품 검색 단계 3)이 고객 앱과 같은 규칙으로 한다. 버전 비교는 ES 외부 버전. 로그에는 센터·SKU·버전만.
 */
public class SkuAvailabilityProjection {

  private static final Logger log = LoggerFactory.getLogger(SkuAvailabilityProjection.class);
  static final String EVENT = "SkuAvailabilityChanged";
  static final String CHECKPOINT = "SkuAvailabilityCheckpoint";

  /** 센터 확인 신호 문서의 sku 자리(상품 조회는 productId 로 거르므로 섞이지 않는다). */
  public static final String CHECKPOINT_SKU = "_checkpoint";

  private final CopyIndex index;
  private final Clock clock;

  public SkuAvailabilityProjection(CopyIndex index, Clock clock) {
    this.index = index;
    this.clock = clock;
  }

  /** 센터 → 마지막으로 받은 확인 신호 시각(관측 — 지시서 §7.3·§10.4). 서비스가 다시 뜨면 다음 신호(30초)부터 채워진다. */
  private final java.util.Map<String, java.time.Instant> lastCheckpoint =
      new java.util.concurrent.ConcurrentHashMap<>();

  private io.micrometer.core.instrument.@org.jspecify.annotations.Nullable MeterRegistry meters;

  /**
   * 지표 {@code pmart.search.availability.checkpoint.age}{mfcId}(초) — 마지막 확인 신호가 얼마나 지났나. 조회 쪽 허용
   * 지연(LAN 2분)을 넘으면 그 센터 판매 가능이 모두 UNKNOWN 이 되므로 경보 기준으로 쓴다.
   */
  void bindMeters(
      io.micrometer.core.instrument.@org.jspecify.annotations.Nullable MeterRegistry m) {
    this.meters = m;
  }

  private void registerGauge(String mfcId) {
    io.micrometer.core.instrument.MeterRegistry m = meters;
    if (m != null) {
      io.micrometer.core.instrument.Gauge.builder(
              "pmart.search.availability.checkpoint.age",
              lastCheckpoint,
              map -> {
                java.time.Instant last = map.get(mfcId);
                return last == null
                    ? Double.NaN
                    : java.time.Duration.between(last, clock.instant()).toMillis() / 1000.0;
              })
          .tag("mfcId", mfcId)
          .baseUnit("seconds")
          .description("센터 판매 가능 확인 신호(SkuAvailabilityCheckpoint)가 마지막으로 온 뒤 지난 시간")
          .register(m);
    }
  }

  /** 사건 하나. 다른 종류(같은 토픽의 재고 사건)는 무시. */
  public boolean handle(EventEnvelope e) {
    if (CHECKPOINT.equals(e.eventType())) {
      return checkpoint(e.payload());
    }
    if (!EVENT.equals(e.eventType())) {
      return false;
    }
    JsonNode p = e.payload();
    return write(p.path("mfcId").asString(""), p);
  }

  /**
   * 확인 신호(2026-11-30 최신성 — 지시서 §7.4): 센터마다 문서 하나 {@code {mfcId}:_checkpoint}, changedAt = 확인 시각,
   * version = 확인 시각 ms(ES 외부 버전 — 늦게 온 옛 신호는 덮지 않음). 조회 쪽이 허용 지연과 비교한다.
   */
  private boolean checkpoint(JsonNode p) {
    String mfcId = p.path("mfcId").asString("");
    String at = p.path("checkedAt").asString("");
    if (mfcId.isBlank() || at.isBlank()) {
      return false;
    }
    java.time.Instant checkedAt = java.time.Instant.parse(at);
    long version = checkedAt.toEpochMilli();
    boolean first = !lastCheckpoint.containsKey(mfcId);
    lastCheckpoint.merge(mfcId, checkedAt, (x, y) -> x.isAfter(y) ? x : y);
    if (first) {
      registerGauge(mfcId);
    }
    Map<String, Object> doc = new LinkedHashMap<>();
    doc.put("mfcId", mfcId);
    doc.put("sku", CHECKPOINT_SKU);
    doc.put("availableQty", p.path("skuCount").asInt(0)); // 확인한 SKU 수(문서 칸 재사용 — 기록용)
    doc.put("version", version);
    doc.put("changedAt", at);
    doc.put("indexedAt", clock.instant().toString());
    return index.put(mfcId + ":" + CHECKPOINT_SKU, version, doc);
  }

  /** 내보내기 한 줄(백필) — 사건과 같은 칸·버전. */
  public boolean handleExport(String mfcId, JsonNode item) {
    return write(mfcId, item);
  }

  private boolean write(String mfcId, JsonNode p) {
    String sku = p.path("sku").asString("");
    long version = p.path("version").asLong(-1);
    if (mfcId.isBlank() || sku.isBlank() || version < 0) {
      return false;
    }
    Map<String, Object> doc = new LinkedHashMap<>();
    doc.put("mfcId", mfcId);
    doc.put("sku", sku);
    doc.put("productId", p.path("productId").asString(null));
    doc.put("availableQty", p.path("availableQty").asInt(0));
    doc.put(
        "shippableAvailableQty",
        p.path("shippableAvailableQty").isNumber()
            ? p.path("shippableAvailableQty").asInt()
            : null);
    doc.put("handlingEnabled", p.path("handlingEnabled").asBoolean(false));
    doc.put("version", version);
    doc.put("changedAt", p.path("changedAt").asString(null));
    doc.put("indexedAt", clock.instant().toString());
    boolean wrote = index.put(mfcId + ":" + sku, version, doc);
    if (wrote) {
      log.debug("판매 가능 사본 {}:{} v{}", mfcId, sku, version);
    }
    return wrote;
  }
}
