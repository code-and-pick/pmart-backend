package com.pmart.hybridquery.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.pmart.hybridquery.domain.SearchHit;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 상담 도우미 근거 고르기(ADR-0093) — 검색어마다 앞 n 개, 겹침·본인 확인 조각 제외, 전체 상한, 없는 종류는 OTHER. */
class ConsultGuideTest {

  static SearchHit hit(String id) {
    return new SearchHit(id, "doc/" + id, "문서 > 절 " + id, "제목", "POLICY", 1.0, 1.0);
  }

  /** 2026-12-02 사용자 "1번": 절 없는 문서 첫머리 조각(제목·시행일뿐)은 건너뛰고 다음 후보로 채운다. */
  @Test
  void skipsDocumentPreambleAndFillsWithNext() {
    SearchHit preamble =
        new SearchHit(
            "pre",
            "customer/customer_app/10-not-received-misdelivery.md",
            "PMart 미수령·오배송 처리 안내",
            "PMart 미수령·오배송 처리 안내",
            null,
            1.0,
            1.0);
    Map<String, List<SearchHit>> results =
        Map.of("q1", List.of(preamble, hit("a"), hit("b"), hit("c")));
    var picked = ConsultGuide.pick(List.of("q1"), results::get, null, 2, 5);
    assertThat(picked.keySet()).containsExactly("a", "b");
    assertThat(ConsultGuide.preamble(preamble)).isTrue();
    assertThat(ConsultGuide.preamble(hit("a"))).isFalse();
  }

  @Test
  void picksPerQueryWithoutDuplicatesOrIdentityUpToMax() {
    Map<String, List<SearchHit>> results =
        Map.of(
            "q1", List.of(hit("ID"), hit("a"), hit("b"), hit("c")),
            "q2", List.of(hit("a"), hit("d"), hit("e")),
            "q3", List.of(hit("f"), hit("g")));
    var picked = ConsultGuide.pick(List.of("q1", "q2", "q3"), results::get, hit("ID"), 2, 5);
    assertThat(picked.keySet()).containsExactly("a", "b", "d", "e", "f");
  }

  @Test
  void unknownCategoryFallsBackToOther() {
    var cfg = Map.of("OTHER", List.of("기타 검색어"), "ORDER", List.of("주문 검색어"));
    assertThat(ConsultGuide.queriesFor(cfg, "ORDER")).containsExactly("주문 검색어");
    assertThat(ConsultGuide.queriesFor(cfg, "ACCOUNT")).containsExactly("기타 검색어");
  }
}
