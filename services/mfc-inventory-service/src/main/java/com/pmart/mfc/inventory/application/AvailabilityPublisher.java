package com.pmart.mfc.inventory.application;

import com.pmart.common.messaging.EventEnvelope;
import com.pmart.common.messaging.EventEnvelopeCodec;
import com.pmart.common.messaging.EventPublisher;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 센터×SKU 판매 가능 수량 발행(IV-11, 2026-11-30 — 상품 검색 ES First, 사용자 "PC 3한테 요청하지말고 너가 바로 해"·"추천대로").
 *
 * <p>주기 {@code pmart.inventory.availability-publish-interval}(값이 없으면 발행 안 함 — LAN 30초)마다 센터별로 전
 * SKU(sku_projection)의 판매 가능을 <b>{@link StockQueryService#availability} 와 같은 계산</b>(GET
 * /internal/availability, 기준일 오늘 Asia/Seoul)으로 구해 마지막으로 낸 값(sku_availability_publication)과 다를 때만 그
 * SKU 의 버전을 올려 {@code SkuAvailabilityChanged} 를 outbox 에 쓴다(같은 트랜잭션). 재고가 바뀌는 길마다 사건을 붙이지 않는다 — 날짜가
 * 바뀌어 소비기한으로 출하 가능이 줄어드는 것도 같은 방법으로 잡힌다. 지연은 최대 한 주기. 여러 인스턴스는 센터 advisory lock.
 */
@Component
public class AvailabilityPublisher {

  private static final Logger log = LoggerFactory.getLogger(AvailabilityPublisher.class);
  static final int CHUNK = 500;

  /** 한 센터 한 번의 결과. */
  public record Published(String mfcId, int checked, int changed) {}

  private final JdbcTemplate jdbc;
  private final TransactionTemplate tx;
  private final StockQueryService queries;
  private final EventPublisher events;
  private final EventEnvelopeCodec codec;
  private final Clock clock;
  private final String interval;

  public AvailabilityPublisher(
      JdbcTemplate jdbc,
      PlatformTransactionManager txm,
      StockQueryService queries,
      EventPublisher events,
      EventEnvelopeCodec codec,
      Clock clock,
      @Value("${pmart.inventory.availability-publish-interval:}") String interval) {
    this.jdbc = jdbc;
    this.tx = new TransactionTemplate(txm);
    this.queries = queries;
    this.events = events;
    this.codec = codec;
    this.clock = clock;
    this.interval = interval == null ? "" : interval.trim();
  }

  @Scheduled(
      fixedDelayString = "${pmart.inventory.availability-publish-interval:PT30S}",
      initialDelayString = "${pmart.inventory.availability-publish-initial-delay:PT1M}")
  void scheduled() {
    if (interval.isEmpty()) {
      return; // 설정 없음 — 발행 안 함
    }
    for (String mfcId : centers()) {
      try {
        publish(mfcId);
      } catch (RuntimeException e) {
        log.warn("판매 가능 발행 실패 {}(다음 주기에 다시): {}", mfcId, e.toString());
      }
    }
  }

  /** 취급 기록이나 재고가 있는 센터. */
  List<String> centers() {
    return jdbc.queryForList(
        "SELECT center_id FROM center_sku_handling UNION SELECT mfc_id FROM stock_balance ORDER BY 1",
        String.class);
  }

  record Row(
      @Nullable String productId,
      int available,
      @Nullable Integer shippable,
      boolean handling,
      long version) {
    boolean sameValue(Row o) {
      return available == o.available
          && Objects.equals(shippable, o.shippable)
          && handling == o.handling;
    }
  }

  /** 지금 값 한 줄(C-3) — handlingRow: ON·OFF·NONE(설정 행 없음). */
  public record CurrentRow(
      String sku,
      @Nullable String productId,
      int availableQty,
      @Nullable Integer shippableAvailableQty,
      boolean handlingEnabled,
      String handlingRow) {}

  /**
   * 지금 값 내보내기(지시서 1011 §4.2 C-3, 0.55.0) — 발행기와 같은 계산을 지금 하되 쓰거나 발행하지 않는다. sku_projection 의 SKU 를 키
   * 커서(after 다음부터)로 size 개.
   */
  public List<CurrentRow> current(String mfcId, @Nullable String after, int size) {
    Map<String, @Nullable String> products = new LinkedHashMap<>();
    jdbc.query(
        "SELECT sku, product_id FROM sku_projection WHERE (CAST(? AS varchar) IS NULL OR sku > CAST(? AS varchar))"
            + " ORDER BY sku LIMIT ?",
        rs -> {
          products.put(rs.getString("sku"), rs.getString("product_id"));
        },
        after,
        after,
        size);
    if (products.isEmpty()) {
      return List.of();
    }
    List<String> skus = new ArrayList<>(products.keySet());
    Map<String, Boolean> rows = new HashMap<>();
    jdbc.query(
        "SELECT sku, handling_enabled FROM center_sku_handling WHERE center_id = ? AND sku = ANY(?)",
        rs -> {
          rows.put(rs.getString("sku"), rs.getBoolean("handling_enabled"));
        },
        mfcId,
        skus.toArray(new String[0]));
    List<CurrentRow> out = new ArrayList<>();
    for (StockQueryService.AvailabilityView v : queries.availability(mfcId, skus)) {
      Boolean row = rows.get(v.sku());
      out.add(
          new CurrentRow(
              v.sku(),
              products.get(v.sku()),
              v.balance().available(),
              v.shippableAvailable(),
              v.handlingEnabled(),
              row == null ? "NONE" : row ? "ON" : "OFF"));
    }
    out.sort(java.util.Comparator.comparing(CurrentRow::sku));
    return out;
  }

  /** 한 센터: 다시 계산해 다른 것만 새 버전·사건. */
  public Published publish(String mfcId) {
    Published p =
        tx.execute(
            s -> {
              jdbc.queryForList(
                  "SELECT pg_advisory_xact_lock(hashtext(?))", "availability:" + mfcId);
              Instant at = clock.instant();
              Map<String, @Nullable String> products = new LinkedHashMap<>();
              jdbc.query(
                  "SELECT sku, product_id FROM sku_projection ORDER BY sku",
                  rs -> {
                    products.put(rs.getString("sku"), rs.getString("product_id"));
                  });
              Map<String, Row> prev = new HashMap<>();
              jdbc.query(
                  "SELECT sku, product_id, available_qty, shippable_available_qty, handling_enabled,"
                      + " version FROM sku_availability_publication WHERE mfc_id = ?",
                  rs -> {
                    // null 여부는 그 칸을 읽은 바로 뒤에(2026-12-01 지시서 v2 §2.2 — 전에는 다른 칸을 읽은 뒤 wasNull 을 봐서
                    // null 이 0 으로
                    // 읽혀 판정 불가 SKU 를 주기마다 다시 발행할 수 있었다)
                    int sh = rs.getInt("shippable_available_qty");
                    Integer shippable = rs.wasNull() ? null : sh;
                    prev.put(
                        rs.getString("sku"),
                        new Row(
                            rs.getString("product_id"),
                            rs.getInt("available_qty"),
                            shippable,
                            rs.getBoolean("handling_enabled"),
                            rs.getLong("version")));
                  },
                  mfcId);
              List<String> skus = new ArrayList<>(products.keySet());
              int changed = 0;
              for (int i = 0; i < skus.size(); i += CHUNK) {
                for (StockQueryService.AvailabilityView v :
                    queries.availability(
                        mfcId, skus.subList(i, Math.min(skus.size(), i + CHUNK)))) {
                  Row old = prev.get(v.sku());
                  Row now =
                      new Row(
                          products.get(v.sku()),
                          v.balance().available(),
                          v.shippableAvailable(),
                          v.handlingEnabled(),
                          old == null ? 1 : old.version() + 1);
                  if (old != null && old.sameValue(now)) {
                    continue;
                  }
                  write(mfcId, v.sku(), now, at);
                  changed++;
                }
              }
              checkpoint(mfcId, skus.size(), changed, at);
              return new Published(mfcId, skus.size(), changed);
            });
    if (p == null) {
      throw new IllegalStateException("availability publish returned nothing");
    }
    if (p.changed() > 0) {
      log.info("판매 가능 발행 {} — {}개 중 바뀐 {}개", p.mfcId(), p.checked(), p.changed());
    }
    return p;
  }

  private void write(String mfcId, String sku, Row r, Instant at) {
    jdbc.update(
        "INSERT INTO sku_availability_publication (mfc_id, sku, product_id, available_qty,"
            + " shippable_available_qty, handling_enabled, version, changed_at) VALUES"
            + " (?,?,?,?,?,?,?,?) ON CONFLICT (mfc_id, sku) DO UPDATE SET product_id ="
            + " EXCLUDED.product_id, available_qty = EXCLUDED.available_qty, shippable_available_qty"
            + " = EXCLUDED.shippable_available_qty, handling_enabled = EXCLUDED.handling_enabled,"
            + " version = EXCLUDED.version, changed_at = EXCLUDED.changed_at",
        mfcId,
        sku,
        r.productId(),
        r.available(),
        r.shippable(),
        r.handling(),
        r.version(),
        Timestamp.from(at));
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("mfcId", mfcId);
    payload.put("sku", sku);
    payload.put("productId", r.productId());
    payload.put("availableQty", Math.max(0, r.available()));
    payload.put("shippableAvailableQty", r.shippable());
    payload.put("handlingEnabled", r.handling());
    payload.put("version", r.version());
    payload.put("changedAt", at.toString());
    events.publish(
        codec.create(
            events.sourceSystem(),
            "SkuAvailabilityChanged",
            1,
            "SkuAvailability",
            mfcId + ":" + sku,
            r.version(),
            new EventEnvelope.Actor(EventEnvelope.ActorType.SYSTEM, events.sourceSystem()),
            EventEnvelope.EventSource.REAL,
            payload),
        HandoverPostingService.TOPIC);
  }

  /**
   * 확인 신호(2026-11-30 — 상품 검색 최신성, 지시서 §7.4): 값이 바뀌지 않아도 주기마다 센터 하나에 하나. 받는 쪽은 마지막 확인 시각이 허용 지연(LAN
   * 2분)을 넘으면 판매 가능을 모름으로 본다 — 조용한 것과 멈춘 것을 구분한다. 버전 = 확인 시각 ms(센터마다 늘어남).
   */
  private void checkpoint(String mfcId, int skuCount, int changed, Instant at) {
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("mfcId", mfcId);
    payload.put("checkedAt", at.toString());
    payload.put("skuCount", skuCount);
    payload.put("changedCount", changed);
    events.publish(
        codec.create(
            events.sourceSystem(),
            "SkuAvailabilityCheckpoint",
            1,
            "SkuAvailabilityCheckpoint",
            mfcId,
            at.toEpochMilli(),
            new EventEnvelope.Actor(EventEnvelope.ActorType.SYSTEM, events.sourceSystem()),
            EventEnvelope.EventSource.REAL,
            payload),
        HandoverPostingService.TOPIC);
  }

  /** 내보내기(백필) — 마지막으로 낸 값 그대로. */
  public record Exported(
      String sku,
      @Nullable String productId,
      int availableQty,
      @Nullable Integer shippableAvailableQty,
      boolean handlingEnabled,
      long version,
      Instant changedAt) {}

  public List<Exported> export(String mfcId, @Nullable String after, int size) {
    String sql =
        "SELECT sku, product_id, available_qty, shippable_available_qty, handling_enabled, version,"
            + " changed_at FROM sku_availability_publication WHERE mfc_id = ?"
            + (after == null || after.isBlank() ? "" : " AND sku > ?")
            + " ORDER BY sku LIMIT ?";
    Object[] args =
        after == null || after.isBlank()
            ? new Object[] {mfcId, size}
            : new Object[] {mfcId, after, size};
    return jdbc.query(
        sql,
        (rs, i) -> {
          int sh = rs.getInt("shippable_available_qty");
          Integer shippable = rs.wasNull() ? null : sh;
          return new Exported(
              rs.getString("sku"),
              rs.getString("product_id"),
              Math.max(0, rs.getInt("available_qty")),
              shippable,
              rs.getBoolean("handling_enabled"),
              rs.getLong("version"),
              rs.getTimestamp("changed_at").toInstant());
        },
        args);
  }
}
