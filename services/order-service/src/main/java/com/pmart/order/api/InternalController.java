package com.pmart.order.api;

import com.pmart.common.web.CommandResponse;
import com.pmart.common.web.PmartException;
import com.pmart.order.api.generated.InternalApi;
import com.pmart.order.api.generated.model.ApplyLineQuantityChangeRequest;
import com.pmart.order.api.generated.model.ArrivalWindow;
import com.pmart.order.api.generated.model.ConfirmOrderRequest;
import com.pmart.order.api.generated.model.DeliveryDestination;
import com.pmart.order.api.generated.model.DeliveryDestinationGeo;
import com.pmart.order.api.generated.model.DropInfo;
import com.pmart.order.api.generated.model.DropInfoGeo;
import com.pmart.order.api.generated.model.GetWithdrawalEligibility200Response;
import com.pmart.order.api.generated.model.GetWithdrawalEligibility200ResponseAsOf;
import com.pmart.order.api.generated.model.GetWithdrawalEligibility200ResponseOpenObligationsInner;
import com.pmart.order.api.generated.model.InternalOrder;
import com.pmart.order.api.generated.model.InternalOrderLinesInner;
import com.pmart.order.api.generated.model.OrderStatus;
import com.pmart.order.api.generated.model.StartCheckout202Response;
import com.pmart.order.application.OrderService;
import com.pmart.order.application.WithdrawalEligibilityService;
import com.pmart.order.domain.OrderRules;
import com.pmart.order.infrastructure.OrderStore.LineRow;
import com.pmart.order.infrastructure.OrderStore.OrderRow;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.jspecify.annotations.Nullable;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

/**
 * 계약 InternalApi — 주문 확정·주문 원장 조회·배차용 배송지(O-4)·주문행 수량 변경(출고 전 취소)·탈퇴 의무 확인(ADR-0077). 나머지 내부 API(배송
 * 사실·고객 약속)는 인터페이스 default 가 501 을 돌려준다. 업무 규칙은 application/domain 에 두고 여기서는 요청·응답 변환만 한다.
 */
@RestController
public class InternalController implements InternalApi {

  private final com.pmart.order.application.TimeChangeService timeChanges;

  private final OrderService orders;
  private final com.pmart.order.application.StaffOrderService staff;

  private final WithdrawalEligibilityService withdrawals;

  private final com.pmart.order.application.OrderSearchExportService exports;
  private final com.pmart.order.application.CenterNames centerNames;

  public InternalController(
      OrderService orders,
      com.pmart.order.application.StaffOrderService staff,
      com.pmart.order.application.TimeChangeService timeChanges,
      WithdrawalEligibilityService withdrawals,
      com.pmart.order.application.OrderSearchExportService exports,
      com.pmart.order.application.CenterNames centerNames) {
    this.exports = exports;
    this.centerNames = centerNames;
    this.withdrawals = withdrawals;
    this.timeChanges = timeChanges;
    this.orders = orders;
    this.staff = staff;
  }

  @Override
  public ResponseEntity<StartCheckout202Response> confirmOrder(
      String orderId,
      String idempotencyKey,
      String xSourceSystem,
      ConfirmOrderRequest body,
      @Nullable Integer xExpectedVersion) {
    CommandResponse r =
        orders.confirm(
            orderId,
            idempotencyKey,
            xSourceSystem,
            new OrderService.Confirmation(
                body.getPaymentAttemptId(),
                body.getPgTransactionId(),
                body.getApprovedAmount(),
                body.getReservationId(),
                body.getCapacityHoldId(),
                body.getSlotHoldId()),
            xExpectedVersion);
    return ResponseEntity.ok(command(r));
  }

  @Override
  public ResponseEntity<StartCheckout202Response> applyLineQuantityChange(
      String orderId,
      String idempotencyKey,
      String xSourceSystem,
      ApplyLineQuantityChangeRequest body,
      @Nullable Integer xExpectedVersion) {
    CommandResponse r =
        orders.changeQuantities(
            orderId,
            idempotencyKey,
            xSourceSystem,
            new OrderService.QuantityChange(
                body.getReason() == null ? "" : body.getReason().getValue(),
                body.getSourceRef(),
                body.getClaimId(),
                body.getChanges().stream()
                    .map(c -> new OrderRules.Change(c.getOrderLineId(), c.getQty()))
                    .toList(),
                body.getCancelReason()),
            xExpectedVersion);
    return ResponseEntity.ok(command(r));
  }

  /**
   * 라이더용 전달지(O-5, 2026-11-14 — 클라이언트 BR-24). 공개 범위는 delivery-execution 이 판정. 사본 없으면 404. 개인정보 — 로그
   * 금지.
   */
  @Override
  public ResponseEntity<com.pmart.order.api.generated.model.RedeliveryDestination>
      getRedeliveryDestination(String orderId, String destinationId) {
    var d = staff.redeliveryDestination(orderId, destinationId);
    return ResponseEntity.ok()
        .cacheControl(org.springframework.http.CacheControl.noStore())
        .body(
            new com.pmart.order.api.generated.model.RedeliveryDestination()
                .destinationId(d.destinationId())
                .orderId(d.orderId())
                .deliveryId(d.deliveryId())
                .roadAddress(d.roadAddress())
                .detailAddress(d.detailAddress())
                .postalCode(d.postalCode())
                .recordedAt(d.recordedAt().atOffset(java.time.ZoneOffset.UTC)));
  }

  @Override
  public ResponseEntity<DropInfo> getOrderDropInfo(String orderId) {
    OrderService.OrderView v = orders.internalWithShipping(orderId);
    var s = v.shipping();
    if (s == null) {
      throw PmartException.notFound("DROP_INFO_NOT_FOUND", "주문 당시 배송지 사본이 없습니다.");
    }
    return ResponseEntity.ok(
        new DropInfo()
            .orderId(orderId)
            .roadAddress(s.roadAddress())
            .detailAddress(s.detailAddress())
            .postalCode(s.postalCode())
            .receiverName(s.receiverName())
            .receiverPhone(s.receiverPhone())
            .entranceMethod(
                s.entranceMethod() == null
                    ? null
                    : DropInfo.EntranceMethodEnum.fromValue(s.entranceMethod()))
            .entranceNote(s.entranceNote())
            .deliveryNote(v.order().deliveryNote())
            .geo(
                s.lat() == null || s.lng() == null
                    ? null
                    : new DropInfoGeo()
                        .lat(BigDecimal.valueOf(s.lat()))
                        .lng(BigDecimal.valueOf(s.lng()))));
  }

  /** 배차용 배송지(O-4, 2026-11-13) — 도로명주소·핀만, 수령인·연락처·출입 정보 없음. */
  @Override
  public ResponseEntity<DeliveryDestination> getOrderDeliveryDestination(String orderId) {
    OrderService.OrderView v = orders.internalWithShipping(orderId);
    OrderRow o = v.order();
    var s = v.shipping();
    DeliveryDestination out =
        new DeliveryDestination()
            .orderId(o.orderId())
            .mfcId(o.mfcId())
            .status(OrderStatus.fromValue(o.status()))
            .deliveryMode(DeliveryDestination.DeliveryModeEnum.fromValue(o.deliveryMode()))
            .confirmedAt(OffsetDateTime.ofInstant(o.confirmedAt(), ZoneOffset.UTC))
            .roadAddress(s == null ? null : s.roadAddress())
            .geo(
                s == null || s.lat() == null || s.lng() == null
                    ? null
                    : new DeliveryDestinationGeo()
                        .lat(BigDecimal.valueOf(s.lat()))
                        .lng(BigDecimal.valueOf(s.lng())));
    if (o.arrivalDate() != null && o.arrivalStart() != null && o.arrivalEnd() != null) {
      out.arrivalWindow(
          new ArrivalWindow().date(o.arrivalDate()).start(o.arrivalStart()).end(o.arrivalEnd()));
    }
    return ResponseEntity.ok(out);
  }

  /**
   * 검색 적재용 내보내기(O-14, 2026-11-30). 계약에 있는 칸만 옮긴다 — 배송지 사본·배송 메모·PG 거래번호·쇼핑 주소 ID 는 없다. 로그 금지(계정 ID
   * 포함).
   */
  @Override
  public ResponseEntity<com.pmart.order.api.generated.model.OrderSearchExportPage>
      exportOrdersForSearch(@Nullable String after, Integer size) {
    var page = exports.page(after, size == null ? 100 : size);
    var out =
        new com.pmart.order.api.generated.model.OrderSearchExportPage()
            .nextCursor(page.nextCursor())
            .asOf(OffsetDateTime.ofInstant(page.asOf(), ZoneOffset.UTC));
    for (var it : page.items()) {
      OrderRow o = it.order();
      var x =
          new com.pmart.order.api.generated.model.OrderSearchExport()
              .orderId(o.orderId())
              .orderNumber(o.orderNumber())
              .accountId(o.accountId())
              .mfcId(o.mfcId())
              .mfcName(centerNames.name(o.mfcId())) // 0.28.0 지시서 1011 §7
              .status(OrderStatus.fromValue(o.status()))
              .version(o.version())
              .deliveryMode(o.deliveryMode())
              .itemAmount(Math.toIntExact(o.itemAmount()))
              .deliveryTip(Math.toIntExact(o.deliveryTip()))
              .bagFee(Math.toIntExact(o.bagFee()))
              .totalAmount(Math.toIntExact(o.totalAmount()))
              .paymentAttemptId(o.paymentAttemptId())
              .confirmedAt(OffsetDateTime.ofInstant(o.confirmedAt(), ZoneOffset.UTC))
              .hidden(it.hiddenAt() != null)
              .hiddenAt(
                  it.hiddenAt() == null
                      ? null
                      : OffsetDateTime.ofInstant(it.hiddenAt(), ZoneOffset.UTC))
              .deliveryIds(new java.util.ArrayList<>(it.deliveryIds()));
      if (o.arrivalDate() != null && o.arrivalStart() != null && o.arrivalEnd() != null) {
        x.arrivalWindow(
            new ArrivalWindow().date(o.arrivalDate()).start(o.arrivalStart()).end(o.arrivalEnd()));
      }
      for (LineRow l : it.lines()) {
        x.addLinesItem(
            new com.pmart.order.api.generated.model.OrderSearchExportLinesInner()
                .orderLineId(l.orderLineId())
                .sku(l.sku())
                .productId(l.productId())
                .productName(l.productName())
                .optionLabel(l.optionLabel())
                .quantity(l.quantity())
                .unitPrice(Math.toIntExact(l.unitPrice()))
                .lineAmount(Math.toIntExact(l.lineAmount()))
                .originalQty(l.originalQty())
                .unfulfilledQty(l.unfulfilledQty())
                .handedOverQty(l.handedOverQty())
                .cancelledBeforeShipQty(l.cancelledBeforeShipQty())
                .deliveredQty(l.deliveredQty())
                .returnedQty(l.returnedQty())
                .reshippedQty(l.reshippedQty())
                .freeQuantity(l.freeQuantity())
                .offerPromotionId(l.offerPromotionId()));
      }
      out.addItemsItem(x);
    }
    return ResponseEntity.ok(out);
  }

  @Override
  public ResponseEntity<InternalOrder> getInternalOrder(String orderId, Boolean includeImages) {
    // 0.21.0 BR-92 — 사진은 요청할 때만(claim 접수). product-content 를 한 번 더 부른다
    OrderService.OrderView v =
        Boolean.TRUE.equals(includeImages)
            ? orders.internalWithImages(orderId)
            : orders.internal(orderId);
    OrderRow o = v.order();
    InternalOrder out =
        new InternalOrder()
            .orderId(o.orderId())
            .orderNumber(o.orderNumber())
            .accountId(o.accountId())
            .status(OrderStatus.fromValue(o.status()))
            .version(o.version())
            .mfcId(o.mfcId())
            .paymentAttemptId(o.paymentAttemptId())
            .approvedAmount(Math.toIntExact(o.approvedAmount()))
            .itemAmount(Math.toIntExact(o.itemAmount()))
            .deliveryTip(Math.toIntExact(o.deliveryTip()))
            .bagFee(Math.toIntExact(o.bagFee()))
            .totalAmount(Math.toIntExact(o.totalAmount()))
            // ADR-0082: 쿠폰 할인 = 상품액 + 배달팁 + 봉투값 − 결제 총액(쿠폰 없으면 0)
            .couponDiscount(
                Math.toIntExact(
                    Math.max(0, o.itemAmount() + o.deliveryTip() + o.bagFee() - o.totalAmount())))
            .firstPurchase(o.firstPurchaseApplied())
            .deliveryMode(InternalOrder.DeliveryModeEnum.fromValue(o.deliveryMode()))
            .confirmedAt(OffsetDateTime.ofInstant(o.confirmedAt(), ZoneOffset.UTC));
    if (o.arrivalDate() != null && o.arrivalStart() != null && o.arrivalEnd() != null) {
      out.arrivalWindow(
          new ArrivalWindow().date(o.arrivalDate()).start(o.arrivalStart()).end(o.arrivalEnd()));
    }
    for (LineRow l : v.lines()) {
      out.addLinesItem(
          new InternalOrderLinesInner()
              .orderLineId(l.orderLineId())
              .sku(l.sku())
              .quantity(l.quantity())
              .unitPrice(Math.toIntExact(l.unitPrice()))
              .lineAmount(Math.toIntExact(l.lineAmount()))
              .discountShare(Math.toIntExact(l.discountShare()))
              .originalQty(l.originalQty())
              .unfulfilledQty(l.unfulfilledQty())
              .handedOverQty(l.handedOverQty())
              .cancelledBeforeShipQty(l.cancelledBeforeShipQty())
              .productId(l.productId())
              .productName(l.productName())
              .optionLabel(l.optionLabel())
              .imageUrl(l.productId() == null ? null : v.images().get(l.productId()))
              .deliveredQty(l.deliveredQty())
              .returnedQty(l.returnedQty())
              .reshippedQty(l.reshippedQty())
              .freeQuantity(l.freeQuantity()));
    }
    return ResponseEntity.ok(out);
  }

  /** 탈퇴 의무 확인(2026-11-20, ADR-0077) — customer 가 부른다. 판정은 {@code WithdrawalEligibilityService}. */
  @Override
  public ResponseEntity<GetWithdrawalEligibility200Response> getWithdrawalEligibility(
      String accountId) {
    var e = withdrawals.check(accountId);
    return ResponseEntity.ok()
        .cacheControl(org.springframework.http.CacheControl.noStore())
        .body(
            new GetWithdrawalEligibility200Response()
                .eligible(e.eligible())
                .openObligations(
                    e.openObligations().stream()
                        .map(
                            o ->
                                new GetWithdrawalEligibility200ResponseOpenObligationsInner()
                                    .kind(o.kind())
                                    .ref(o.ref()))
                        .toList())
                .asOf(
                    new GetWithdrawalEligibility200ResponseAsOf()
                        .asOf(OffsetDateTime.ofInstant(e.asOf(), ZoneOffset.UTC))
                        .freshness(GetWithdrawalEligibility200ResponseAsOf.FreshnessEnum.CURRENT)));
  }

  /** S4 사가 결과(2026-11-16). */
  @Override
  public ResponseEntity<StartCheckout202Response> recordReservationTimeChangeResult(
      String orderId,
      String requestId,
      String idempotencyKey,
      String xSourceSystem,
      com.pmart.order.api.generated.model.RecordReservationTimeChangeResultRequest body) {
    return ResponseEntity.ok(
        command(
            timeChanges.result(
                idempotencyKey,
                xSourceSystem,
                orderId,
                requestId,
                body.getResult().getValue(),
                body.getReason(),
                body.getSagaId())));
  }

  /** 라이더용 주문 요약(라이더 앱 요청 §1, 2026-11-16) — 품목·금액·배송 요청사항만. */
  @Override
  public ResponseEntity<com.pmart.order.api.generated.model.RiderOrderSummary> getRiderOrderSummary(
      String orderId) {
    var v = orders.internal(orderId);
    long total = 0;
    var items =
        new java.util.ArrayList<com.pmart.order.api.generated.model.RiderOrderSummaryItemsInner>();
    for (var l : v.lines()) {
      int qty = l.originalQty() - l.cancelledBeforeShipQty() + l.reshippedQty();
      if (qty <= 0) {
        continue;
      }
      long amount = l.unitPrice() * qty;
      total += amount;
      items.add(
          new com.pmart.order.api.generated.model.RiderOrderSummaryItemsInner()
              .orderLineId(l.orderLineId())
              .name(l.productName() == null ? l.sku() : l.productName())
              .optionLabel(l.optionLabel())
              .qty(qty)
              .lineAmount(Math.toIntExact(amount)));
    }
    return ResponseEntity.ok()
        .cacheControl(org.springframework.http.CacheControl.noStore())
        .body(
            new com.pmart.order.api.generated.model.RiderOrderSummary()
                .orderId(orderId)
                .orderNumber(v.order().orderNumber())
                .items(items)
                .itemAmount(Math.toIntExact(total))
                .deliveryNote(v.order().deliveryNote()));
  }

  private static StartCheckout202Response command(CommandResponse r) {
    return new StartCheckout202Response()
        .status(StartCheckout202Response.StatusEnum.fromValue(r.status().name()))
        .requestId(r.requestId())
        .resultId(r.resultId())
        .version(r.version())
        .retryable(r.retryable())
        .nextAction(r.nextAction())
        .occurredAt(OffsetDateTime.ofInstant(r.occurredAt(), ZoneOffset.UTC));
  }
}
