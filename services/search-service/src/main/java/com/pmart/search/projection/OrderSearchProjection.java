package com.pmart.search.projection;

import com.pmart.common.messaging.EventEnvelope;
import java.time.Clock;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * 주문 이벤트 → 주문 검색 문서(ADR-0103 C1). 읽기 → {@link OrderSearchProjector} 적용 → 낙관적 잠금으로 쓰기, 그 사이 바뀌었으면
 * 다시. 실패는 예외로 올린다(바인더가 재시도·DLQ — 조용히 버리지 않는다). 개인 정보·주문 내용은 로그에 남기지 않는다(주문 ID·종류·결과만).
 */
public class OrderSearchProjection {

  private static final Logger log = LoggerFactory.getLogger(OrderSearchProjection.class);
  static final int ATTEMPTS = 5;

  private final OrderSearchIndex index;
  private final ObjectMapper mapper;
  private final Clock clock;

  public OrderSearchProjection(OrderSearchIndex index, ObjectMapper mapper, Clock clock) {
    this.index = index;
    this.mapper = mapper;
    this.clock = clock;
  }

  /**
   * 내보내기 한 건(백필, D-1)을 같은 방법으로 쓴다 — 읽기 → {@link OrderSearchProjector#applySnapshot} → 낙관적 잠금.
   *
   * @return 문서를 바꿨으면 true
   */
  public boolean handleSnapshot(tools.jackson.databind.JsonNode item) {
    String id = item.path("orderId").asString(null);
    if (id == null || id.isBlank()) {
      return false;
    }
    index.ensure();
    for (int i = 0; i < ATTEMPTS; i++) {
      Optional<OrderSearchIndex.Current> cur = index.get(id);
      ObjectNode next =
          OrderSearchProjector.applySnapshot(
              cur.map(OrderSearchIndex.Current::source).orElse(null),
              item,
              mapper,
              clock.instant());
      if (next == null) {
        return false;
      }
      if (index.put(id, next, cur.orElse(null))) {
        return true;
      }
    }
    throw new IllegalStateException("주문 검색 문서 충돌이 계속됨: " + id);
  }

  /**
   * @return 문서를 썼으면 true(무시·중복이면 false)
   */
  public boolean handle(EventEnvelope e) {
    String id = OrderSearchProjector.orderId(e);
    if (id == null || !OrderSearchProjector.EVENTS.contains(e.eventType())) {
      return false;
    }
    index.ensure();
    for (int i = 0; i < ATTEMPTS; i++) {
      Optional<OrderSearchIndex.Current> cur = index.get(id);
      ObjectNode next =
          OrderSearchProjector.apply(
              cur.map(OrderSearchIndex.Current::source).orElse(null), e, mapper, clock.instant());
      if (next == null) {
        return false;
      }
      if (index.put(id, next, cur.orElse(null))) {
        log.debug("주문 검색 투영 {} {} v{}", id, e.eventType(), e.aggregateVersion());
        return true;
      }
    }
    throw new IllegalStateException("주문 검색 문서 충돌이 계속됨: " + id + " — 다시 받는다");
  }
}
