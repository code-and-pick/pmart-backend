package com.pmart.hybridquery.application;

import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 상담 도우미 설정(BR-115 ⑤, ADR-0093 — 옛 ai-assistant {@code pmart.assistant.consult-guide} 값을 그대로 옮김).
 * 문서 구성이 바뀌면 설정만 고친다.
 *
 * @param roles 쓸 수 있는 역할(기본 CS_AGENT·OPERATOR_ADMIN)
 * @param identityQuery 본인 확인 절 검색어(1위 하나)
 * @param perQuery 검색어마다 고르는 조각 수
 * @param maxPolicies 정책 근거 최대 개수
 * @param categories 문의 종류 → 검색어(없는 종류는 OTHER)
 * @param orderStatuses 주문 상태 → 더할 검색어
 */
@ConfigurationProperties("pmart.rag-query.consult-guide")
public record ConsultGuideProperties(
    @Nullable List<String> roles,
    @Nullable String identityQuery,
    int perQuery,
    int maxPolicies,
    @Nullable Map<String, List<String>> categories,
    @Nullable Map<String, List<String>> orderStatuses) {

  public ConsultGuideProperties {
    roles =
        roles == null || roles.isEmpty()
            ? List.of("CS_AGENT", "OPERATOR_ADMIN")
            : List.copyOf(roles);
    identityQuery = identityQuery == null ? "" : identityQuery;
    perQuery = perQuery <= 0 ? 2 : perQuery;
    maxPolicies = maxPolicies <= 0 ? 6 : maxPolicies;
    categories = categories == null ? Map.of() : Map.copyOf(categories);
    orderStatuses = orderStatuses == null ? Map.of() : Map.copyOf(orderStatuses);
  }
}
