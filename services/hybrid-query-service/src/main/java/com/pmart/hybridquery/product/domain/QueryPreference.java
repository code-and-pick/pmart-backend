package com.pmart.hybridquery.product.domain;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * 검색어 안의 취향·평가 낱말(지시서 1011 §6.2·§8.1, 2026-12-01) — "저렴한 라면"의 "저렴한"은 상품을 거르는 조건이 아니다. 키워드 필수 낱말로 두면
 * 상품명에 없어 결과가 0이 되므로 검색어에서 뗀다. 정렬을 몰래 바꾸지 않는다(가격 낮은 순으로 바꾸는 것은 업무 결정 — 하지 않음).
 *
 * <p>낱말 전체가 목록과 같을 때만 뗀다("싼타페" 같은 이름 조각은 그대로). 다 떼면 빈 검색어가 되므로 그때는 원래 검색어를 둔다.
 */
public final class QueryPreference {

  static final Set<String> WORDS =
      Set.of(
          "저렴한", "저렴하고", "저렴하게", "값싼", "싼", "싸고", "가성비", "가성비좋은", "좋은", "맛있는", "맛난", "맛있고", "인기",
          "인기있는", "인기많은", "추천", "추천해줘", "추천해", "베스트", "괜찮은", "유명한", "질좋은");

  /**
   * @param query 뗀 검색어
   * @param removed 뗀 낱말(없으면 빈 목록)
   */
  public record Stripped(@Nullable String query, List<String> removed) {}

  private QueryPreference() {}

  public static Stripped strip(@Nullable String q) {
    if (q == null || q.isBlank()) {
      return new Stripped(q, List.of());
    }
    List<String> keep = new ArrayList<>();
    List<String> removed = new ArrayList<>();
    for (String t : q.strip().split("\\s+")) {
      if (WORDS.contains(t)) {
        removed.add(t);
      } else {
        keep.add(t);
      }
    }
    if (removed.isEmpty() || keep.isEmpty()) {
      return new Stripped(q, List.of());
    }
    return new Stripped(String.join(" ", keep), List.copyOf(removed));
  }
}
