package com.pmart.product.content.domain;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 게시 콘텐츠 notices 의 "원재료명 및 함량:" 줄 → 원재료 순서 목록(2026-12-01 — 상품 검색 알레르기 질의 순서, 사용자 "성분 종류에서 제일 앞에 오는게
 * 많은 함량"). 식품 표시기준상 원재료명은 많이 쓴 순서로 적으므로 앞일수록 많이 들어간 것으로 본다.
 *
 * <ul>
 *   <li>괄호 밖 쉼표로만 나눈다 — ()·[] 안의 쉼표는 하위 원재료("밀가루(밀/미국산, 호주산)" 는 한 항목). 괄호 안 글은 항목에 그대로 둔다(땅콩버터(땅콩
 *       90%) 처럼 하위 원재료도 찾게).
 *   <li>끝의 "등"·마침표는 뺀다. 항목은 최대 {@value #MAX_ITEMS} 개·항목마다 {@value #MAX_CHARS} 자.
 *   <li>줄이 없으면 빈 목록 — 지어내지 않는다. 알레르기 판정은 표시 칸(allergens)이 정본이고, 이 목록은 순서 신호로만 쓴다.
 * </ul>
 */
public final class IngredientRules {

  static final int MAX_ITEMS = 30;
  static final int MAX_CHARS = 100;
  private static final Pattern LABEL = Pattern.compile("^\\s*원재료명(\\s*및\\s*함량)?\\s*[:：]");

  private IngredientRules() {}

  public static List<String> of(List<String> notices) {
    for (String n : notices) {
      if (n != null && LABEL.matcher(n).find()) {
        return split(LABEL.matcher(n).replaceFirst(""));
      }
    }
    return List.of();
  }

  static List<String> split(String value) {
    List<String> out = new ArrayList<>();
    StringBuilder cur = new StringBuilder();
    int depth = 0;
    for (char ch : value.toCharArray()) {
      if (ch == '(' || ch == '[' || ch == '（') {
        depth++;
      } else if ((ch == ')' || ch == ']' || ch == '）') && depth > 0) {
        depth--;
      }
      if (ch == ',' && depth == 0) {
        add(out, cur.toString());
        cur.setLength(0);
      } else {
        cur.append(ch);
      }
    }
    add(out, cur.toString());
    return List.copyOf(out.size() > MAX_ITEMS ? out.subList(0, MAX_ITEMS) : out);
  }

  private static void add(List<String> out, String raw) {
    String s = raw.strip().replaceAll("[.。]+$", "").strip();
    if (s.endsWith(" 등")) {
      s = s.substring(0, s.length() - 2).strip();
    } else if (s.equals("등")) {
      s = "";
    }
    if (s.isEmpty()) {
      return;
    }
    out.add(s.length() > MAX_CHARS ? s.substring(0, MAX_CHARS) : s);
  }
}
