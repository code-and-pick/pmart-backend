package com.pmart.hybridquery.domain;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * 주문 질문의 답 문장 — 정해진 틀(2026-11-30 사용자 결정, 모델 없음). 상태 문구는 고객 앱 주문 목록과 같은 말(`customer_app` l10n `os*`,
 * BR-12 잠정 문구 — 앱이 바꾸면 같이 바꾼다). 도착 시각은 서울 시각.
 */
public final class OrderAnswer {

  /** 고객 앱 주문 목록 문구(app_ko.arb osConfirmed … osExpired). */
  public static final Map<String, String> LABELS =
      Map.of(
          "CONFIRMED", "주문 확인",
          "PREPARING", "상품 준비 중",
          "PARTIALLY_HANDED_OVER", "배송 준비",
          "IN_DELIVERY", "배송 중",
          "PARTIALLY_DELIVERED", "일부 전달",
          "COMPLETED", "배송 완료",
          "CANCELLED", "주문 취소",
          "EXPIRED", "주문 시간 만료");

  /** 도착 예정을 붙이는 상태(끝나지 않은 주문). */
  static final Set<String> OPEN =
      Set.of(
          "CONFIRMED", "PREPARING", "PARTIALLY_HANDED_OVER", "IN_DELIVERY", "PARTIALLY_DELIVERED");

  static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
  static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("M월 d일");
  static final DateTimeFormatter HM = DateTimeFormatter.ofPattern("HH:mm");

  /**
   * 답에 쓰는 주문 하나.
   *
   * @param completedAt 배송 완료 시각(주문 사본 completedAt — 끝난 주문의 "언제 왔나"에 답한다, 2026-12-02)
   */
  public record Item(
      @Nullable String orderNumber,
      String status,
      @Nullable String firstProductName,
      int lineCount,
      @Nullable Instant arrivalStart,
      @Nullable Instant arrivalEnd,
      @Nullable Instant completedAt) {

    public Item(
        @Nullable String orderNumber,
        String status,
        @Nullable String firstProductName,
        int lineCount,
        @Nullable Instant arrivalStart,
        @Nullable Instant arrivalEnd) {
      this(orderNumber, status, firstProductName, lineCount, arrivalStart, arrivalEnd, null);
    }
  }

  /** 끝나지 않은 주문인데 도착 시간대가 아직 없을 때(사용자 2026-12-02 "(가)로" — "언제 도착해요?"에 상태만 답하던 것). */
  static final String NO_WINDOW = " 도착 예정 시간은 아직 정해지지 않았어요.";

  private OrderAnswer() {}

  public static String label(String status) {
    return LABELS.getOrDefault(status, "확인 중");
  }

  /**
   * 주문 하나의 한 줄. 예: "주문번호 12345678(매운 라면 외 1건): 배송 중. 도착 예정 11월 30일 13:00~14:00." — 끝나지 않았는데 시간대가
   * 없으면 {@link #NO_WINDOW}, 배송 완료(일부 전달 포함)면 완료 시각 "12월 1일 14:05 도착."
   */
  public static String line(Item it) {
    StringBuilder b = new StringBuilder("주문번호 ");
    b.append(it.orderNumber() == null ? "(번호 없음)" : it.orderNumber());
    if (it.firstProductName() != null && !it.firstProductName().isBlank()) {
      b.append('(').append(it.firstProductName());
      if (it.lineCount() > 1) {
        b.append(" 외 ").append(it.lineCount() - 1).append("건");
      }
      b.append(')');
    }
    b.append(": ").append(label(it.status())).append('.');
    if (OPEN.contains(it.status()) && it.arrivalStart() != null && it.arrivalEnd() != null) {
      var s = it.arrivalStart().atZone(SEOUL);
      var e = it.arrivalEnd().atZone(SEOUL);
      String end = e.toLocalTime().equals(java.time.LocalTime.MIDNIGHT) ? "24:00" : HM.format(e);
      b.append(" 도착 예정 ")
          .append(DAY.format(s))
          .append(' ')
          .append(HM.format(s))
          .append('~')
          .append(end)
          .append('.');
    } else if (OPEN.contains(it.status()) && !"PARTIALLY_DELIVERED".equals(it.status())) {
      b.append(NO_WINDOW);
    }
    if (("COMPLETED".equals(it.status()) || "PARTIALLY_DELIVERED".equals(it.status()))
        && it.completedAt() != null) {
      var c = it.completedAt().atZone(SEOUL);
      b.append(' ').append(DAY.format(c)).append(' ').append(HM.format(c)).append(" 도착.");
    }
    return b.toString();
  }

  /** 찾은 주문들 → 답. 첫 주문 한 줄 + 더 있으면 건수. */
  public static String answer(List<Item> items) {
    if (items.isEmpty()) {
      return NO_MATCH;
    }
    String first = line(items.get(0));
    return items.size() == 1 ? first : first + " 최근 주문 " + items.size() + "건을 함께 보여 드려요.";
  }

  /**
   * 주문 목록 답(지시서 1011 §6.1 ORDER_LIST). 0건은 정상 빈 목록 — 주문번호를 묻지 않고 조건에 맞는 주문이 없다고만 말한다.
   *
   * @param label 조건 설명(없으면 빈 문자열)
   */
  public static String list(List<Item> items, String label) {
    String what = label.isEmpty() ? "" : label + " ";
    if (items.isEmpty()) {
      return what + "주문이 없어요.";
    }
    return what + "주문 " + items.size() + "건을 최근 순으로 보여 드려요.";
  }

  public static final String NO_MATCH = "찾은 주문이 없어요. 주문번호(8자리)를 알려 주시면 다시 찾아볼게요.";
  public static final String UNAVAILABLE = "지금은 주문 정보를 불러올 수 없어요. 잠시 뒤 다시 물어봐 주세요.";
}
