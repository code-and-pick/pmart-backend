package com.pmart.order.application;

import com.pmart.common.messaging.EventEnvelope;
import com.pmart.common.messaging.EventEnvelopeCodec;
import com.pmart.common.messaging.EventPublisher;
import com.pmart.common.messaging.RequestIdempotency;
import com.pmart.common.messaging.RequestIdempotency.RequestKey;
import com.pmart.common.security.PmartPrincipal;
import com.pmart.common.web.CommandResponse;
import com.pmart.common.web.CommandStatus;
import com.pmart.common.web.ErrorCode;
import com.pmart.common.web.PmartException;
import com.pmart.order.domain.OrderHistoryRules;
import com.pmart.order.domain.OrderRules;
import com.pmart.order.domain.ShippingAddress;
import com.pmart.order.infrastructure.DraftStore;
import com.pmart.order.infrastructure.DraftStore.DraftRow;
import com.pmart.order.infrastructure.OrderStore;
import com.pmart.order.infrastructure.OrderStore.LineRow;
import com.pmart.order.infrastructure.OrderStore.OrderRow;
import com.pmart.order.infrastructure.Upstreams;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/**
 * 주문 확정(S1 g~j 의 order 단계)·주문 조회. orchestration 이 PG 승인 대사 일치와 재고·여력·슬롯 확정을 마친 뒤 부른다 — 이 서비스는 결제·자원
 * 성공을 다시 판정하지 않고, 초안의 동결 금액과 승인 금액이 같은지만 확인해 초안 스냅샷을 주문으로 옮긴다.
 *
 * <ul>
 *   <li>주문 저장·초안 닫기·{@code OrderConfirmed}(Outbox, 토픽 order.order.v1)는 한 로컬 트랜잭션.
 *   <li>같은 키는 저장 결과 재생. 이미 확정된 주문은 다른 키로 와도 200(사건을 다시 내지 않는다).
 *   <li>승인 금액 ≠ 초안 총액 → 422 AMOUNT_MISMATCH(확정 차단, 사가가 대사 대상으로 넘긴다). 주문 ID 를 가진 초안이 없으면 404.
 *   <li>같은 초안이 이미 다른 주문 ID 로 확정됐으면 409 INVALID_STATE.
 * </ul>
 */
@Service
public class OrderService {

  public static final String TOPIC = "order.order.v1";

  private static final Logger log = LoggerFactory.getLogger(OrderService.class);

  /** orchestration 이 보낸 확정 근거(PG 승인·자원 참조). */
  public record Confirmation(
      String paymentAttemptId,
      String pgTransactionId,
      long approvedAmount,
      String reservationId,
      @Nullable String capacityHoldId,
      @Nullable String slotHoldId) {}

  /** shipping: 주문 당시 배송지 사본(BR-37) — 본인 조회만 채운다(내부 조회는 null). */
  /**
   * images = productId → 지금 대표 사진(BR-71 0.19.0, 없으면 빠짐), coupon = 주문서 견적의 쿠폰(쓰지 않았으면 null — 0.19.0
   * 이름 포함).
   */
  public record OrderView(
      OrderRow order,
      List<LineRow> lines,
      @Nullable ShippingAddress shipping,
      Map<String, String> images,
      DraftService.@Nullable CouponChoice coupon) {

    public OrderView(OrderRow order, List<LineRow> lines, @Nullable ShippingAddress shipping) {
      this(order, lines, shipping, Map.of(), null);
    }
  }

  /** lines = 주문 ID → 앞 주문행(최대 {@link OrderHistoryRules#PREVIEW_LINES}개, BR-68 0.17.0). */
  public record Page(
      List<OrderStore.Summary> items,
      Map<String, List<OrderStore.PreviewLine>> lines,
      @Nullable String nextCursor,
      int size,
      Map<String, String> images) {}

  private final DraftStore drafts;
  private final OrderStore orders;
  private final Upstreams upstreams;
  private final RequestIdempotency idempotency;
  private final EventPublisher events;
  private final EventEnvelopeCodec codec;
  private final ObjectMapper mapper;
  private final Clock clock;

  private final CenterNames centerNames;

  public OrderService(
      DraftStore drafts,
      OrderStore orders,
      Upstreams upstreams,
      RequestIdempotency idempotency,
      EventPublisher events,
      EventEnvelopeCodec codec,
      ObjectMapper mapper,
      Clock clock,
      CenterNames centerNames) {
    this.centerNames = centerNames;
    this.drafts = drafts;
    this.orders = orders;
    this.upstreams = upstreams;
    this.idempotency = idempotency;
    this.events = events;
    this.codec = codec;
    this.mapper = mapper;
    this.clock = clock;
  }

  // ---------- 주문 확정 ----------

  public CommandResponse confirm(
      String orderId,
      String requestId,
      String sourceSystem,
      Confirmation c,
      @Nullable Integer expectedVersion) {
    Map<String, Object> request = new LinkedHashMap<>();
    request.put("orderId", orderId);
    request.put("confirmation", c);
    // 결제 확정 단계 전에 만든 초안은 SKU 구성 수(unitsPerSku)가 없다 — 트랜잭션 밖에서 product 로 먼저 채운다
    Map<String, Integer> unitsPerSku = legacyUnits(orderId);
    return idempotency
        .execute(
            new RequestKey(sourceSystem, requestId, "confirmOrder", actor()),
            request,
            CommandResponse.class,
            () -> {
              Instant now = clock.instant();
              DraftRow row =
                  drafts
                      .lockByOrderId(orderId)
                      .orElseThrow(() -> PmartException.notFound("ORDER_NOT_FOUND", "주문이 없습니다."));
              OrderRow existing = orders.order(orderId).orElse(null);
              if (existing != null) {
                // 이미 확정 — 다른 키의 재요청도 같은 결과(사건은 한 번만)
                return applied(requestId, orderId, existing.version(), now);
              }
              if (orders.byDraft(row.draftId()).isPresent()) {
                throw PmartException.invalidState("이 주문서는 이미 다른 주문으로 확정됐습니다.");
              }
              if (expectedVersion != null && expectedVersion != row.version()) {
                throw PmartException.versionConflict("주문서가 이미 바뀌었습니다.");
              }
              DraftService.Snapshot s =
                  mapper.readValue(row.snapshot(), DraftService.Snapshot.class);
              if (!OrderRules.amountMatches(c.approvedAmount(), s.quote().totalAmount())) {
                log.warn(
                    "주문 {} 승인 금액 {} ≠ 동결 총액 {} — 확정 차단",
                    orderId,
                    c.approvedAmount(),
                    s.quote().totalAmount());
                throw new PmartException(
                    "AMOUNT_MISMATCH",
                    HttpStatus.UNPROCESSABLE_CONTENT,
                    "승인 금액이 주문 금액과 다릅니다. 확정하지 않습니다(대사 대상).",
                    false,
                    List.of());
              }
              List<LineRow> lines = lines(orderId, s, unitsPerSku);
              // 화면용 주문번호는 저장 때 정해진다(V14)
              OrderRow order = orders.insert(order(row, s, orderId, c, now), lines);
              if (s.delivery().shippingAddress() != null) {
                orders.insertShipping(orderId, s.delivery().shippingAddress());
              }
              drafts.confirmed(row.draftId());
              publish(order, lines, row.sagaId());
              log.info(
                  "주문 확정 {} 초안 {} 총액 {} 첫 구매 {}",
                  orderId,
                  row.draftId(),
                  order.totalAmount(),
                  order.firstPurchaseApplied());
              return applied(requestId, orderId, order.version(), now);
            })
        .value();
  }

  // ---------- 주문행 수량 변경 (출고 전 취소, 2026-10-31) ----------

  /** 수량 변경 명령(계약 ApplyLineQuantityChangeRequest). */
  public record QuantityChange(
      String reason,
      @Nullable String sourceRef,
      @Nullable String claimId,
      List<OrderRules.Change> changes,
      @Nullable String cancelReason) {

    public QuantityChange(
        String reason,
        @Nullable String sourceRef,
        @Nullable String claimId,
        List<OrderRules.Change> changes) {
      this(reason, sourceRef, claimId, changes, null);
    }
  }

  public static final String CANCEL_BEFORE_SHIP = "CANCEL_BEFORE_SHIP";

  /**
   * 출고 전 취소 반영. 주문 행 잠금 → 행별 미이행 −q·출고 전 취소 +q → 전부 0 이면 CANCELLED → 행마다 OrderLineQuantityChanged,
   * 주문에 OrderCancelled(같은 트랜잭션, Outbox). 같은 키는 저장 결과 재생. 수량 초과·없는 행은 409 INVALID_STATE(바꾸지 않음).
   */
  public CommandResponse changeQuantities(
      String orderId,
      String requestId,
      String sourceSystem,
      QuantityChange in,
      @Nullable Integer expectedVersion) {
    if (RESHIPMENT.equals(in.reason())) {
      return reship(orderId, requestId, sourceSystem, in, expectedVersion);
    }
    // SHORTAGE(결품 — 품절 상품만 취소, ADR-0045)는 출고 전 취소와 같은 수량 규칙(미이행 −q, 출고 전 취소 +q)
    if (!CANCEL_BEFORE_SHIP.equals(in.reason()) && !"SHORTAGE".equals(in.reason())) {
      throw new PmartException(
          "UNSUPPORTED_ACTION",
          HttpStatus.UNPROCESSABLE_CONTENT,
          "지금은 출고 전 취소(CANCEL_BEFORE_SHIP)·결품(SHORTAGE)·오배송 재발송(RESHIPMENT)만 반영합니다: " + in.reason(),
          false,
          List.of());
    }
    Map<String, Object> request = new LinkedHashMap<>();
    request.put("orderId", orderId);
    request.put("change", in);
    return idempotency
        .execute(
            new RequestKey(sourceSystem, requestId, "applyLineQuantityChange", actor()),
            request,
            CommandResponse.class,
            () -> {
              Instant now = clock.instant();
              OrderRow o =
                  orders
                      .lock(orderId)
                      .orElseThrow(() -> PmartException.notFound("ORDER_NOT_FOUND", "주문이 없습니다."));
              if (expectedVersion != null && expectedVersion != o.version()) {
                throw PmartException.versionConflict("주문이 이미 바뀌었습니다.");
              }
              if ("CANCELLED".equals(o.status())) {
                throw PmartException.invalidState("이미 취소된 주문입니다.");
              }
              List<LineRow> rows = orders.lines(orderId);
              List<OrderRules.LineQty> before = rows.stream().map(OrderService::qty).toList();
              List<OrderRules.LineQty> after;
              try {
                after = OrderRules.cancelBeforeShip(before, in.changes());
              } catch (IllegalArgumentException e) {
                throw PmartException.invalidState(e.getMessage());
              }
              boolean full = OrderRules.fullyCancelled(after);
              int version = o.version() + 1;
              for (int i = 0; i < after.size(); i++) {
                OrderRules.LineQty b = before.get(i);
                OrderRules.LineQty a = after.get(i);
                if (a.equals(b)) {
                  continue;
                }
                orders.updateLineQuantities(
                    a.orderLineId(), a.unfulfilledQty(), a.cancelledBeforeShipQty());
                publishLineChanged(o, rows.get(i), a, in, full, version, now);
              }
              // 일부 인계 뒤 남은 미이행을 취소하면 진행 상태가 앞으로 간다(O-1: 남은 게 모두 인계됨 → IN_DELIVERY, 모두 전달됨 →
              // COMPLETED)
              List<OrderRules.Progress> progress = new ArrayList<>();
              for (int i = 0; i < after.size(); i++) {
                OrderRules.LineQty a = after.get(i);
                progress.add(
                    new OrderRules.Progress(
                        a.orderLineId(),
                        a.originalQty(),
                        a.unfulfilledQty(),
                        a.handedOverQty(),
                        a.cancelledBeforeShipQty(),
                        rows.get(i).deliveredQty(),
                        rows.get(i).reshippedQty()));
              }
              String status = full ? "CANCELLED" : OrderRules.progressStatus(o.status(), progress);
              changeStatus(orderId, o.status(), status, version, now);
              publishCancelled(o, in, full, version, now);
              if ("COMPLETED".equals(status) && !"COMPLETED".equals(o.status())) {
                publishCompleted(orderId, version, now);
              }
              log.info(
                  "주문 {} 출고 전 취소 반영 {}행 → {} (근거 {})",
                  orderId,
                  in.changes().size(),
                  status,
                  in.sourceRef());
              return applied(requestId, orderId, version, now);
            })
        .value();
  }

  public static final String RESHIPMENT = "RESHIPMENT";

  /**
   * 오배송 재발송(2026-11-16 — ADR-0052 결정 4·5, orchestration 재발송 사가): 행마다 미이행 +q·재발송 +q(보낼 수량이 늘어난다) →
   * 행마다 OrderLineQuantityChanged(reason RESHIPMENT, sourceRef = 오배송 확인 사건). 상태는 그대로(뒤로 가지 않음). 한도
   * 넘음·없는 행은 409. 같은 키는 재생. 재발송한 수량 중 재고가 없는 품목은 이어서 SHORTAGE 로 취소·환불한다(같은 수량을 재발송과 환불로 겹치지 않게).
   */
  private CommandResponse reship(
      String orderId,
      String requestId,
      String sourceSystem,
      QuantityChange in,
      @Nullable Integer expectedVersion) {
    Map<String, Object> request = new LinkedHashMap<>();
    request.put("orderId", orderId);
    request.put("change", in);
    return idempotency
        .execute(
            new RequestKey(sourceSystem, requestId, "applyLineQuantityChange", actor()),
            request,
            CommandResponse.class,
            () -> {
              Instant now = clock.instant();
              OrderRow o =
                  orders
                      .lock(orderId)
                      .orElseThrow(() -> PmartException.notFound("ORDER_NOT_FOUND", "주문이 없습니다."));
              if (expectedVersion != null && expectedVersion != o.version()) {
                throw PmartException.versionConflict("주문이 이미 바뀌었습니다.");
              }
              if ("CANCELLED".equals(o.status())) {
                throw PmartException.invalidState("이미 취소된 주문입니다.");
              }
              List<LineRow> rows = orders.lines(orderId);
              List<OrderRules.Progress> before =
                  rows.stream().map(OrderService::progressOf).toList();
              List<OrderRules.Progress> after;
              try {
                after =
                    OrderRules.reship(
                        before, in.changes(), OrderRules.isFailureReshipment(in.sourceRef()));
              } catch (IllegalArgumentException e) {
                throw PmartException.invalidState(e.getMessage());
              }
              int version = o.version() + 1;
              for (int i = 0; i < after.size(); i++) {
                OrderRules.Progress a = after.get(i);
                if (a.equals(before.get(i))) {
                  continue;
                }
                orders.updateLineReshipped(a.orderLineId(), a.unfulfilledQty(), a.reshippedQty());
                Map<String, Object> p = new LinkedHashMap<>();
                p.put("orderId", orderId);
                p.put("orderLineId", a.orderLineId());
                p.put("sku", rows.get(i).sku());
                p.put("originalQty", a.originalQty());
                p.put("unfulfilledQty", a.unfulfilledQty());
                p.put("handedOverQty", a.handedOverQty());
                p.put("cancelledBeforeShipQty", a.cancelledBeforeShipQty());
                p.put("reshippedQty", a.reshippedQty());
                p.put("reason", RESHIPMENT);
                if (in.sourceRef() != null) {
                  p.put("sourceRef", in.sourceRef());
                }
                p.put("version", version);
                p.put("changedAt", now.toString());
                publishOrderEvent("OrderLineQuantityChanged", orderId, version, p);
              }
              orders.updateStatus(orderId, o.status(), version);
              log.info(
                  "주문 {} 오배송 재발송 반영 {}행 (근거 {})", orderId, in.changes().size(), in.sourceRef());
              return applied(requestId, orderId, version, now);
            })
        .value();
  }

  /**
   * MFC 준비 시작(PreparationStarted, mfc.fulfillment.v1 — D6-1 첫 PICK 시작) 반영: CONFIRMED →
   * PREPARING(+버전), 같은 트랜잭션에서 OrderPreparationStarted. 이후 고객 자율 취소는 받지 않는다(claim 심사가 CONFIRMED 만,
   * cancel-vs-handover §1). 이미 준비 중·취소된 주문은 그대로. inbox 트랜잭션 안에서 호출된다.
   */
  public void preparationStarted(com.pmart.common.messaging.EventEnvelope e) {
    var p = e.payload();
    String orderId = p.path("orderId").asString("");
    OrderRow o = orders.lock(orderId).orElse(null);
    if (o == null) {
      log.warn("준비 시작 사건의 주문이 없습니다: {}", orderId);
      return;
    }
    if (!"CONFIRMED".equals(o.status())) {
      log.info("주문 {} 준비 시작 — 이미 {} 라 상태를 바꾸지 않음", orderId, o.status());
      return;
    }
    int version = o.version() + 1;
    changeStatus(orderId, o.status(), "PREPARING", version, clock.instant());
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("orderId", orderId);
    payload.put("orderVersion", version);
    if (p.hasNonNull("fulfillmentId")) {
      payload.put("fulfillmentId", p.get("fulfillmentId").asString());
    }
    payload.put("startedAt", p.path("startedAt").asString(clock.instant().toString()));
    publishOrderEvent("OrderPreparationStarted", orderId, version, payload);
    log.info("주문 {} 준비 시작 → PREPARING", orderId);
  }

  // ---------- 이행 진행: 포장 인계·전달 완료 (O-1, 2026-11-16) ----------

  static final String HANDOVER = "HANDOVER";
  static final String DELIVERY = "DELIVERY";

  /**
   * MFC 포장 인계(PackageHandedOver, mfc.fulfillment.v1) 반영: 같은 handoverId 는 한 번 → 행마다 미이행 −q·인계 +q →
   * 진행 상태(PARTIALLY_HANDED_OVER·IN_DELIVERY, 전달이 먼저 왔으면 그 상태 유지) +버전 → 행마다
   * OrderLineQuantityChanged(reason HANDOVER). 수량이 맞지 않으면(미이행 초과·없는 행) 반영하지 않고 MISMATCH 로 남긴다(실물
   * 사실은 버리지 않고 대사). inbox 트랜잭션 안.
   */
  public void packageHandedOver(com.pmart.common.messaging.EventEnvelope e) {
    var p = e.payload();
    String orderId = p.path("orderId").asString("");
    String handoverId = p.path("handoverId").asString("");
    if (orderId.isBlank() || handoverId.isBlank()) {
      log.warn("포장 인계 사건 {} 에 주문·인계 ID 가 없어 무시", e.eventId());
      return;
    }
    progress(
        e,
        HANDOVER,
        handoverId,
        orderId,
        text(p, "deliveryId"),
        instant(p.path("handedAt").asString(null)),
        changes(p.path("lines")));
  }

  /**
   * 배송 전달 완료(DeliveryCompleted, delivery.delivery.v1) 반영: 같은 deliveryId 는 한 번 → 행마다 전달 +q(인계보다 먼저
   * 와도 받는다) → 진행 상태 +버전 → 다 전달됐으면 OrderCompleted, 아니면 OrderPartiallyDelivered. 수량이 맞지 않으면 MISMATCH.
   * inbox 트랜잭션 안.
   */
  public void deliveryCompleted(com.pmart.common.messaging.EventEnvelope e) {
    var p = e.payload();
    String orderId = p.path("orderId").asString("");
    String deliveryId = p.path("deliveryId").asString("");
    if (orderId.isBlank() || deliveryId.isBlank()) {
      log.warn("전달 완료 사건 {} 에 주문·배송 ID 가 없어 무시", e.eventId());
      return;
    }
    if ("MISDELIVERY_REDELIVERY".equals(p.path("purpose").asString(""))) {
      // 오배송 다시 배송(ADR-0065) — 같은 상품을 옮긴 것이라 전달 수량은 이미 세었다
      log.info("주문 {} 오배송 다시 배송 {} 완료 — 수량은 그대로", orderId, deliveryId);
      return;
    }
    progress(
        e,
        DELIVERY,
        deliveryId,
        orderId,
        deliveryId,
        instant(p.path("deliveredAt").asString(null)),
        changes(p.path("lines")));
  }

  private void progress(
      com.pmart.common.messaging.EventEnvelope e,
      String kind,
      String sourceRef,
      String orderId,
      @Nullable String deliveryId,
      Instant occurredAt,
      List<OrderRules.Change> changes) {
    Instant now = clock.instant();
    OrderRow o = orders.lock(orderId).orElse(null);
    if (o == null) {
      log.warn("{} 사건 {} 의 주문이 없습니다: {}", kind, sourceRef, orderId);
      return;
    }
    List<LineRow> rows = orders.lines(orderId);
    List<OrderRules.Progress> before = rows.stream().map(OrderService::progressOf).toList();
    List<OrderRules.Progress> after;
    try {
      after =
          HANDOVER.equals(kind)
              ? OrderRules.handOver(before, changes)
              : OrderRules.deliver(before, changes);
    } catch (IllegalArgumentException ex) {
      if (orders.recordFact(
          kind,
          sourceRef,
          orderId,
          deliveryId,
          String.valueOf(e.eventId()),
          "MISMATCH",
          truncate(ex.getMessage()),
          occurredAt,
          now)) {
        log.warn(
            "주문 {} {} {} 수량 불일치 — 반영하지 않고 대사로 남김: {}", orderId, kind, sourceRef, ex.getMessage());
      }
      return;
    }
    if (!orders.recordFact(
        kind,
        sourceRef,
        orderId,
        deliveryId,
        String.valueOf(e.eventId()),
        "APPLIED",
        null,
        occurredAt,
        now)) {
      log.info("주문 {} {} {} 는 이미 반영됨", orderId, kind, sourceRef);
      return;
    }
    if ("CANCELLED".equals(o.status())) {
      // 취소 뒤 도착한 실물 사실 — 수량은 남기되 상태는 바꾸지 않는다(취소·인계 경합은 cancel-vs-handover 가 판정)
      log.warn("주문 {} 은 CANCELLED 인데 {} {} 가 왔습니다 — 수량만 반영", orderId, kind, sourceRef);
    }
    int version = o.version() + 1;
    for (int i = 0; i < after.size(); i++) {
      OrderRules.Progress a = after.get(i);
      if (a.equals(before.get(i))) {
        continue;
      }
      orders.updateLineProgress(
          a.orderLineId(), a.unfulfilledQty(), a.handedOverQty(), a.deliveredQty());
      if (HANDOVER.equals(kind)) {
        publishHandoverLine(o, rows.get(i), a, sourceRef, version, now);
      }
    }
    String status = OrderRules.progressStatus(o.status(), after);
    changeStatus(orderId, o.status(), status, version, now);
    if (DELIVERY.equals(kind)) {
      if ("COMPLETED".equals(status) && !"COMPLETED".equals(o.status())) {
        publishCompleted(orderId, version, occurredAt);
      } else if (!"COMPLETED".equals(status)) {
        Map<String, Object> pd = new LinkedHashMap<>();
        pd.put("orderId", orderId);
        pd.put("orderVersion", version);
        pd.put("deliveryId", sourceRef);
        List<Map<String, Object>> ls = new ArrayList<>();
        OrderRules.sumByLine(changes).forEach((k, v) -> ls.add(Map.of("orderLineId", k, "qty", v)));
        pd.put("deliveredLines", ls);
        pd.put("deliveredAt", occurredAt.toString());
        publishOrderEvent("OrderPartiallyDelivered", orderId, version, pd);
      }
    }
    log.info("주문 {} {} {} 반영 → {}", orderId, kind, sourceRef, status);
  }

  static final String RETURN = "RETURN";

  /** 반품 수량을 기록하는 claim 종결 결과(O-7) — 검수·환불이 끝난 반품. 취소·기한 만료된 반품은 수량 없음. */
  private static final java.util.Set<String> RETURN_CLOSED_OUTCOMES =
      java.util.Set.of("RETURN_REFUNDED", "RETURN_SHORT_CLOSED");

  /**
   * 반품 종결(ClaimClosed, order.claim.v1 — O-7, 2026-11-17 CL-1 추가 결정 9) 반영: outcome RETURN_REFUNDED·
   * RETURN_SHORT_CLOSED 의 returnedLines 를 행마다 반품 수량(returnedQty) +q. 같은 claimId 는 한 번(업무 키 RETURN),
   * 한도(전달 − 이미 반품)를 넘거나 없는 행이면 반영 없이 MISMATCH(대사). 주문 상태는 그대로, 버전 +1·행마다
   * OrderLineQuantityChanged(reason RETURN). inbox 트랜잭션 안.
   */
  public void claimClosed(com.pmart.common.messaging.EventEnvelope e) {
    var p = e.payload();
    String outcome = p.path("outcome").asString("");
    if (!RETURN_CLOSED_OUTCOMES.contains(outcome)) {
      return; // 취소 클레임 종결·취소된 반품 — 반품 수량 없음
    }
    String orderId = p.path("orderId").asString("");
    String claimId = p.path("claimId").asString("");
    List<OrderRules.Change> changes = changes(p.path("returnedLines"));
    if (orderId.isBlank() || claimId.isBlank() || changes.isEmpty()) {
      log.warn("반품 종결 사건 {} 에 주문·클레임·반품 행이 없어 무시", e.eventId());
      return;
    }
    Instant now = clock.instant();
    Instant closedAt = instant(p.path("closedAt").asString(null));
    OrderRow o = orders.lock(orderId).orElse(null);
    if (o == null) {
      log.warn("반품 종결 {} 의 주문이 없습니다: {}", claimId, orderId);
      return;
    }
    List<LineRow> rows = orders.lines(orderId);
    java.util.Map<String, Integer> after;
    try {
      after =
          OrderRules.returned(
              rows.stream()
                  .map(
                      l ->
                          new OrderRules.ReturnLine(
                              l.orderLineId(), l.deliveredQty(), l.returnedQty()))
                  .toList(),
              changes);
    } catch (IllegalArgumentException ex) {
      if (orders.recordFact(
          RETURN,
          claimId,
          orderId,
          null,
          String.valueOf(e.eventId()),
          "MISMATCH",
          truncate(ex.getMessage()),
          closedAt,
          now)) {
        log.warn("주문 {} 반품 {} 수량 불일치 — 반영하지 않고 대사로 남김: {}", orderId, claimId, ex.getMessage());
      }
      return;
    }
    if (!orders.recordFact(
        RETURN,
        claimId,
        orderId,
        null,
        String.valueOf(e.eventId()),
        "APPLIED",
        null,
        closedAt,
        now)) {
      log.info("주문 {} 반품 {} 는 이미 반영됨", orderId, claimId);
      return;
    }
    int version = o.version() + 1;
    for (LineRow l : rows) {
      Integer returned = after.get(l.orderLineId());
      if (returned == null) {
        continue;
      }
      orders.updateLineReturned(l.orderLineId(), returned);
      Map<String, Object> q = new LinkedHashMap<>();
      q.put("orderId", orderId);
      q.put("orderLineId", l.orderLineId());
      q.put("sku", l.sku());
      q.put("originalQty", l.originalQty());
      q.put("unfulfilledQty", l.unfulfilledQty());
      q.put("handedOverQty", l.handedOverQty());
      q.put("cancelledBeforeShipQty", l.cancelledBeforeShipQty());
      q.put("returnedQty", returned);
      q.put("reason", RETURN);
      q.put("claimId", claimId);
      q.put("version", version);
      q.put("changedAt", now.toString());
      publishOrderEvent("OrderLineQuantityChanged", orderId, version, q);
    }
    orders.updateStatus(orderId, o.status(), version);
    log.info("주문 {} 반품 {} 수량 반영({})", orderId, claimId, after);
  }

  private void publishCompleted(String orderId, int version, Instant at) {
    Map<String, Object> pc = new LinkedHashMap<>();
    pc.put("orderId", orderId);
    pc.put("orderVersion", version);
    pc.put("deliveryIds", orders.deliveredDeliveryIds(orderId));
    pc.put("completedAt", at.toString());
    publishOrderEvent("OrderCompleted", orderId, version, pc);
  }

  private void publishHandoverLine(
      OrderRow o, LineRow line, OrderRules.Progress a, String handoverId, int version, Instant at) {
    Map<String, Object> p = new LinkedHashMap<>();
    p.put("orderId", o.orderId());
    p.put("orderLineId", a.orderLineId());
    p.put("sku", line.sku());
    p.put("originalQty", a.originalQty());
    p.put("unfulfilledQty", a.unfulfilledQty());
    p.put("handedOverQty", a.handedOverQty());
    p.put("cancelledBeforeShipQty", a.cancelledBeforeShipQty());
    p.put("reason", HANDOVER);
    p.put("handoverId", handoverId);
    p.put("version", version);
    p.put("changedAt", at.toString());
    publishOrderEvent("OrderLineQuantityChanged", o.orderId(), version, p);
  }

  private static OrderRules.Progress progressOf(LineRow l) {
    return new OrderRules.Progress(
        l.orderLineId(),
        l.originalQty(),
        l.unfulfilledQty(),
        l.handedOverQty(),
        l.cancelledBeforeShipQty(),
        l.deliveredQty(),
        l.reshippedQty());
  }

  private static List<OrderRules.Change> changes(tools.jackson.databind.JsonNode lines) {
    List<OrderRules.Change> out = new ArrayList<>();
    for (tools.jackson.databind.JsonNode l : lines) {
      out.add(new OrderRules.Change(l.path("orderLineId").asString(""), l.path("qty").asInt(0)));
    }
    return out;
  }

  private Instant instant(@Nullable String iso) {
    try {
      return iso == null ? clock.instant() : Instant.parse(iso);
    } catch (java.time.format.DateTimeParseException ex) {
      return clock.instant();
    }
  }

  private static @Nullable String text(tools.jackson.databind.JsonNode n, String field) {
    tools.jackson.databind.JsonNode v = n.path(field);
    return v.isNull() || v.isMissingNode() ? null : v.asString();
  }

  private static String truncate(@Nullable String s) {
    String v = s == null ? "" : s;
    return v.length() > 500 ? v.substring(0, 500) : v;
  }

  /** 서비스 간 주문 원장 조회(claim 심사·환불 근거). 확정 전 주문 ID 는 404. */
  public OrderView internal(String orderId) {
    OrderRow o =
        orders
            .order(orderId)
            .orElseThrow(() -> PmartException.notFound("ORDER_NOT_FOUND", "주문이 없습니다."));
    return new OrderView(o, orders.lines(orderId), null);
  }

  /**
   * {@link #internal} + 지금 대표 사진(0.21.0 BR-92 — claim 이 클레임 품목에 사본으로 남긴다). 사진 조회 실패면 사진 없이(BR-71 과
   * 같은 규칙).
   */
  public OrderView internalWithImages(String orderId) {
    OrderView v = internal(orderId);
    return new OrderView(
        v.order(),
        v.lines(),
        null,
        upstreams.productImages(
            v.lines().stream().map(LineRow::productId).filter(java.util.Objects::nonNull).toList()),
        null);
  }

  /**
   * 배송 쪽 내부 조회 — 주문 당시 배송지 사본 포함(배차 좌표 O-4, 라이더 전달지 O-5). {@link #internal} 은 사본을 싣지 않아(claim 용)
   * 배차용 배송지의 도로명주소가 늘 비던 것을 2026-11-14 고침. 확정 전 주문 ID 는 404.
   */
  public OrderView internalWithShipping(String orderId) {
    OrderView v = internal(orderId);
    return new OrderView(v.order(), v.lines(), orders.shipping(orderId).orElse(null));
  }

  private static OrderRules.LineQty qty(LineRow l) {
    return new OrderRules.LineQty(
        l.orderLineId(),
        l.originalQty(),
        l.unfulfilledQty(),
        l.handedOverQty(),
        l.cancelledBeforeShipQty());
  }

  private void publishLineChanged(
      OrderRow o,
      LineRow line,
      OrderRules.LineQty a,
      QuantityChange in,
      boolean full,
      int version,
      Instant at) {
    Map<String, Object> p = new LinkedHashMap<>();
    p.put("orderId", o.orderId());
    p.put("orderLineId", a.orderLineId());
    p.put("sku", line.sku());
    p.put("originalQty", a.originalQty());
    p.put("unfulfilledQty", a.unfulfilledQty());
    p.put("handedOverQty", a.handedOverQty());
    p.put("cancelledBeforeShipQty", a.cancelledBeforeShipQty());
    p.put("reason", in.reason());
    p.put("scope", full ? "FULL" : "PARTIAL");
    if (in.claimId() != null) {
      p.put("claimId", in.claimId());
    }
    p.put("version", version);
    p.put("changedAt", at.toString());
    publishOrderEvent("OrderLineQuantityChanged", o.orderId(), version, p);
  }

  private void publishCancelled(
      OrderRow o, QuantityChange in, boolean full, int version, Instant at) {
    Map<String, Object> p = new LinkedHashMap<>();
    p.put("orderId", o.orderId());
    p.put("orderVersion", version);
    p.put("scope", full ? "FULL" : "PARTIAL");
    List<Map<String, Object>> ls = new ArrayList<>();
    for (OrderRules.Change c : in.changes()) {
      ls.add(Map.of("orderLineId", c.orderLineId(), "qty", c.qty()));
    }
    p.put("lines", ls);
    p.put("reason", in.reason());
    if (in.cancelReason() != null && !in.cancelReason().isBlank()) {
      p.put("cancelReason", in.cancelReason()); // 클레임 사유(2026-11-19 CL-5) — 알림 문구용
    }
    if (in.claimId() != null) {
      p.put("claimId", in.claimId());
    }
    p.put("accountId", o.accountId());
    p.put("firstPurchase", o.firstPurchaseApplied());
    p.put("cancelledAt", at.toString());
    publishOrderEvent("OrderCancelled", o.orderId(), version, p);
  }

  /**
   * 주문 상태를 쓰고, 실제로 바뀌었으면 OrderStatusChanged 를 낸다(O-15, 2026-11-30 —
   * PARTIALLY_HANDED_OVER·IN_DELIVERY 처럼 따로 사건이 없는 상태 변화도 알린다). 같은 상태면 버전만 쓴다. 같은 트랜잭션(outbox).
   */
  private void changeStatus(String orderId, String from, String to, int version, Instant at) {
    orders.updateStatus(orderId, to, version);
    if (from.equals(to)) {
      return;
    }
    Map<String, Object> p = new LinkedHashMap<>();
    p.put("orderId", orderId);
    p.put("orderVersion", version);
    p.put("status", to);
    p.put("previousStatus", from);
    p.put("changedAt", at.toString());
    publishOrderEvent("OrderStatusChanged", orderId, version, p);
  }

  private void publishOrderEvent(
      String type, String orderId, int version, Map<String, Object> payload) {
    EventEnvelope e =
        codec.create(
            events.sourceSystem(),
            type,
            1,
            "Order",
            orderId,
            version,
            new EventEnvelope.Actor(EventEnvelope.ActorType.SYSTEM, events.sourceSystem()),
            EventEnvelope.EventSource.REAL,
            payload);
    events.publish(e, TOPIC);
  }

  /** 확정 주문이 있는가(초안 조회·결제 진입이 사가보다 먼저 본다). */
  public boolean confirmed(@Nullable String orderId) {
    return orderId != null && orders.exists(orderId);
  }

  // ---------- 조회 ----------

  /** 내 주문. 남의 주문·확정 전 주문 ID 는 404(존재를 드러내지 않음). */
  public OrderView get(String accountId, String orderId) {
    OrderRow o =
        orders
            .order(orderId)
            .filter(x -> x.accountId().equals(accountId))
            .orElseThrow(() -> PmartException.notFound("ORDER_NOT_FOUND", "주문이 없습니다."));
    List<LineRow> lines = orders.lines(orderId);
    return new OrderView(
        o,
        lines,
        orders.shipping(orderId).orElse(null),
        upstreams.productImages(
            lines.stream().map(LineRow::productId).filter(java.util.Objects::nonNull).toList()),
        coupon(o));
  }

  /** 주문서 견적의 쿠폰(쿠폰 할인이 있었을 때만). 초안을 못 읽으면 null. */
  private DraftService.@Nullable CouponChoice coupon(OrderRow o) {
    try {
      return drafts
          .draft(o.draftId())
          .map(d -> mapper.readValue(d.snapshot(), DraftService.Snapshot.class).quote().coupon())
          .filter(c -> c.applicable())
          .orElse(null);
    } catch (RuntimeException e) {
      return null;
    }
  }

  /**
   * 내 주문 목록(최근 확정 순, 숨긴 주문 제외). 기간은 Asia/Seoul 날짜(둘 다 포함) — 둘 다 없으면 최근 3개월, 검색어는 상품명 사본 부분 일치
   * (0.12.0, {@link OrderHistoryRules}).
   */
  public Page list(
      String accountId,
      int size,
      @Nullable String cursor,
      @Nullable String status,
      @Nullable LocalDate from,
      @Nullable LocalDate to,
      @Nullable String q) {
    OrderHistoryRules.Period period;
    String query;
    try {
      period = OrderHistoryRules.period(from, to, LocalDate.now(clock.withZone(OrderRules.SEOUL)));
      query = OrderHistoryRules.query(q);
    } catch (IllegalArgumentException e) {
      throw new PmartException(ErrorCode.VALIDATION_FAILED, e.getMessage());
    }
    Instant afterAt = null;
    String afterId = null;
    if (cursor != null && !cursor.isBlank()) {
      String[] p = decodeCursor(cursor);
      afterAt = Instant.parse(p[0]);
      afterId = p[1];
    }
    List<OrderStore.Summary> rows =
        orders.list(
            accountId,
            new OrderStore.ListCriteria(
                status,
                period.from(),
                period.toExclusive(),
                query == null ? null : OrderHistoryRules.likePattern(query)),
            afterAt,
            afterId,
            size + 1);
    String next = null;
    if (rows.size() > size) {
      rows = rows.subList(0, size);
      OrderStore.Summary last = rows.getLast();
      next = encodeCursor(last.confirmedAt(), last.orderId());
    }
    Map<String, List<OrderStore.PreviewLine>> lines =
        orders.previewLines(
            rows.stream().map(OrderStore.Summary::orderId).toList(),
            OrderHistoryRules.PREVIEW_LINES);
    return new Page(
        rows,
        lines,
        next,
        size,
        upstreams.productImages(
            lines.values().stream()
                .flatMap(List::stream)
                .map(OrderStore.PreviewLine::productId)
                .filter(java.util.Objects::nonNull)
                .toList()));
  }

  /**
   * 주문 내역에서 숨기기(고객의 "삭제", 0.12.0). 본인 주문(아니면 404)·끝난 주문(아니면 409 ORDER_NOT_FINISHED)만. 이미 숨겼으면 그대로
   * APPLIED. 주문 상태·버전·사건은 그대로 — 목록에서만 빠진다.
   */
  public CommandResponse hide(String accountId, String orderId, String requestId, String source) {
    return idempotency
        .execute(
            new RequestKey(source, requestId, "hideOrder", accountId),
            Map.of("orderId", orderId),
            CommandResponse.class,
            () -> {
              OrderRow o =
                  orders
                      .lock(orderId)
                      .filter(x -> x.accountId().equals(accountId))
                      .orElseThrow(() -> PmartException.notFound("ORDER_NOT_FOUND", "주문이 없습니다."));
              if (!OrderHistoryRules.hideable(o.status())) {
                throw new PmartException(
                    "ORDER_NOT_FINISHED",
                    HttpStatus.CONFLICT,
                    "진행 중인 주문은 숨길 수 없습니다(" + o.status() + ").",
                    false,
                    List.of());
              }
              if (orders.hiddenAt(orderId).isEmpty()) {
                Instant at = clock.instant();
                orders.hide(orderId, at);
                // O-15(2026-11-30): 검색 투영이 고객 질문에서 빼도록 알린다. 주문 버전은 올리지 않는다(목록 표시만의 변화)
                Map<String, Object> hp = new LinkedHashMap<>();
                hp.put("orderId", orderId);
                hp.put("accountId", o.accountId());
                hp.put("orderVersion", o.version());
                hp.put("hiddenAt", at.toString());
                publishOrderEvent("OrderHidden", orderId, o.version(), hp);
                log.info("주문 {} 고객 목록에서 숨김", orderId);
              }
              return new CommandResponse(
                  CommandStatus.APPLIED,
                  requestId,
                  orderId,
                  null,
                  o.version(),
                  false,
                  null,
                  clock.instant());
            })
        .value();
  }

  static String encodeCursor(Instant at, String orderId) {
    return Base64.getUrlEncoder()
        .withoutPadding()
        .encodeToString((at.toString() + "|" + orderId).getBytes(StandardCharsets.UTF_8));
  }

  static String[] decodeCursor(String cursor) {
    try {
      String raw = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
      String[] p = raw.split("\\|", 2);
      if (p.length != 2 || p[1].isBlank()) {
        throw new IllegalArgumentException(raw);
      }
      Instant.parse(p[0]);
      return p;
    } catch (IllegalArgumentException | java.time.format.DateTimeParseException e) {
      throw new PmartException(ErrorCode.VALIDATION_FAILED, "cursor 가 올바르지 않습니다.");
    }
  }

  // ---------- 내부 ----------

  private Map<String, Integer> legacyUnits(String orderId) {
    DraftRow row = drafts.byOrderId(orderId).orElse(null);
    if (row == null || orders.exists(orderId)) {
      return Map.of();
    }
    DraftService.Snapshot s = mapper.readValue(row.snapshot(), DraftService.Snapshot.class);
    List<String> missing =
        s.lines().stream()
            .filter(l -> l.unitsPerSku() == null)
            .map(DraftService.Line::sku)
            .toList();
    if (missing.isEmpty()) {
      return Map.of();
    }
    Map<String, Integer> out = new LinkedHashMap<>();
    upstreams.skus(missing).forEach((sku, v) -> out.put(sku, v.unitsPerSku()));
    return out;
  }

  private static OrderRow order(
      DraftRow row, DraftService.Snapshot s, String orderId, Confirmation c, Instant now) {
    DraftService.Delivery d = s.delivery();
    DraftService.Quote q = s.quote();
    return new OrderRow(
        orderId,
        row.accountId(),
        row.draftId(),
        row.mfcId(),
        "CONFIRMED",
        1,
        d.deliveryMode(),
        d.arrivalWindow() == null ? null : d.arrivalWindow().date(),
        d.arrivalWindow() == null ? null : d.arrivalWindow().start(),
        d.arrivalWindow() == null ? null : d.arrivalWindow().end(),
        d.outOfStockPreference(),
        d.deliveryNote(),
        d.shoppingAddressId(),
        q.quoteVersion(),
        q.priceVersion(),
        q.itemAmount(),
        q.deliveryTipBase(),
        q.deliveryTip(),
        q.deliveryTipReason(),
        q.bagFee(),
        q.totalAmount(),
        OrderRules.firstPurchaseApplied(q.deliveryTipReason()),
        q.weightG(),
        Math.max(1, q.plannedShipments()),
        c.paymentAttemptId(),
        c.pgTransactionId(),
        c.approvedAmount(),
        c.reservationId(),
        c.capacityHoldId(),
        c.slotHoldId(),
        now,
        null);
  }

  private static List<LineRow> lines(
      String orderId, DraftService.Snapshot s, Map<String, Integer> legacyUnits) {
    List<LineRow> out = new ArrayList<>();
    int n = 1;
    for (DraftService.Line l : s.lines()) {
      Integer units = l.unitsPerSku() != null ? l.unitsPerSku() : legacyUnits.get(l.sku());
      if (units == null || units < 1) {
        throw PmartException.invalidState("SKU 구성 수를 확인하지 못했습니다: " + l.sku());
      }
      int lineNo = n++;
      out.add(
          new LineRow(
              OrderRules.orderLineId(orderId, lineNo),
              orderId,
              lineNo,
              l.cartItemId(),
              l.sku(),
              l.productId(),
              units,
              l.quantity(),
              l.unitPrice(),
              l.lineAmount(),
              l.discountShare(), // ADR-0082: 기간 할인 + 쿠폰 안분(그 전 초안은 0)
              l.weightG(),
              l.quantity(),
              l.quantity(),
              0,
              0,
              0,
              0,
              l.productName(), // 초안 때 뜬 사본(BR-35) — 확정 때 다시 조회하지 않는다
              l.optionLabel(),
              0,
              l.free(), // ADR-0090: 수량 행사 무료분(quantity 에 포함)
              l.free() > 0 ? l.offerPromotionId() : null));
    }
    return out;
  }

  private void publish(OrderRow o, List<LineRow> lines, @Nullable String sagaId) {
    Map<String, Object> p = new LinkedHashMap<>();
    p.put("orderId", o.orderId());
    p.put("orderVersion", o.version());
    p.put("accountId", o.accountId());
    p.put("draftId", o.draftId());
    p.put("mfcId", o.mfcId());
    // 센터 이름(고객 공개, BR-62) — 고객 주문 목록 검색 사본용(지시서 1011 §7). 모르면 칸 없음(지어내지 않음)
    String mfcName = centerNames.name(o.mfcId());
    if (mfcName != null) {
      p.put("mfcName", mfcName);
    }
    List<Map<String, Object>> ls = new ArrayList<>();
    for (LineRow l : lines) {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("orderLineId", l.orderLineId());
      m.put("sku", l.sku());
      m.put("qty", l.quantity());
      m.put("unitsPerSku", l.unitsPerSku());
      m.put("weightG", l.weightG());
      m.put("unitPrice", l.unitPrice());
      m.put("discountShare", l.discountShare());
      if (l.cartItemId() != null) {
        m.put("cartItemId", l.cartItemId());
      }
      if (l.productName() != null) {
        m.put("productName", l.productName()); // 단말 표시용 사본(슬라이스 6a)
      }
      // 고객 주문 목록 ES 조회(지시서 1011 §7, 2026-12-01) — 목록 계약의 상품 ID·옵션 라벨·무료 수량을 검색 사본에
      if (l.productId() != null) {
        m.put("productId", l.productId());
      }
      if (l.optionLabel() != null) {
        m.put("optionLabel", l.optionLabel());
      }
      m.put("freeQuantity", l.freeQuantity());
      if (l.offerPromotionId() != null) {
        m.put("offerPromotionId", l.offerPromotionId());
      }
      ls.add(m);
    }
    p.put("lines", ls);
    p.put("shipments", List.of(singleShipment(o.orderId(), lines)));
    p.put("deliveryMode", o.deliveryMode());
    if (o.arrivalDate() != null && o.arrivalStart() != null && o.arrivalEnd() != null) {
      Instant[] w = OrderRules.windowInstants(o.arrivalDate(), o.arrivalStart(), o.arrivalEnd());
      p.put(
          "arrivalWindow",
          Map.of("start", w[0].toString(), "end", w[1].toString(), "meaning", "ARRIVAL"));
    }
    p.put("outOfStockPreference", o.outOfStockPreference());
    p.put("reservationId", o.reservationId());
    if (o.capacityHoldId() != null) {
      p.put("capacityHoldId", o.capacityHoldId());
    }
    if (o.slotHoldId() != null) {
      p.put("slotHoldId", o.slotHoldId());
    }
    p.put("paymentAttemptId", o.paymentAttemptId());
    p.put("itemAmount", o.itemAmount());
    p.put("deliveryTip", o.deliveryTip());
    p.put("deliveryTipReason", o.deliveryTipReason());
    p.put("bagFee", o.bagFee());
    p.put("totalAmount", o.totalAmount());
    if (o.orderNumber() != null) {
      p.put("orderNumber", o.orderNumber()); // 화면용 주문번호(2026-11-16)
    }
    p.put("firstPurchase", o.firstPurchaseApplied());
    p.put("plannedShipments", o.plannedShipments());
    p.put("confirmedAt", o.confirmedAt().toString());
    EventEnvelope e =
        codec.create(
            events.sourceSystem(),
            "OrderConfirmed",
            1,
            "Order",
            o.orderId(),
            o.version(),
            new EventEnvelope.Actor(EventEnvelope.ActorType.SYSTEM, events.sourceSystem()),
            EventEnvelope.EventSource.REAL,
            p);
    if (sagaId != null) {
      // correlationId = 결제 진입 사가(S1) — 확정 사실을 사가 흐름에 잇는다
      e =
          new EventEnvelope(
              e.eventId(),
              e.eventType(),
              e.schemaVersion(),
              e.sourceSystem(),
              e.aggregateType(),
              e.aggregateId(),
              e.aggregateVersion(),
              e.occurredAt(),
              e.timezone(),
              e.traceId(),
              sagaId,
              e.causationId(),
              e.actor(),
              e.source(),
              e.payload());
    }
    // 계약 토픽 명시(order.order.v1 — OrderConfirmed.v1.json)
    events.publish(e, TOPIC);
  }

  /**
   * 이행 계획 — 주문당 출고 1개(슬라이스 6 D6-2, MFC Q-10 기준선). 모든 행·미이행 수량 전부. 분할은 Q-10 결정 뒤 출고를 늘린다. shipmentId
   * 는 주문에서 결정적으로 만든다(재발행·재처리에도 같은 값).
   */
  static Map<String, Object> singleShipment(String orderId, List<LineRow> lines) {
    List<Map<String, Object>> ls = new ArrayList<>();
    int weight = 0;
    for (LineRow l : lines) {
      if (l.quantity() <= 0) {
        continue;
      }
      ls.add(Map.of("orderLineId", l.orderLineId(), "qty", l.quantity()));
      weight += l.weightG();
    }
    Map<String, Object> s = new LinkedHashMap<>();
    s.put("shipmentId", orderId + "-S1");
    s.put("weightG", weight);
    s.put("lines", ls);
    return s;
  }

  private static CommandResponse applied(
      String requestId, String orderId, int version, Instant at) {
    return new CommandResponse(
        CommandStatus.APPLIED, requestId, orderId, null, version, false, null, at);
  }

  private static String actor() {
    return PmartPrincipal.current()
        .map(PmartPrincipal::subject)
        .orElse(RequestIdempotency.ANONYMOUS);
  }
}
