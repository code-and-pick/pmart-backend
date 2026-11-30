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

  private final CopyIndex index;
  private final Clock clock;

  public SkuAvailabilityProjection(CopyIndex index, Clock clock) {
    this.index = index;
    this.clock = clock;
  }

  /** 사건 하나. 다른 종류(같은 토픽의 재고 사건)는 무시. */
  public boolean handle(EventEnvelope e) {
    if (!EVENT.equals(e.eventType())) {
      return false;
    }
    JsonNode p = e.payload();
    return write(p.path("mfcId").asString(""), p);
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
