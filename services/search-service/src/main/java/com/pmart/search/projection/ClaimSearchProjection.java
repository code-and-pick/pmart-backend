package com.pmart.search.projection;

import com.pmart.common.messaging.EventEnvelope;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * 클레임 사건 → 클레임 검색 문서(2026-12-01). 사건을 받으면 claim-service 내보내기에서 그 클레임의 <b>지금 값</b>을 다시 읽어 쓴다(상태 기계를
 * 검색에 다시 만들지 않음). 고객 범위는 주문 검색 문서에서 — 아직 없으면 PENDING_LINK 로 두고 {@link #relink} 가 나중에 잇는다. 실패는 예외로
 * 올린다(바인더가 재시도·DLQ). 로그에는 클레임 ID·종류·결과만.
 */
public class ClaimSearchProjection {

  private static final Logger log = LoggerFactory.getLogger(ClaimSearchProjection.class);
  static final int ATTEMPTS = 5;

  private final OrderSearchIndex claims;
  private final OrderSearchIndex orders;
  private final ClaimExportClient exports;
  private final ObjectMapper mapper;
  private final Clock clock;

  public ClaimSearchProjection(
      OrderSearchIndex claims,
      OrderSearchIndex orders,
      ClaimExportClient exports,
      ObjectMapper mapper,
      Clock clock) {
    this.claims = claims;
    this.orders = orders;
    this.exports = exports;
    this.mapper = mapper;
    this.clock = clock;
  }

  /** order.claim.v1 사건 한 건. 쓴 문서가 있으면 true. */
  public boolean handle(EventEnvelope e) {
    if (!ClaimSearchProjector.EVENTS.contains(e.eventType())) {
      return false;
    }
    String claimId = e.payload().path("claimId").asString(null);
    if (claimId == null || claimId.isBlank()) {
      return false;
    }
    boolean wrote = false;
    for (JsonNode it : exports.byIds(List.of(claimId)).path("items")) {
      wrote |= handleSnapshot(it);
    }
    log.debug("클레임 검색 투영 {} {} {}", claimId, e.eventType(), wrote);
    return wrote;
  }

  /** 내보내기 한 건(백필·사건 뒤 다시 읽기). 바꿨으면 true. */
  public boolean handleSnapshot(JsonNode item) {
    String id = item.path("claimId").asString(null);
    if (id == null || id.isBlank()) {
      return false;
    }
    claims.ensure();
    JsonNode order = orderOf(item.path("orderId").asString(""));
    for (int i = 0; i < ATTEMPTS; i++) {
      Optional<OrderSearchIndex.Current> cur = claims.get(id);
      ObjectNode next =
          ClaimSearchProjector.build(
              cur.map(OrderSearchIndex.Current::source).orElse(null),
              item,
              order,
              mapper,
              clock.instant());
      if (next == null) {
        return false;
      }
      if (claims.put(id, next, cur.orElse(null))) {
        return true;
      }
    }
    throw new IllegalStateException("클레임 검색 문서 충돌이 계속됨: " + id);
  }

  /**
   * 아직 주문과 이어지지 않은 클레임(PENDING_LINK)을 다시 잇는다 — 주문 사본이 클레임 사건보다 늦게 왔을 때. 클레임 문서 자체 값으로(내보내기를 다시 부르지
   * 않음). 이은 수.
   */
  public int relink(int limit) {
    claims.ensure();
    int n = 0;
    for (JsonNode doc :
        claims.search(Map.of("term", Map.of("visibility", "PENDING_LINK")), limit)) {
      JsonNode order = orderOf(doc.path("orderId").asString(""));
      if (order == null || !order.path("access").hasNonNull("customerId")) {
        continue;
      }
      String id = doc.path("claimId").asString();
      Optional<OrderSearchIndex.Current> cur = claims.get(id);
      if (cur.isEmpty()) {
        continue;
      }
      ObjectNode next =
          ClaimSearchProjector.build(cur.get().source(), doc, order, mapper, clock.instant());
      if (next != null && claims.put(id, next, cur.get())) {
        n++;
      }
    }
    if (n > 0) {
      log.info("클레임 검색 문서 {}건을 주문과 이음", n);
    }
    return n;
  }

  private @Nullable JsonNode orderOf(String orderId) {
    if (orderId.isEmpty()) {
      return null;
    }
    return orders.get(orderId).map(OrderSearchIndex.Current::source).orElse(null);
  }
}
