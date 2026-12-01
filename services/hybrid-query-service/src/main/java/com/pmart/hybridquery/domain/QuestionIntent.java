package com.pmart.hybridquery.domain;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * 질문 의도(지시서 1011 §6.1, 2026-12-01) — 규칙으로 가르고 모델을 부르지 않는다. 주문 질문 낱말은 {@link OrderQuestion} 을 그대로
 * 쓴다.
 *
 * <ul>
 *   <li>ORDER_STATUS: 주문 하나의 상태·때("언제 와요", 주문번호, 고른 주문의 상태 질문).
 *   <li>ORDER_LIST: 내 주문을 여럿 보기("내 주문 목록", "지난달 취소된 주문") — 상태·기간은 {@link OrderListQuery} 로 바꾼다(문자열
 *       그대로 검색하지 않는다). 0건은 정상 빈 목록이다(문서 검색으로 넘기지 않는다).
 *   <li>ORDER_WITH_POLICY: 고른 주문 + 방법·정책("이 주문 반품 조건") — 문서 답 + 그 주문 상태.
 *   <li>PRODUCT_COMPARE: 두 상품 차이·비교 — 비교 대상 상품 문맥이 필요하다(§8.2). 지금은 문서 검색으로 가되 의도는 따로 센다.
 *   <li>POLICY_SEARCH: 그 밖(문서 검색).
 * </ul>
 *
 * PRODUCT_SEARCH 는 상품 검색 API(/search/products)의 몫이라 이 분류(질문 화면)에서는 내지 않는다.
 */
public final class QuestionIntent {

  public enum Intent {
    /** 접수한 취소·반품·교환·환불의 진행("반품 어떻게 됐어?", 2026-12-01 클레임 연결). */
    CLAIM_STATUS,
    ORDER_STATUS,
    ORDER_LIST,
    ORDER_WITH_POLICY,
    PRODUCT_COMPARE,
    POLICY_SEARCH
  }

  /**
   * 주문 목록 조건. statuses 가 비면 상태 조건 없음, from·to 가 null 이면 기간 조건 없음(확정 시각 confirmedAt 기준, to 는 미포함).
   *
   * @param label 조건 설명(답 문장용, 예: "지난달 · 취소")
   */
  public record OrderListQuery(
      List<String> statuses, @Nullable Instant from, @Nullable Instant to, String label) {
    public static final OrderListQuery ALL = new OrderListQuery(List.of(), null, null, "");
  }

  public record Classified(Intent intent, @Nullable String orderNumber, OrderListQuery listQuery) {}

  static final List<String> LIST_WORDS =
      List.of("목록", "내역", "리스트", "전체", "전부", "모두", "보여", "뭐 있", "뭐있", "어떤 주문", "주문들");
  static final List<String> COMPARE_WORDS =
      List.of("차이", "비교", "뭐가 나아", "뭐가 더", "어떤 게 나", "어느 게 나", "어떤게 나", "어느게 나", " vs ");
  static final List<String> CLAIM_WORDS = List.of("반품", "교환", "환불");
  static final List<String> CLAIM_PROGRESS_WORDS =
      List.of("어떻게 됐", "어떻게 되고", "진행", "언제 돼", "언제 되", "처리됐", "처리 됐", "신청한", "접수한");
  static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

  public static final ZoneId SEOUL_ZONE = SEOUL;
  static final Pattern RECENT = Pattern.compile("최근\\s*([0-9]{1,3})\\s*(일|주|개월|달)");
  static final List<String> ACTIVE =
      List.of(
          "CONFIRMED", "PREPARING", "PARTIALLY_HANDED_OVER", "IN_DELIVERY", "PARTIALLY_DELIVERED");

  private QuestionIntent() {}

  /**
   * @param customer 회원 고객 범위인가(주문 목록은 고객만 — 직원은 번호로만 찾는다)
   * @param pickedOrder 화면에서 주문을 골라 물었는가
   * @param today 오늘(서울) — 기간 낱말 계산용(시험에서 고정)
   */
  public static Classified classify(
      String question, boolean customer, boolean pickedOrder, LocalDate today) {
    String q = question == null ? "" : question;
    boolean how = OrderQuestion.HOW_WORDS.stream().anyMatch(q::contains);
    if (pickedOrder) {
      return new Classified(
          how || !OrderQuestion.aboutPickedOrder(q)
              ? Intent.ORDER_WITH_POLICY
              : Intent.ORDER_STATUS,
          null,
          OrderListQuery.ALL);
    }
    OrderQuestion.Route route = OrderQuestion.route(q, customer);
    // 반품·교환·환불 진행 질문(방법·정책 낱말 없이 상태·때 낱말) — 클레임 사본으로. "주문 취소됐어?"는 주문 상태 그대로.
    // "어떻게 됐어"는 방법이 아니라 진행을 묻는 말 — 그 구를 빼고 방법 낱말을 본다.
    // 고객은 주문번호 없이도(자기 것), 직원(상담원)은 주문번호가 있을 때만 — 그 주문의 클레임(2026-12-01 사용자 "추천대로")
    // "언제 되나요"도 때를 묻는 말(평가 묶음 "환불 언제 되나요?", 2026-12-01)
    String withoutProgress = q.replace("어떻게 됐", "").replace("어떻게 되고", "").replace("언제 되나요", "언제");
    boolean howForClaim = OrderQuestion.HOW_WORDS.stream().anyMatch(withoutProgress::contains);
    boolean claimProgress =
        !howForClaim
            && CLAIM_WORDS.stream().anyMatch(q::contains)
            && (OrderQuestion.STATE_WORDS.stream().anyMatch(q::contains)
                || CLAIM_PROGRESS_WORDS.stream().anyMatch(q::contains));
    if (claimProgress && (customer || route.orderNumber() != null)) {
      return new Classified(Intent.CLAIM_STATUS, route.orderNumber(), OrderListQuery.ALL);
    }
    if (route.orderNumber() != null) {
      return new Classified(
          how ? Intent.ORDER_WITH_POLICY : Intent.ORDER_STATUS,
          route.orderNumber(),
          OrderListQuery.ALL);
    }
    if (COMPARE_WORDS.stream().anyMatch(q::contains)) {
      return new Classified(Intent.PRODUCT_COMPARE, null, OrderListQuery.ALL);
    }
    if (customer && !how && OrderQuestion.ORDER_WORDS.stream().anyMatch(q::contains)) {
      OrderListQuery lq = listQuery(q, today);
      boolean listWord = LIST_WORDS.stream().anyMatch(q::contains);
      boolean filtered = !lq.statuses().isEmpty() || lq.from() != null;
      // 상태·때 질문("어제 시킨 라면 언제 와요?")은 기간 낱말이 있어도 상태 질문 — 목록은 목록 낱말이 있거나, 상태 질문이 아니면서 기간·상태 조건이 있을 때
      if (listWord || (filtered && !route.order())) {
        return new Classified(Intent.ORDER_LIST, null, lq);
      }
    }
    if (route.order()) {
      return new Classified(Intent.ORDER_STATUS, null, OrderListQuery.ALL);
    }
    return new Classified(Intent.POLICY_SEARCH, null, OrderListQuery.ALL);
  }

  /** 상태·기간 낱말 → 조건. 모르는 표현은 조건을 만들지 않는다(임의 값으로 거르지 않음). */
  static OrderListQuery listQuery(String q, LocalDate today) {
    List<String> statuses = new ArrayList<>();
    List<String> label = new ArrayList<>();
    if (q.contains("취소")) {
      statuses.add("CANCELLED");
      label.add("취소");
    } else if (q.contains("배송 완료") || q.contains("배송완료") || q.contains("받은") || q.contains("도착한")) {
      statuses.add("COMPLETED");
      label.add("배송 완료");
    } else if (q.contains("배송 중")
        || q.contains("배송중")
        || q.contains("진행 중")
        || q.contains("진행중")
        || q.contains("안 온")
        || q.contains("안온")) {
      statuses.addAll(ACTIVE);
      label.add("진행 중");
    }
    LocalDate from = null;
    LocalDate to = null;
    Matcher m = RECENT.matcher(q);
    if (q.contains("지난달") || q.contains("지난 달") || q.contains("저번 달") || q.contains("저번달")) {
      from = today.withDayOfMonth(1).minusMonths(1);
      to = today.withDayOfMonth(1);
      label.add(0, "지난달");
    } else if (q.contains("이번 달") || q.contains("이번달")) {
      from = today.withDayOfMonth(1);
      to = today.plusDays(1);
      label.add(0, "이번 달");
    } else if (q.contains("어제")) {
      from = today.minusDays(1);
      to = today;
      label.add(0, "어제");
    } else if (q.contains("오늘")) {
      from = today;
      to = today.plusDays(1);
      label.add(0, "오늘");
    } else if (m.find()) {
      int n = Integer.parseInt(m.group(1));
      String unit = m.group(2);
      if (n > 0 && n <= 365) {
        from =
            switch (unit) {
              case "일" -> today.minusDays(n - 1L);
              case "주" -> today.minusWeeks(n).plusDays(1);
              default -> today.minusMonths(n).plusDays(1);
            };
        to = today.plusDays(1);
        label.add(0, "최근 " + n + (unit.equals("달") ? "개월" : unit));
      }
    }
    return new OrderListQuery(
        List.copyOf(statuses),
        from == null ? null : from.atStartOfDay(SEOUL).toInstant(),
        to == null ? null : to.atStartOfDay(SEOUL).toInstant(),
        String.join(" · ", label));
  }
}
