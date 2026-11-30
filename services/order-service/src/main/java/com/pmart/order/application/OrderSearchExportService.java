package com.pmart.order.application;

import com.pmart.order.infrastructure.DeliveryLinkStore;
import com.pmart.order.infrastructure.OrderStore;
import com.pmart.order.infrastructure.OrderStore.LineRow;
import com.pmart.order.infrastructure.OrderStore.OrderRow;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 검색 적재(백필)용 주문 내보내기(O-14, ADR-0103 단계 D-1, 2026-11-30). 한 쪽 = 한 읽기 트랜잭션(REPEATABLE READ —
 * 주문·행·숨김·배송 짝을 같은 시점으로). 업무 명령·이벤트 재발행 없음. 민감정보(배송지 사본·배송 메모·PG 거래번호·쇼핑 주소 ID)는 여기서 꺼내지 않는다 — 응답
 * 변환(InternalController)도 그 칸이 없다.
 */
@Service
public class OrderSearchExportService {

  /** 쪽 크기 상한(사용자 2026-11-30 — 기본 100·최대 500). 계약 검증이 먼저 막고, 여기는 한 번 더. */
  public static final int MAX_SIZE = 500;

  /** 내보내는 주문 하나. */
  public record Item(
      OrderRow order, List<LineRow> lines, @Nullable Instant hiddenAt, List<String> deliveryIds) {}

  /**
   * @param nextCursor 다음 쪽의 after(마지막 쪽이면 null)
   */
  public record Page(List<Item> items, @Nullable String nextCursor, Instant asOf) {}

  private final OrderStore orders;
  private final DeliveryLinkStore deliveries;
  private final Clock clock;

  public OrderSearchExportService(OrderStore orders, DeliveryLinkStore deliveries, Clock clock) {
    this.orders = orders;
    this.deliveries = deliveries;
    this.clock = clock;
  }

  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public Page page(@Nullable String after, int size) {
    if (size < 1 || size > MAX_SIZE) {
      throw new com.pmart.common.web.PmartException(
          "VALIDATION_FAILED",
          org.springframework.http.HttpStatus.BAD_REQUEST,
          "size 는 1~" + MAX_SIZE + " 입니다.",
          false,
          List.of());
    }
    Instant asOf = clock.instant();
    List<OrderRow> rows = orders.exportPage(after, size);
    List<Item> items = new ArrayList<>(rows.size());
    for (OrderRow o : rows) {
      items.add(
          new Item(
              o,
              orders.lines(o.orderId()),
              orders.hiddenAt(o.orderId()).orElse(null),
              deliveries.byOrder(o.orderId()).stream()
                  .map(DeliveryLinkStore.Link::deliveryId)
                  .toList()));
    }
    String next = rows.size() < size ? null : rows.get(rows.size() - 1).orderId();
    return new Page(items, next, asOf);
  }
}
