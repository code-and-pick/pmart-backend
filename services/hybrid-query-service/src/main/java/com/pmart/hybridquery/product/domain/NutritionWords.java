package com.pmart.hybridquery.product.domain;

import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * 검색어 안의 영양 강조 낱말(지시서 1011 §6.2, 2026-12-01) — "저당 과자"의 "저당"을 기존 영양 필터(nutrition.저당 — 정책 기준값
 * pmart.search.nutrition.*, 원천 nutrition 값으로만 판정)로 바꾸고 검색어에서 뗀다. 낱말 전체가 같을 때만(저당·저나트륨·고단백). 영양 값이
 * 없는 상품은 필터에 걸리지 않는다(모름 — "저당"으로 보지 않음). AI 꼬리표로 판정하지 않는다.
 */
public final class NutritionWords {

  public record Parsed(@Nullable String query, List<String> options) {}

  private NutritionWords() {}

  public static Parsed parse(@Nullable String q) {
    if (q == null || q.isBlank()) {
      return new Parsed(q, List.of());
    }
    List<String> keep = new ArrayList<>();
    List<String> options = new ArrayList<>();
    for (String t : q.strip().split("\s+")) {
      if (LabelRules.NUTRITION_OPTIONS.contains(t)) {
        if (!options.contains(t)) {
          options.add(t);
        }
      } else {
        keep.add(t);
      }
    }
    if (options.isEmpty()) {
      return new Parsed(q, List.of());
    }
    return new Parsed(keep.isEmpty() ? null : String.join(" ", keep), List.copyOf(options));
  }
}
