package com.pmart.hybridquery.product.domain;

import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * 검색어 안의 가격 조건(지시서 1011 §6.2, 2026-12-01) — "매운 라면 3천 원 이하"의 "3천 원 이하"를 검증 가능한 가격 범위로 바꾸고 검색어에서 뗀다.
 * 가격의 뜻은 기존 계약(minPrice·maxPrice = 기본가)을 따른다 — 할인가로 바꾸지 않는다.
 *
 * <ul>
 *   <li>필수 조건만: 이하·까지·이내·아래(≤), 미만(<), 이상·부터·넘는(≥), 초과(>), "N원대", "A~B원". "저렴한·싼" 같은 취향은 조건으로 만들지
 *       않는다.
 *   <li>숫자: 3000·3,000·3천·1만·1만5천·2만 5천·5백.
 *   <li>모르는 표현·0원·뒤집힌 범위는 조건을 만들지 않고 검색어를 그대로 둔다(임의 값으로 거르지 않음).
 * </ul>
 */
public final class PriceCondition {

  /**
   * @param query 가격 조건을 뗀 검색어(남은 글자가 없으면 null)
   * @param text 뗀 원문 조각(예: "3천 원 이하")
   */
  public record Parsed(
      @Nullable String query, @Nullable Long min, @Nullable Long max, String text) {}

  /** 한 덩어리 금액: 숫자(쉼표) 또는 한글 단위 조합. 단위 없는 맨 숫자는 "원"이 붙을 때만. */
  static final String AMOUNT =
      "(?:[0-9][0-9,]*(?:\\.[0-9]+)?\\s*만(?:\\s*[0-9]+\\s*천)?(?:\\s*[0-9]+\\s*백)?"
          + "|[0-9][0-9,]*\\s*천(?:\\s*[0-9]+\\s*백)?"
          + "|[0-9][0-9,]*\\s*백"
          + "|만(?:\\s*[0-9]+\\s*천)?|천"
          + "|[0-9][0-9,]*)";

  static final Pattern RANGE =
      Pattern.compile(
          "(" + AMOUNT + ")\\s*원?\\s*(?:~|-|에서)\\s*(" + AMOUNT + ")\\s*원(?:\\s*(?:사이|까지))?");
  static final Pattern BAND = Pattern.compile("(" + AMOUNT + ")\\s*원\\s*대");
  static final Pattern BOUND =
      Pattern.compile(
          "(" + AMOUNT + ")\\s*원\\s*(이하|까지|이내|아래|미만|이상|부터|넘는|초과|보다\\s*싼|보다\\s*비싼|안\\s*넘는|안쪽)");

  private PriceCondition() {}

  /** 가격 조건이 없으면 query 그대로·min/max null. */
  public static Parsed parse(@Nullable String q) {
    if (q == null || q.isBlank()) {
      return new Parsed(q, null, null, "");
    }
    Matcher m = RANGE.matcher(q);
    if (m.find()) {
      Long a = amount(m.group(1));
      Long b = amount(m.group(2));
      if (a != null && b != null && a > 0 && a <= b) {
        return cut(q, m, a, b);
      }
      return new Parsed(q, null, null, "");
    }
    m = BAND.matcher(q);
    if (m.find()) {
      Long a = amount(m.group(1));
      if (a != null && a > 0) {
        long step = a >= 10_000 ? 10_000 : a >= 1_000 ? 1_000 : 100;
        long lo = a / step * step;
        return cut(q, m, lo, lo + step - 1);
      }
      return new Parsed(q, null, null, "");
    }
    m = BOUND.matcher(q);
    if (m.find()) {
      Long a = amount(m.group(1));
      if (a == null || a <= 0) {
        return new Parsed(q, null, null, "");
      }
      String op = m.group(2).replaceAll("\\s+", "");
      return switch (op) {
        case "이하", "까지", "이내", "아래", "안넘는", "안쪽", "보다싼" -> cut(q, m, null, a);
        case "미만" -> cut(q, m, null, a - 1);
        case "초과", "보다비싼" -> cut(q, m, a + 1, null);
        default -> cut(q, m, a, null); // 이상·부터·넘는
      };
    }
    return new Parsed(q, null, null, "");
  }

  private static Parsed cut(String q, Matcher m, @Nullable Long min, @Nullable Long max) {
    String rest =
        (q.substring(0, m.start()) + " " + q.substring(m.end())).replaceAll("\\s+", " ").strip();
    // 조각 앞뒤에 남은 이음말("…짜리", "가격", "에") 정리
    rest =
        rest.replaceAll("^(짜리|가격|에|로|으로)\\s*", "").replaceAll("\\s*(짜리|가격|의|에|로|으로)$", "").strip();
    return new Parsed(rest.isEmpty() ? null : rest, min, max, m.group().strip());
  }

  /** 금액 글자 → 원. 읽을 수 없으면 null. */
  static @Nullable Long amount(String s) {
    String t = s.replaceAll("[\\s,]", "");
    if (t.isEmpty()) {
      return null;
    }
    try {
      if (t.matches("[0-9]+(\\.[0-9]+)?")) {
        return (long) Double.parseDouble(t);
      }
      long total = 0;
      Matcher man = Pattern.compile("^([0-9]+(?:\\.[0-9]+)?)?만").matcher(t);
      if (man.find()) {
        double n = man.group(1) == null ? 1 : Double.parseDouble(man.group(1));
        total += (long) (n * 10_000);
        t = t.substring(man.end());
      }
      Matcher cheon = Pattern.compile("^([0-9]+)?천").matcher(t);
      if (cheon.find()) {
        total += (cheon.group(1) == null ? 1 : Long.parseLong(cheon.group(1))) * 1_000;
        t = t.substring(cheon.end());
      }
      Matcher baek = Pattern.compile("^([0-9]+)?백").matcher(t);
      if (baek.find()) {
        total += (baek.group(1) == null ? 1 : Long.parseLong(baek.group(1))) * 100;
        t = t.substring(baek.end());
      }
      return t.isEmpty() && total > 0 ? total : null;
    } catch (NumberFormatException e) {
      return null;
    }
  }
}
