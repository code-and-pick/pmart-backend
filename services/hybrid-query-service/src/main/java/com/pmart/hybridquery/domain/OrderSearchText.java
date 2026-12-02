package com.pmart.hybridquery.domain;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * 고객 주문내역 검색창 문장 이해(2026-12-02 사용자 "씽킹 들어가게 해" → "문장 이해 검색"). 모델 없이 규칙으로 — AI 상담 주문 목록 질문과 같은
 * 해석({@link QuestionIntent#listQuery})으로 상태·기간을 뽑고, 남은 낱말을 상품 낱말로 쓴다. 예: "지난달 취소된 아이스크림" → 상태
 * CANCELLED·기간 지난달·상품 "아이스크림". 모르는 표현은 조건을 만들지 않는다(상품 낱말로 남는다).
 *
 * @see QuestionIntent#listQuery(String, LocalDate)
 */
public final class OrderSearchText {

  /**
   * @param statuses 글에서 읽은 주문 상태(비면 조건 없음)
   * @param from 글에서 읽은 기간 시작(확정 시각, 포함) — null 이면 기간 낱말 없음
   * @param to 기간 끝(미포함)
   * @param keyword 상태·기간·군말을 뺀 상품 낱말(없으면 null)
   * @param label 화면용 해석 설명(예: "지난달 · 취소 · 아이스크림"), 아무 조건도 못 읽었으면 빈 문자열
   */
  public record Parsed(
      List<String> statuses,
      @Nullable Instant from,
      @Nullable Instant to,
      @Nullable String keyword,
      String label) {}

  /** 상태·기간 구(띄어 쓴 것 포함) — 먼저 통째로 지운다. */
  private static final List<String> PHRASES =
      List.of("배송 완료", "배송 중", "진행 중", "지난 달", "저번 달", "이번 달", "안 온", "안 받은", "못 받은");

  private static final Pattern RECENT =
      Pattern.compile("최근\\s*[0-9]{1,3}\\s*(일|주|개월|달)(\\s*(동안|간|안|내))?");

  /** 낱말 하나가 통째로 상태·기간·군말이면 지운다(끝에 붙는 "된·한·했던·건·거·들·의" 포함). */
  private static final Pattern DROP =
      Pattern.compile(
          "^(취소|배송완료|배송중|진행중|안온|지난달|저번달|이번달|어제|오늘|받은|도착한|완료|주문|주문내역|내역|목록|리스트|시킨|시켰던|"
              + "산|샀던|구매한|구매|것|거|들|전체|전부|모두|보여줘|보여|찾아줘|찾아|검색"
              // 구(배송 완료·진행 중 …)를 지운 뒤 홀로 남는 꼬리
              + "|된|한|했던|인|된거|한거)"
              + "(된|한|했던|했던거|건|거|것|들|의|에|에서|중)?$");

  /** 상품 낱말 끝의 목적격 조사(을·를)만 뗀다 — 다른 조사는 상품 이름일 수 있어 두지 않는다. */
  private static final Pattern OBJECT_PARTICLE = Pattern.compile("(.{2,})(을|를)$");

  private OrderSearchText() {}

  public static Parsed parse(String q, LocalDate today) {
    QuestionIntent.OrderListQuery lq = QuestionIntent.listQuery(q, today);
    String rest = q;
    for (String p : PHRASES) {
      rest = rest.replace(p, " ");
    }
    rest = RECENT.matcher(rest).replaceAll(" ");
    List<String> words = new ArrayList<>();
    for (String w : rest.strip().split("\\s+")) {
      if (w.isBlank() || DROP.matcher(w).matches()) {
        continue;
      }
      var m = OBJECT_PARTICLE.matcher(w);
      words.add(m.matches() ? m.group(1) : w);
    }
    String keyword = words.isEmpty() ? null : String.join(" ", words);
    List<String> label = new ArrayList<>();
    if (!lq.label().isBlank()) {
      label.add(lq.label());
    }
    if (keyword != null) {
      label.add(keyword);
    }
    return new Parsed(lq.statuses(), lq.from(), lq.to(), keyword, String.join(" · ", label));
  }
}
