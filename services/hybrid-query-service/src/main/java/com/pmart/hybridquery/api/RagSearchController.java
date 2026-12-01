package com.pmart.hybridquery.api;

import com.pmart.common.security.PmartPrincipal;
import com.pmart.common.web.ErrorCode;
import com.pmart.common.web.PmartException;
import com.pmart.hybridquery.application.ChatHistory;
import com.pmart.hybridquery.application.RagSearch;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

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

  /** 화면용 요청: 질문, (0.9.0) 이어 묻을 대화·앞 질문(앱이 보낸다 — 저장하지 않는다). */
  public record UserSearchRequest(
      @Nullable String question,
      @Nullable String sessionId,
      @Nullable List<String> previousQuestions,
      @Nullable String orderId) {}

  private final RagSearch search;
  private final ChatHistory history;
  private final ObjectMapper json;

  public RagSearchController(RagSearch search, ChatHistory history, ObjectMapper json) {
    this.search = search;
    this.history = history;
    this.json = json;
  }

  @PostMapping("/api/v1/rag-searches")
  public JsonNode searchForUser(@RequestBody UserSearchRequest req) {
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
    List<String> previous = req.previousQuestions() == null ? List.of() : req.previousQuestions();
    String sessionId =
        req.sessionId() == null || req.sessionId().isBlank() ? null : req.sessionId().strip();
    if (previous.size() > 3
        || previous.stream().anyMatch(q -> q == null || q.length() > 500)
        || (sessionId != null && sessionId.length() > 40)
        || (req.orderId() != null && req.orderId().length() > 64)) {
      throw new PmartException(
          ErrorCode.VALIDATION_FAILED.name(),
          HttpStatus.BAD_REQUEST,
          "previousQuestions(3개 이하, 각 500자 이하)·sessionId(40자 이하)를 확인하세요.",
          false,
          List.of());
    }
    PmartPrincipal p = PmartPrincipal.current().orElseThrow();
    if (sessionId != null && !history.owns(sessionId, p.subject())) {
      throw PmartException.notFound("CHAT_SESSION_NOT_FOUND", "대화가 없거나 지워졌습니다.");
    }
    boolean customer = "CUSTOMER".equals(scope);
    // 주문 질문의 범위도 토큰 주체로만(ADR-0103 E-1) — 요청 본문에는 범위 칸이 없다
    RagSearch.Asker who = new RagSearch.Asker(customer, p.subject(), p.roles(), p.centerScope());
    String docQuery = ChatHistory.followUpQuery(question, previous);
    String orderId =
        req.orderId() == null || req.orderId().isBlank() ? null : req.orderId().strip();
    // 주문 건 문의(2026-12-01): 고른 주문이 있으면 그 주문 하나로 — 범위는 같은 토큰 주체 규칙
    RagSearch.Result r =
        orderId == null
            ? search.searchFor(who, question, docQuery)
            : search.searchForOrder(who, question, docQuery, orderId);
    // 고객 질문은 기록하지 않는다(2026-12-01 사용자 "추천대로해줘" — 고객앱은 대화 이력·다시 보기를 쓰지 않는다)
    ChatHistory.Recorded rec =
        customer
            ? new ChatHistory.Recorded(null, null)
            : history.record(p.subject(), false, sessionId, r);
    ObjectNode out = (ObjectNode) json.valueToTree(r);
    out.put("answerId", rec.answerId());
    out.put("sessionId", rec.sessionId());
    return out;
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
