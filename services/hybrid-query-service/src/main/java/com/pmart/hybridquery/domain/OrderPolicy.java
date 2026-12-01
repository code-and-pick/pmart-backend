package com.pmart.hybridquery.domain;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;

/**
 * 고른 주문 + 정책 질문의 사실 묶음(지시서 1011 §8.3, 2026-12-01 사용자 결정 "사실+근거+확인 질문"). 주문 사실(상태·확정·배송 완료·취소 시각과 지난
 * 시간)과 확인 질문을 코드가 만든다. <b>반품·교환 가능 여부는 단정하지 않는다</b> — 판단의 주인은 claim-service(신청 단계), 기한 규칙(일반 7일·신선
 * 24시간 등)을 여기서 다시 계산하지 않는다. 정책 근거는 같은 응답의 evidence(문서 조각, 각자 판)로 따로 준다.
 */
public final class OrderPolicy {

  public enum ClaimType {
    RETURN,
    EXCHANGE,
    REFUND,
    CANCEL,
    OTHER
  }

  /**
   * @param hoursSinceCompleted 배송 완료부터 지금까지 시간(내림, 완료 전이면 null) — 사실이지 기한 판정이 아니다
   */
  public record Facts(
      String orderId,
      @Nullable String orderNumber,
      String status,
      String statusLabel,
      @Nullable String productSummary,
      @Nullable String confirmedAt,
      @Nullable String completedAt,
      @Nullable String cancelledAt,
      @Nullable Long hoursSinceCompleted) {}

  /**
   * @param factsAsOf 주문 사실의 기준 시각(주문 사본 색인 시각) — 정책 근거의 기준은 evidence 각 조각의 판으로 따로
   */
  /**
   * @param claims 그 주문에 이미 접수된 취소·반품·교환(클레임 사본, 2026-12-01 — 없으면 빈 목록, 못 읽었으면 null)
   */
  public record Result(
      ClaimType claimType,
      Facts facts,
      @Nullable String factsAsOf,
      List<String> questions,
      String note,
      @Nullable List<ClaimAnswer.Brief> claims) {

    public Result withClaims(@Nullable List<ClaimAnswer.Brief> c) {
      return new Result(claimType, facts, factsAsOf, questions, note, c);
    }
  }

  static final String NOTE = "반품·교환·환불 가능 여부는 신청할 때 확정돼요. 여기서는 주문 사실과 정책 문서를 함께 보여 드려요.";
  static final String NOTE_CANCEL = "취소할 수 있는지는 주문 상태에 따라 취소 신청에서 확정돼요.";
  static final String NOTE_NOT_DELIVERED = "아직 배송이 끝나지 않은 주문이에요. 받으신 뒤 다시 물어봐 주세요.";

  private OrderPolicy() {}

  public static ClaimType claimType(String question) {
    String q = question == null ? "" : question;
    if (q.contains("교환")) {
      return ClaimType.EXCHANGE;
    }
    if (q.contains("반품") || q.contains("돌려보내") || q.contains("반송")) {
      return ClaimType.RETURN;
    }
    if (q.contains("환불")) {
      return ClaimType.REFUND;
    }
    if (q.contains("취소")) {
      return ClaimType.CANCEL;
    }
    return ClaimType.OTHER;
  }

  public static Result of(
      String question, JsonNode order, @Nullable String productSummary, Instant now) {
    String status = order.path("status").asString("");
    String completed = order.path("completedAt").asString(null);
    Long hours = null;
    if (completed != null) {
      try {
        hours = Math.max(0, Duration.between(Instant.parse(completed), now).toHours());
      } catch (java.time.format.DateTimeParseException e) {
        hours = null;
      }
    }
    Facts facts =
        new Facts(
            order.path("orderId").asString(""),
            order.path("orderNumber").asString(null),
            status,
            OrderAnswer.label(status),
            productSummary,
            order.path("confirmedAt").asString(null),
            completed,
            order.path("cancelledAt").asString(null),
            hours);
    ClaimType type = claimType(question);
    boolean received = "COMPLETED".equals(status) || "PARTIALLY_DELIVERED".equals(status);
    List<String> questions = List.of();
    String note = NOTE;
    if (type == ClaimType.CANCEL) {
      note = NOTE_CANCEL;
    } else if (type != ClaimType.OTHER && !received && !"CANCELLED".equals(status)) {
      note = NOTE_NOT_DELIVERED;
    } else if (type != ClaimType.OTHER && received) {
      // 시스템에 없는 고객 상황은 추측하지 않고 묻는다
      questions = List.of("상품을 개봉하거나 사용하셨나요?", "상품에 파손·오배송·품질 문제가 있나요?");
    }
    return new Result(type, facts, order.path("indexedAt").asString(null), questions, note, null);
  }
}
