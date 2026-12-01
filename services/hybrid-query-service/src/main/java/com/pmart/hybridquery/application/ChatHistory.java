package com.pmart.hybridquery.application;

import com.pmart.hybridquery.domain.SearchHit;
import com.pmart.hybridquery.infrastructure.ChatHistoryStore;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * 채팅 이력·답변 다시 보기(BR-115 ①②, 2026-12-01 — 사용자 "응 그렇게해줘": 보존 14일, 질문 원문 저장 안 함). 화면용 질문의 답을 기록하고, 이어
 * 묻기 검색 문장을 만들고, 보존 기간이 지난 대화를 지운다. 주문 답은 주문 ID·그때 시각만 남긴다.
 */
@Configuration
@EnableScheduling
public class ChatHistory {

  private static final Logger log = LoggerFactory.getLogger(ChatHistory.class);
  static final int CITATION_CHARS = 1000;
  static final int PREVIEW_CHARS = 120;
  static final int TITLE_CHARS = 60;

  /** 기록 결과(실패면 둘 다 null — 답은 그대로 준다). */
  public record Recorded(@Nullable String answerId, @Nullable String sessionId) {}

  private final ChatHistoryStore store;
  private final Clock clock;
  private final Duration retention;

  public ChatHistory(
      ChatHistoryStore store,
      ObjectProvider<Clock> clock,
      @Value("${pmart.rag-query.history.retention:P14D}") Duration retention) {
    this.store = store;
    this.clock = clock.getIfAvailable(Clock::systemUTC);
    this.retention = retention;
  }

  /** 이어 묻기 검색 문장: 앞 질문 중 마지막 하나를 앞에 붙인다(문서 검색에만 — 주문 질문 판별은 지금 질문만). 저장하지 않는다. */
  public static String followUpQuery(String question, @Nullable List<String> previous) {
    if (previous == null || previous.isEmpty()) {
      return question;
    }
    String last = previous.get(previous.size() - 1);
    if (last == null || last.isBlank()) {
      return question;
    }
    return last.strip() + " " + question;
  }

  /** 이 주인의 대화인지(이어 묻기 전에 — 아니면 404). */
  public boolean owns(String sessionId, String owner) {
    return store.owns(sessionId, owner);
  }

  /** 답 하나를 기록한다. DB 장애는 답을 막지 않는다(null 을 돌려준다). */
  public Recorded record(
      String owner, boolean customer, @Nullable String sessionId, RagSearch.Result r) {
    String answerId = "ans-" + UUID.randomUUID();
    boolean fresh = sessionId == null;
    String sid = fresh ? "chs-" + UUID.randomUUID() : sessionId;
    try {
      store.record(
          owner, customer ? "CUSTOMER" : "OPERATOR", fresh, title(r), toAnswer(answerId, sid, r));
      return new Recorded(answerId, sid);
    } catch (RuntimeException e) {
      log.warn("RAG 답 기록 실패(답은 그대로 준다): {}", e.toString());
      return new Recorded(null, null);
    }
  }

  ChatHistoryStore.Answer toAnswer(String answerId, String sessionId, RagSearch.Result r) {
    List<ChatHistoryStore.Citation> cites =
        r.evidence().stream().map(ChatHistory::citation).toList();
    List<String> orderIds =
        r.orders() == null
            ? List.of()
            : r.orders().items().stream().map(RagSearch.OrderCard::orderId).toList();
    Instant asOf = null;
    if (r.orders() != null && r.orders().asOf() != null) {
      try {
        asOf = Instant.parse(r.orders().asOf());
      } catch (RuntimeException ignored) {
        // 형식이 다르면 비운다
      }
    }
    return new ChatHistoryStore.Answer(
        answerId,
        sessionId,
        r.exit().name(),
        r.answer(),
        clip(r.answer(), PREVIEW_CHARS),
        cites,
        cites.size(),
        orderIds,
        asOf,
        clock.instant());
  }

  /** 대화 제목: 답 앞부분 → 첫 근거 제목 → 주문 답이면 "주문 문의". */
  static @Nullable String title(RagSearch.Result r) {
    if (r.answer() != null && !r.answer().isBlank()) {
      return clip(r.answer(), TITLE_CHARS);
    }
    if (r.exit() == RagSearch.Exit.ORDER) {
      return "주문 문의";
    }
    if (!r.evidence().isEmpty()) {
      SearchHit h = r.evidence().get(0);
      String t = h.heading() == null || h.heading().isBlank() ? h.sectionPath() : h.heading();
      return clip(t, TITLE_CHARS);
    }
    return null;
  }

  static ChatHistoryStore.Citation citation(SearchHit h) {
    return new ChatHistoryStore.Citation(
        h.documentId(),
        h.sectionPath(),
        h.heading(),
        h.documentType(),
        clip(h.content(), CITATION_CHARS));
  }

  static @Nullable String clip(@Nullable String s, int max) {
    if (s == null) {
      return null;
    }
    String t = s.strip();
    return t.length() <= max ? t : t.substring(0, max);
  }

  /** 보존 기간(기본 14일 — 사용자 결정)이 지난 대화를 지운다. 하루 한 번, 새벽 4시 10분(서울). */
  @Scheduled(cron = "${pmart.rag-query.history.purge-cron:0 10 4 * * *}", zone = "Asia/Seoul")
  public void purge() {
    try {
      int n = store.purgeBefore(clock.instant().minus(retention));
      if (n > 0) {
        log.info("RAG 대화 기록 보존 기간 지남 → {}개 지움(보존 {})", n, retention);
      }
    } catch (RuntimeException e) {
      log.warn("RAG 대화 기록 정리 실패: {}", e.toString());
    }
  }
}
