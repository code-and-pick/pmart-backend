package com.pmart.hybridquery.domain;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 주문 검색 접근 범위 — 토큰 주체로만 만든다(요청 본문의 범위 값은 받지 않는다, 단계 C 설계 §2). 2026-11-30 사용자 결정(역할별 표):
 *
 * <ul>
 *   <li>회원 고객: 자기 주문(access.customerId = 토큰 계정) 중 visibility VISIBLE 만.
 *   <li>CS_AGENT·OPERATOR_ADMIN: 모든 주문(숨김·주인 미확정 포함 — 운영 역할).
 *   <li>MFC_SUPERVISOR·MFC_WORKER: 토큰 담당 센터의 주문만(담당 센터가 없으면 불가).
 *   <li>그 밖 역할(MD·RIDER_OPS·HR_ADMIN …): 주문 질문 불가 — 문서 검색만.
 * </ul>
 *
 * 만든 필터는 주문 검색의 모든 질의에 붙인다. 필터를 만들 수 없으면 주문을 찾지 않는다.
 */
public final class OrderScope {

  static final Set<String> ALL_ORDERS = Set.of("CS_AGENT", "OPERATOR_ADMIN");
  static final Set<String> CENTER_ORDERS = Set.of("MFC_SUPERVISOR", "MFC_WORKER");

  private OrderScope() {}

  /**
   * @return ES bool filter 절들(빈 목록 = 전체), 주문 질문을 못 하면 빈 값
   */
  public static Optional<List<Map<String, Object>>> filter(
      boolean customer, String subject, List<String> roles, List<String> centers) {
    if (customer) {
      if (subject == null || subject.isBlank()) {
        return Optional.empty();
      }
      return Optional.of(
          List.of(
              Map.of("term", Map.of("access.customerId", subject)),
              Map.of("term", Map.of("visibility", "VISIBLE"))));
    }
    if (roles.stream().anyMatch(ALL_ORDERS::contains)) {
      return Optional.of(List.of());
    }
    if (roles.stream().anyMatch(CENTER_ORDERS::contains)) {
      List<String> c = centers.stream().filter(s -> s != null && !s.isBlank()).toList();
      if (c.isEmpty()) {
        return Optional.empty();
      }
      return Optional.of(List.of(Map.of("terms", Map.of("access.centerIds", c))));
    }
    return Optional.empty();
  }
}
