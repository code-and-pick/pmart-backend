package com.pmart.hybridquery.infrastructure;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * 채팅 이력·답 기록(BR-115 ①②, rag_query_service V2). 질문 원문은 없다. 모든 읽기·지우기는 주인(토큰 주체)으로 거른다 — 남의 것은 "없음"과
 * 같게 보인다.
 */
@Repository
public class ChatHistoryStore {

  /** 근거 한 줄(본문은 최대 1000자). */
  public record Citation(
      String documentId,
      String sectionPath,
      @Nullable String heading,
      @Nullable String documentType,
      @Nullable String content) {}

  /** 답 기록 한 줄. */
  public record Answer(
      String answerId,
      String sessionId,
      String exit,
      @Nullable String answer,
      @Nullable String answerPreview,
      List<Citation> citations,
      int citationCount,
      List<String> orderIds,
      @Nullable Instant ordersAsOf,
      Instant askedAt) {}

  /** 대화 한 줄. */
  public record Session(
      String sessionId,
      @Nullable String title,
      int questionCount,
      Instant createdAt,
      Instant lastAskedAt) {}

  private static final TypeReference<List<Citation>> CITATIONS = new TypeReference<>() {};
  private static final TypeReference<List<String>> STRINGS = new TypeReference<>() {};

  private final JdbcTemplate jdbc;
  private final ObjectMapper json;

  public ChatHistoryStore(JdbcTemplate jdbc, ObjectMapper json) {
    this.jdbc = jdbc;
    this.json = json;
  }

  /** 이 주인의 대화가 있으면 true. */
  public boolean owns(String sessionId, String owner) {
    Integer n =
        jdbc.queryForObject(
            "SELECT COUNT(*) FROM rag_chat_session WHERE session_id = ? AND owner_subject = ?",
            Integer.class,
            sessionId,
            owner);
    return n != null && n > 0;
  }

  /** 답 하나를 기록한다. 대화가 없으면 만들고(제목 = title), 있으면 마지막 질문 시각을 옮긴다. */
  @Transactional
  public void record(
      String owner, String ownerType, boolean newSession, @Nullable String title, Answer a) {
    Timestamp at = Timestamp.from(a.askedAt());
    if (newSession) {
      jdbc.update(
          "INSERT INTO rag_chat_session (session_id, owner_subject, owner_type, title, created_at,"
              + " last_asked_at) VALUES (?,?,?,?,?,?)",
          a.sessionId(),
          owner,
          ownerType,
          title,
          at,
          at);
    } else {
      jdbc.update(
          "UPDATE rag_chat_session SET last_asked_at = ?, title = COALESCE(title, ?) WHERE"
              + " session_id = ? AND owner_subject = ?",
          at,
          title,
          a.sessionId(),
          owner);
    }
    jdbc.update(
        "INSERT INTO rag_answer (answer_id, session_id, owner_subject, exit, answer,"
            + " answer_preview, citations, citation_count, order_ids, orders_as_of, asked_at)"
            + " VALUES (?,?,?,?,?,?,?::jsonb,?,?::jsonb,?,?)",
        a.answerId(),
        a.sessionId(),
        owner,
        a.exit(),
        a.answer(),
        a.answerPreview(),
        json.writeValueAsString(a.citations()),
        a.citationCount(),
        json.writeValueAsString(a.orderIds()),
        a.ordersAsOf() == null ? null : Timestamp.from(a.ordersAsOf()),
        at);
  }

  public List<Session> sessions(String owner, int limit) {
    return jdbc.query(
        "SELECT s.session_id, s.title, s.created_at, s.last_asked_at, (SELECT COUNT(*) FROM"
            + " rag_answer a WHERE a.session_id = s.session_id) AS n FROM rag_chat_session s"
            + " WHERE s.owner_subject = ? ORDER BY s.last_asked_at DESC LIMIT ?",
        (rs, i) -> session(rs),
        owner,
        limit);
  }

  public Optional<Session> session(String sessionId, String owner) {
    return jdbc
        .query(
            "SELECT s.session_id, s.title, s.created_at, s.last_asked_at, (SELECT COUNT(*) FROM"
                + " rag_answer a WHERE a.session_id = s.session_id) AS n FROM rag_chat_session s"
                + " WHERE s.session_id = ? AND s.owner_subject = ?",
            (rs, i) -> session(rs),
            sessionId,
            owner)
        .stream()
        .findFirst();
  }

  public List<Answer> answersOf(String sessionId, String owner) {
    return jdbc.query(
        "SELECT * FROM rag_answer WHERE session_id = ? AND owner_subject = ? ORDER BY asked_at",
        (rs, i) -> answer(rs),
        sessionId,
        owner);
  }

  public List<Answer> history(String owner, int size) {
    return jdbc.query(
        "SELECT * FROM rag_answer WHERE owner_subject = ? ORDER BY asked_at DESC LIMIT ?",
        (rs, i) -> answer(rs),
        owner,
        size);
  }

  public Optional<Answer> answer(String answerId, String owner) {
    return jdbc
        .query(
            "SELECT * FROM rag_answer WHERE answer_id = ? AND owner_subject = ?",
            (rs, i) -> answer(rs),
            answerId,
            owner)
        .stream()
        .findFirst();
  }

  /** 본인 대화 지우기(답 기록 CASCADE). 지웠으면 true. */
  public boolean delete(String sessionId, String owner) {
    return jdbc.update(
            "DELETE FROM rag_chat_session WHERE session_id = ? AND owner_subject = ?",
            sessionId,
            owner)
        > 0;
  }

  /** 마지막 질문이 cutoff 보다 앞인 대화를 지운다(보존 기간). 지운 대화 수. */
  public int purgeBefore(Instant cutoff) {
    return jdbc.update(
        "DELETE FROM rag_chat_session WHERE last_asked_at < ?", Timestamp.from(cutoff));
  }

  private static Session session(ResultSet rs) throws SQLException {
    return new Session(
        rs.getString("session_id"),
        rs.getString("title"),
        rs.getInt("n"),
        rs.getTimestamp("created_at").toInstant(),
        rs.getTimestamp("last_asked_at").toInstant());
  }

  private Answer answer(ResultSet rs) throws SQLException {
    Timestamp asOf = rs.getTimestamp("orders_as_of");
    return new Answer(
        rs.getString("answer_id"),
        rs.getString("session_id"),
        rs.getString("exit"),
        rs.getString("answer"),
        rs.getString("answer_preview"),
        json.readValue(rs.getString("citations"), CITATIONS),
        rs.getInt("citation_count"),
        json.readValue(rs.getString("order_ids"), STRINGS),
        asOf == null ? null : asOf.toInstant(),
        rs.getTimestamp("asked_at").toInstant());
  }
}
