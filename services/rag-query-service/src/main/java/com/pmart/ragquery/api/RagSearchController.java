package com.pmart.ragquery.api;

import com.pmart.common.security.PmartPrincipal;
import com.pmart.common.web.ErrorCode;
import com.pmart.common.web.PmartException;
import com.pmart.ragquery.application.RagSearch;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * 질문 하나를 ES-First 로 검색(ADR-0099).
 *
 * <ul>
 *   <li>{@code POST /api/v1/rag-searches} — 화면용(게이트웨이). 토큰 필수, **범위는 서버가 토큰 주체로 정한다**(직원 →
 *       OPERATOR, 회원 고객 → CUSTOMER, 그 밖 403). 요청의 범위는 받지 않는다.
 *   <li>{@code POST /api/v1/internal/rag-searches} — 서비스 간·평가용(게이트웨이에 없음, ADR-0026). 범위를 호출자가 준다.
 * </ul>
 */
@RestController
public class RagSearchController {

  /** 요청: 범위 OPERATOR·CUSTOMER, 질문. */
  public record SearchRequest(@Nullable String scope, @Nullable String question) {}

  /** 화면용 요청: 질문만. */
  public record UserSearchRequest(@Nullable String question) {}

  private final RagSearch search;

  public RagSearchController(RagSearch search) {
    this.search = search;
  }

  @PostMapping("/api/v1/rag-searches")
  public RagSearch.Result searchForUser(@RequestBody UserSearchRequest req) {
    String scope = scopeOf(PmartPrincipal.current().orElse(null));
    String question = req.question() == null ? "" : req.question().strip();
    if (question.isEmpty() || question.length() > 500) {
      throw new PmartException(
          ErrorCode.VALIDATION_FAILED.name(),
          HttpStatus.BAD_REQUEST,
          "question(500자 이하)이 필요합니다.",
          false,
          List.of());
    }
    PmartPrincipal p = PmartPrincipal.current().orElseThrow();
    // 주문 질문의 범위도 토큰 주체로만(ADR-0103 E-1) — 요청 본문에는 범위 칸이 없다
    return search.searchFor(
        new RagSearch.Asker("CUSTOMER".equals(scope), p.subject(), p.roles(), p.centerScope()),
        question);
  }

  /** 토큰 주체 → 검색 범위. 직원 문서는 직원 토큰으로만. */
  static String scopeOf(@Nullable PmartPrincipal principal) {
    if (principal != null && principal.type() == PmartPrincipal.PrincipalType.OPERATOR) {
      return "OPERATOR";
    }
    if (principal != null && principal.type() == PmartPrincipal.PrincipalType.CUSTOMER) {
      return "CUSTOMER";
    }
    throw new PmartException(
        ErrorCode.FORBIDDEN.name(),
        HttpStatus.FORBIDDEN,
        "직원이나 회원 고객만 질문할 수 있습니다.",
        false,
        List.of());
  }

  @PostMapping("/api/v1/internal/rag-searches")
  public RagSearch.Result search(@RequestBody SearchRequest req) {
    String scope = req.scope() == null ? "" : req.scope().strip().toUpperCase();
    if (!("OPERATOR".equals(scope) || "CUSTOMER".equals(scope))
        || req.question() == null
        || req.question().isBlank()
        || req.question().length() > 500) {
      throw new PmartException(
          ErrorCode.VALIDATION_FAILED.name(),
          HttpStatus.BAD_REQUEST,
          "scope(OPERATOR·CUSTOMER)와 question(500자 이하)이 필요합니다.",
          false,
          List.of());
    }
    return search.search(scope, req.question().strip());
  }
}
