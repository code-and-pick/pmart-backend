package com.pmart.hybridquery.domain;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * 질문이 "내 주문 상태" 질문인지 가르는 규칙(ADR-0103 E-1, 2026-11-30 사용자 결정 — 규칙으로 가르고 아니면 문서로). 모델을 부르지 않는다.
 *
 * <ul>
 *   <li>화면 주문번호(숫자 8자리, 0 으로 시작하지 않음)가 있으면 주문 질문(고객·직원).
 *   <li>고객: 주문 낱말(주문·배송·배달·도착·시킨 …)과 상태·때 낱말(언제·어디·왔·됐·상태 …)이 함께 있고, 방법·정책 낱말(어떻게·방법·가능·정책 …)이 없으면
 *       주문 질문 — "주문 취소는 어떻게 해요?" 는 문서 질문.
 *   <li>직원: 주문번호가 있을 때만(센터·전체 주문을 번호 없이 찾지 않는다).
 * </ul>
 *
 * 규칙은 평가 질문으로 다듬는다(질문 원문은 로그에 남기지 않는다).
 */
public final class OrderQuestion {

  /**
   * @param orderNumber 질문에 있던 화면 주문번호(없으면 null)
   */
  public record Route(boolean order, @Nullable String orderNumber) {
    static final Route DOC = new Route(false, null);
  }

  static final Pattern ORDER_NUMBER = Pattern.compile("(?<![0-9])([1-9][0-9]{7})(?![0-9])");
  static final List<String> ORDER_WORDS =
      List.of("주문", "배송", "배달", "도착", "택배", "시킨", "시켰", "산 거", "산거", "구매한", "주문한");
  static final List<String> STATE_WORDS =
      List.of(
          "언제", "어디", "어디쯤", "왔", "와요", "오나", "오나요", "와?", "됐", "되었", "상태", "출발", "받았", "안 와", "안와",
          "늦", "몇 시", "몇시", "도착했", "취소됐", "취소 됐", "환불됐", "확인");
  static final List<String> HOW_WORDS =
      List.of("어떻게", "방법", "가능한", "가능해", "할 수 있", "정책", "규정", "기준", "얼마나 걸", "되나요", "하나요", "수수료");

  private OrderQuestion() {}

  /**
   * @param customer 회원 고객 범위인가(아니면 직원)
   */
  public static Route route(String question, boolean customer) {
    String q = question == null ? "" : question;
    Matcher m = ORDER_NUMBER.matcher(q);
    if (m.find()) {
      return new Route(true, m.group(1));
    }
    if (!customer) {
      return Route.DOC;
    }
    boolean orderWord = ORDER_WORDS.stream().anyMatch(q::contains);
    boolean stateWord = STATE_WORDS.stream().anyMatch(q::contains);
    boolean howWord = HOW_WORDS.stream().anyMatch(q::contains);
    return orderWord && stateWord && !howWord ? new Route(true, null) : Route.DOC;
  }

  /**
   * 주문을 이미 고른 질문(주문 건 문의, 2026-12-01): 주문 낱말 없이도 상태·때 낱말이 있고 방법·정책 낱말이 없으면 주문 질문("언제 와요?"). 직원·고객
   * 같게.
   */
  public static boolean aboutPickedOrder(String question) {
    String q = question == null ? "" : question;
    return STATE_WORDS.stream().anyMatch(q::contains) && HOW_WORDS.stream().noneMatch(q::contains);
  }
}
