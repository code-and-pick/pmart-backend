package com.pmart.claim.api;

import com.pmart.claim.api.generated.InternalApi;
import com.pmart.claim.api.generated.model.Claim;
import com.pmart.claim.api.generated.model.GetWithdrawalEligibility200Response;
import com.pmart.claim.api.generated.model.GetWithdrawalEligibility200ResponseOpenObligationsInner;
import com.pmart.claim.api.generated.model.ListClaimRefunds200ResponseAsOf;
import com.pmart.claim.api.generated.model.SystemCancellationRequest;
import com.pmart.claim.application.ClaimService;
import com.pmart.claim.application.WithdrawalEligibilityService;
import java.time.ZoneOffset;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

/**
 * 계약 InternalApi — 시스템 자동 전체 취소(슬라이스 6a, D6-4), 고객 탈퇴 가능 여부(0.9.0, ADR-0077). 회수 수령 확인은 인터페이스
 * default 가 501 을 돌려준다. 업무 규칙은 application/domain 에 두고 여기서는 요청·응답 변환만 한다.
 */
@RestController
public class InternalController implements InternalApi {

  private final ClaimService claims;
  private final WithdrawalEligibilityService withdrawals;
  private final com.pmart.claim.application.ClaimSearchExportService exports;

  public InternalController(
      ClaimService claims,
      WithdrawalEligibilityService withdrawals,
      com.pmart.claim.application.ClaimSearchExportService exports) {
    this.claims = claims;
    this.withdrawals = withdrawals;
    this.exports = exports;
  }

  /** 0.16.0 검색 적재용 내보내기(지시서 1011 클레임 연결) — 고객에게 보일 칸만. */
  @Override
  public ResponseEntity<com.pmart.claim.api.generated.model.ClaimSearchExportPage>
      exportClaimsForSearch(
          @org.jspecify.annotations.Nullable String after,
          Integer size,
          java.util.@org.jspecify.annotations.Nullable List<String> claimIds) {
    com.pmart.claim.application.ClaimSearchExportService.Page page;
    try {
      page =
          claimIds != null && !claimIds.isEmpty()
              ? exports.byIds(claimIds)
              : exports.page(after, size == null ? 100 : size);
    } catch (IllegalArgumentException e) {
      throw new com.pmart.common.web.PmartException(
          com.pmart.common.web.ErrorCode.VALIDATION_FAILED, e.getMessage());
    }
    var out =
        new com.pmart.claim.api.generated.model.ClaimSearchExportPage()
            .nextCursor(page.nextCursor())
            .asOf(java.time.OffsetDateTime.ofInstant(page.asOf(), java.time.ZoneOffset.UTC));
    for (var it : page.items()) {
      var c = it.claim();
      var x =
          new com.pmart.claim.api.generated.model.ClaimSearchExportPageItemsInner()
              .claimId(c.claimId())
              .claimSeq(it.claimSeq())
              .orderId(c.orderId())
              .type(com.pmart.claim.api.generated.model.ClaimType.fromValue(c.type()))
              .state(com.pmart.claim.api.generated.model.ClaimState.fromValue(c.state()))
              .reason(com.pmart.claim.api.generated.model.ClaimReason.fromValue(c.reason()))
              .version(c.version())
              .openedAt(odt(c.openedAt()))
              .decidedAt(c.decidedAt() == null ? null : odt(c.decidedAt()))
              .closedAt(c.closedAt() == null ? null : odt(c.closedAt()))
              .returnDeadlineAt(c.returnDeadlineAt() == null ? null : odt(c.returnDeadlineAt()))
              .pickupState(c.pickupState())
              .refundState(it.refundState())
              .lines(new java.util.ArrayList<>());
      for (var l : it.lines()) {
        x.addLinesItem(
            new com.pmart.claim.api.generated.model.ClaimSearchExportPageItemsInnerLinesInner()
                .orderLineId(l.orderLineId())
                .sku(l.sku())
                .productName(l.productName())
                .optionLabel(l.optionLabel())
                .requestedQty(l.requestedQty())
                .approvedQty(l.approvedQty())
                .decision(l.decision()));
      }
      out.addItemsItem(x);
    }
    return ResponseEntity.ok(out);
  }

  private static java.time.OffsetDateTime odt(java.time.Instant i) {
    return java.time.OffsetDateTime.ofInstant(i, java.time.ZoneOffset.UTC);
  }

  @Override
  public ResponseEntity<GetWithdrawalEligibility200Response> getWithdrawalEligibility(
      String accountId) {
    WithdrawalEligibilityService.Result r = withdrawals.check(accountId);
    return ResponseEntity.ok(
        new GetWithdrawalEligibility200Response()
            .eligible(r.eligible())
            .openObligations(
                r.openObligations().stream()
                    .map(
                        o ->
                            new GetWithdrawalEligibility200ResponseOpenObligationsInner()
                                .kind(o.kind())
                                .ref(o.ref()))
                    .toList())
            .asOf(
                new ListClaimRefunds200ResponseAsOf()
                    .asOf(r.asOf().atOffset(ZoneOffset.UTC))
                    .freshness(ListClaimRefunds200ResponseAsOf.FreshnessEnum.CURRENT)));
  }

  @Override
  public ResponseEntity<Claim> createSystemCancellation(
      String idempotencyKey,
      String xSourceSystem,
      SystemCancellationRequest body,
      @Nullable String traceparent) {
    ClaimService.SystemCancellation r =
        claims.createSystemCancellation(
            idempotencyKey,
            xSourceSystem,
            body.getOrderId(),
            body.getReason().getValue(),
            detail(body));
    return ResponseEntity.status(r.created() ? HttpStatus.CREATED : HttpStatus.OK)
        .body(ClaimMapping.claim(r.view()));
  }

  @Override
  public ResponseEntity<Claim> createShortageRefund(
      String idempotencyKey,
      String xSourceSystem,
      com.pmart.claim.api.generated.model.CreateShortageRefundRequest body) {
    var view =
        claims.createShortageRefund(
            idempotencyKey,
            xSourceSystem,
            new ClaimService.ShortageRefund(
                body.getOrderId(),
                body.getLines().stream()
                    .map(
                        l ->
                            new com.pmart.claim.domain.ClaimRules.Requested(
                                l.getOrderLineId(), l.getQty()))
                    .toList(),
                body.getReasonDetail(),
                body.getSourceRef(),
                body.getFeeDeduction() == null ? 0 : body.getFeeDeduction(),
                Boolean.TRUE.equals(body.getRefundOrderFees())));
    return ResponseEntity.status(HttpStatus.CREATED).body(ClaimMapping.claim(view));
  }

  /** 사유 상세에 요청 사가를 붙여 둔다(추적용, 1000자 상한). */
  private static @Nullable String detail(SystemCancellationRequest b) {
    String d = b.getReasonDetail();
    if (b.getSourceRef() != null) {
      d = (d == null ? "" : d + " ") + "[saga " + b.getSourceRef() + "]";
    }
    return d == null || d.length() <= 1000 ? d : d.substring(0, 1000);
  }
}
