package com.pmart.ragquery.api;

import com.pmart.common.security.PmartPrincipal;
import com.pmart.common.web.ErrorCode;
import com.pmart.common.web.PmartException;
import com.pmart.ragquery.api.generated.HistoryApi;
import com.pmart.ragquery.api.generated.model.ListRagChatSessions200Response;
import com.pmart.ragquery.api.generated.model.ListRagQuestionHistory200Response;
import com.pmart.ragquery.api.generated.model.RagAnswerRecord;
import com.pmart.ragquery.api.generated.model.RagAnswerRecordCitationsInner;
import com.pmart.ragquery.api.generated.model.RagChatSession;
import com.pmart.ragquery.api.generated.model.RagChatSessionSummary;
import com.pmart.ragquery.api.generated.model.RagHistoryItem;
import com.pmart.ragquery.infrastructure.ChatHistoryStore;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.jspecify.annotations.Nullable;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

/** 채팅 이력·질문 기록·답변 다시 보기(BR-115 ①②, 2026-12-01). 직원·회원 고객 모두, **본인 것만**(토큰 주체) — 남의 것은 404. */
@RestController
public class HistoryController implements HistoryApi {

  private final ChatHistoryStore store;

  public HistoryController(ChatHistoryStore store) {
    this.store = store;
  }

  static String owner() {
    PmartPrincipal p = PmartPrincipal.current().orElse(null);
    if (p == null
        || !(p.type() == PmartPrincipal.PrincipalType.OPERATOR
            || p.type() == PmartPrincipal.PrincipalType.CUSTOMER)) {
      throw new PmartException(ErrorCode.FORBIDDEN, "직원이나 회원 고객만 볼 수 있습니다.");
    }
    return p.subject();
  }

  private static PmartException sessionNotFound() {
    return PmartException.notFound("CHAT_SESSION_NOT_FOUND", "대화가 없거나 지워졌습니다.");
  }

  @Override
  public ResponseEntity<ListRagChatSessions200Response> listRagChatSessions() {
    String me = owner();
    return ResponseEntity.ok(
        new ListRagChatSessions200Response()
            .items(
                store.sessions(me, 50).stream()
                    .map(
                        s ->
                            new RagChatSessionSummary()
                                .sessionId(s.sessionId())
                                .title(s.title())
                                .questionCount(s.questionCount())
                                .createdAt(at(s.createdAt()))
                                .lastAskedAt(at(s.lastAskedAt())))
                    .toList()));
  }

  @Override
  public ResponseEntity<RagChatSession> getRagChatSession(String sessionId) {
    String me = owner();
    ChatHistoryStore.Session s =
        store.session(sessionId, me).orElseThrow(HistoryController::sessionNotFound);
    return ResponseEntity.ok(
        new RagChatSession()
            .sessionId(s.sessionId())
            .createdAt(at(s.createdAt()))
            .lastAskedAt(at(s.lastAskedAt()))
            .messages(
                store.answersOf(sessionId, me).stream().map(HistoryController::record).toList()));
  }

  @Override
  public ResponseEntity<Void> deleteRagChatSession(
      String sessionId, String idempotencyKey, String xSourceSystem) {
    if (!store.delete(sessionId, owner())) {
      throw sessionNotFound();
    }
    return ResponseEntity.noContent().build();
  }

  @Override
  public ResponseEntity<ListRagQuestionHistory200Response> listRagQuestionHistory(
      @Nullable Integer size) {
    String me = owner();
    return ResponseEntity.ok(
        new ListRagQuestionHistory200Response()
            .items(
                store.history(me, size == null ? 30 : size).stream()
                    .map(
                        a ->
                            new RagHistoryItem()
                                .answerId(a.answerId())
                                .sessionId(a.sessionId())
                                .exit(RagHistoryItem.ExitEnum.fromValue(a.exit()))
                                .answerPreview(a.answerPreview())
                                .citationCount(a.citationCount())
                                .askedAt(at(a.askedAt())))
                    .toList()));
  }

  @Override
  public ResponseEntity<RagAnswerRecord> getRagAnswer(String answerId) {
    return ResponseEntity.ok(
        record(
            store
                .answer(answerId, owner())
                .orElseThrow(
                    () -> PmartException.notFound("ANSWER_NOT_FOUND", "답 기록이 없거나 지워졌습니다."))));
  }

  static RagAnswerRecord record(ChatHistoryStore.Answer a) {
    return new RagAnswerRecord()
        .answerId(a.answerId())
        .sessionId(a.sessionId())
        .exit(RagAnswerRecord.ExitEnum.fromValue(a.exit()))
        .answer(a.answer())
        .citations(
            a.citations().stream()
                .map(
                    c ->
                        new RagAnswerRecordCitationsInner()
                            .documentId(c.documentId())
                            .sectionPath(c.sectionPath())
                            .heading(c.heading())
                            .documentType(c.documentType())
                            .content(c.content()))
                .toList())
        .orderIds(a.orderIds())
        .ordersAsOf(a.ordersAsOf() == null ? null : at(a.ordersAsOf()))
        .askedAt(at(a.askedAt()));
  }

  static OffsetDateTime at(Instant i) {
    return OffsetDateTime.ofInstant(i, ZoneOffset.UTC);
  }
}
