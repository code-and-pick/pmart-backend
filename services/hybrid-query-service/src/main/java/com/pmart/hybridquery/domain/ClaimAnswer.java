package com.pmart.hybridquery.domain;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/**
 * 클레임(취소·반품·교환) 질문 — 범위·문구(2026-12-01 지시서 1011 클레임 연결, 사용자 "추천대로"). 모델을 부르지 않는다.
 *
 * <ul>
 *   <li>범위: 회원 고객은 자기 클레임(access.customerId = 토큰 계정) 중 VISIBLE 만(주문과 이어지지 않은 PENDING_LINK·숨긴 주문의 것은
 *       안 보임), 상담원(CS_AGENT·OPERATOR_ADMIN)은 전체, 그 밖 직원(MFC 포함)은 클레임을 보지 않는다.
 *   <li>가능 여부를 단정하지 않는다 — 접수된 클레임의 진행만 말한다(판단은 claim-service).
 * </ul>
 */
public final class ClaimAnswer {

  static final java.util.Set<String> ALL_CLAIMS = java.util.Set.of("CS_AGENT", "OPERATOR_ADMIN");

  public static final Map<String, String> TYPES =
      Map.of("CANCEL", "취소", "RETURN", "반품", "EXCHANGE", "교환");

  public static final Map<String, String> STATES =
      Map.ofEntries(
          Map.entry("OPENED", "접수"),
          Map.entry("UNDER_REVIEW", "확인 중"),
          Map.entry("STOP_PENDING", "출고 중지 확인 중"),
          Map.entry("DECIDED", "처리 결정"),
          Map.entry("IN_PROGRESS", "진행 중"),
          Map.entry("CLOSED", "완료"),
          Map.entry("WITHDRAWN", "철회"),
          Map.entry("REJECTED", "불가"),
          Map.entry("FEE_PENDING", "회수비 결제 대기"),
          Map.entry("RECOVERY_FAILED", "회수 실패 — 상담원 연락 예정"),
          Map.entry("CANCELLED", "취소됨"));

  public static final Map<String, String> REFUNDS =
      Map.of("NONE", "환불 없음", "IN_PROGRESS", "환불 진행 중", "COMPLETED", "환불 완료", "FAILED", "환불 확인 중");

  /** 질문 화면에 보이는 클레임 한 건. */
  public record Brief(
      String claimId,
      @Nullable Integer claimSeq,
      @Nullable String orderNumber,
      String type,
      String typeLabel,
      String state,
      String stateLabel,
      @Nullable String openedAt,
      @Nullable String returnDeadlineAt,
      @Nullable String refundState,
      @Nullable String refundLabel,
      @Nullable String productSummary) {}

  public static final String NO_MATCH = "접수된 취소·반품·교환이 없어요.";
  public static final String UNAVAILABLE = "지금은 취소·반품·교환 진행 상황을 불러올 수 없어요. 잠시 뒤 다시 물어봐 주세요.";

  private ClaimAnswer() {}

  /** ES 필터. 빈 Optional = 클레임을 보지 않는 주체. */
  public static Optional<List<Map<String, Object>>> scope(
      boolean customer, String subject, List<String> roles) {
    if (customer) {
      return Optional.of(
          List.of(
              Map.of("term", Map.of("access.customerId", subject)),
              Map.of("term", Map.of("visibility", "VISIBLE"))));
    }
    if (roles.stream().anyMatch(ALL_CLAIMS::contains)) {
      return Optional.of(List.of());
    }
    return Optional.empty();
  }

  public static String line(Brief b) {
    StringBuilder s = new StringBuilder();
    if (b.orderNumber() != null) {
      s.append("주문번호 ").append(b.orderNumber()).append(' ');
    }
    s.append(b.typeLabel());
    if (b.claimSeq() != null) {
      s.append(' ').append(b.claimSeq());
    }
    if (b.productSummary() != null) {
      s.append('(').append(b.productSummary()).append(')');
    }
    s.append(": ").append(b.stateLabel());
    if (b.refundLabel() != null && !"NONE".equals(b.refundState())) {
      s.append(", ").append(b.refundLabel());
    }
    return s.append('.').toString();
  }

  /** 클레임 목록 → 답. 첫 건 한 줄 + 더 있으면 건수. */
  public static String answer(List<Brief> items) {
    if (items.isEmpty()) {
      return NO_MATCH;
    }
    String first = line(items.get(0));
    return items.size() == 1 ? first : first + " 최근 " + items.size() + "건을 함께 보여 드려요.";
  }
}
