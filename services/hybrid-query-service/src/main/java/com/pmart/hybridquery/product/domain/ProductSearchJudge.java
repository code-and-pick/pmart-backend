package com.pmart.hybridquery.product.domain;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * 상품 검색 충분성 판정(ADR-0104 초안, 지시서 §6.2 — 2026-11-30 사용자 "응"). ES 키워드 결과만 보고 CPU 규칙으로 정한다(LLM 없음).
 * 충분하면 검색어 임베딩·kNN 을 부르지 않는다. 문서용 판정값(0.7·0.1·0.58)을 쓰지 않는다 — 기준값은 상품 평가셋으로 정한 설정값.
 *
 * <ul>
 *   <li>검색어 낱말(공백으로 나눔)이 상품명에 <b>모두</b> 있어야 "맞음"(공백·대소문자 무시 — "제로콜라" ↔ "제로 콜라"). "매운 라면"에서 "라면"만 맞는
 *       상품은 맞음이 아니다.
 *   <li>충분 = 결과가 있고, 1위가 맞음이고, 상위 {@code topK} 개 중 맞음 비율이 {@code minRatio} 이상. 점수 차(top1/top2)는 보지
 *       않는다 — 여러 상품이 모두 적절하면 점수가 비슷한 것이 정상이다.
 *   <li>결과 수만으로 충분하다고 하지 않는다. 꼬리표(aiTags)·설명으로만 맞은 상품은 맞음으로 세지 않는다(상품명이 정본).
 * </ul>
 */
public final class ProductSearchJudge {

  /** 판정 결과와 사유(지표·기록용). */
  public enum Reason {
    /** 충분 — ES 에서 끝. */
    NAME_MATCH,
    /** 결과 없음. */
    NO_RESULTS,
    /** 1위 상품명에 검색어 낱말이 다 있지 않음. */
    TOP1_PARTIAL,
    /** 상위 결과 중 맞는 비율이 기준 미만. */
    LOW_RATIO
  }

  public record Verdict(boolean sufficient, Reason reason, int matched, int considered) {}

  private ProductSearchJudge() {}

  public static Verdict judge(String query, List<String> topNames, int topK, double minRatio) {
    return judge(query, topNames, topK, minRatio, java.util.Map.of());
  }

  /**
   * @param synonyms 낱말 → 같은 묶음의 다른 낱말(검색 동의어 규칙 — 2026-12-01 사용자 계란 "(가-2)"). 검색어 낱말이 상품명에 없어도 같은
   *     묶음의 낱말이 있으면 맞음("달걀" ↔ 이름 "계란"). 비교는 공백·대소문자 무시
   */
  public static Verdict judge(
      String query,
      List<String> topNames,
      int topK,
      double minRatio,
      java.util.Map<String, List<String>> synonyms) {
    List<String> words =
        Arrays.stream(query.toLowerCase(Locale.ROOT).trim().split("\\s+"))
            .filter(w -> !w.isEmpty())
            .toList();
    if (topNames.isEmpty() || words.isEmpty()) {
      return new Verdict(false, Reason.NO_RESULTS, 0, 0);
    }
    int considered = Math.min(Math.max(1, topK), topNames.size());
    int matched = 0;
    for (int i = 0; i < considered; i++) {
      if (matches(topNames.get(i), words, synonyms)) {
        matched++;
      } else if (i == 0) {
        return new Verdict(false, Reason.TOP1_PARTIAL, 0, considered);
      }
    }
    if ((double) matched / considered < minRatio) {
      return new Verdict(false, Reason.LOW_RATIO, matched, considered);
    }
    return new Verdict(true, Reason.NAME_MATCH, matched, considered);
  }

  static boolean matches(String name, List<String> words) {
    return matches(name, words, java.util.Map.of());
  }

  static boolean matches(
      String name, List<String> words, java.util.Map<String, List<String>> synonyms) {
    String compact = compact(name);
    for (String w : words) {
      if (compact.contains(w)) {
        continue;
      }
      boolean viaSynonym = false;
      for (String alt : synonyms.getOrDefault(w, List.of())) {
        if (compact.contains(compact(alt))) {
          viaSynonym = true;
          break;
        }
      }
      if (!viaSynonym) {
        return false;
      }
    }
    return true;
  }

  private static String compact(String s) {
    return s.toLowerCase(Locale.ROOT).replaceAll("\\s+", "");
  }

  /** 동의어 규칙(묶음 낱말 목록들) → 낱말(공백 뺀 소문자) → 같은 묶음의 다른 낱말. */
  public static java.util.Map<String, List<String>> index(List<List<String>> groups) {
    java.util.Map<String, List<String>> out = new java.util.HashMap<>();
    for (List<String> g : groups) {
      for (String t : g) {
        List<String> others = new java.util.ArrayList<>(out.getOrDefault(compact(t), List.of()));
        for (String o : g) {
          if (!o.equals(t)) {
            others.add(o);
          }
        }
        out.put(compact(t), List.copyOf(others));
      }
    }
    return out;
  }
}
