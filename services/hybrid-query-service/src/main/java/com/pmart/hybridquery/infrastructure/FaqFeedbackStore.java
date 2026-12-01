package com.pmart.hybridquery.infrastructure;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** FAQ 답 의견 저장(BR-115 ④, rag_query DB — V1 rag_faq_feedback). 한 고객 한 FAQ 하나(다시 누르면 마지막 값). */
@Repository
public class FaqFeedbackStore {

  /** FAQ 하나의 집계. */
  public record Stat(String faqId, int helpful, int notHelpful, Instant lastAt) {}

  private final JdbcTemplate jdbc;

  public FaqFeedbackStore(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  public void put(String accountId, String faqId, boolean helpful, Instant at) {
    jdbc.update(
        "INSERT INTO rag_faq_feedback (account_id, faq_id, helpful, updated_at) VALUES (?,?,?,?)"
            + " ON CONFLICT (account_id, faq_id) DO UPDATE SET helpful = EXCLUDED.helpful,"
            + " updated_at = EXCLUDED.updated_at",
        accountId,
        faqId,
        helpful,
        Timestamp.from(at));
  }

  /** 이 고객이 남긴 의견(FAQ ID → 값). */
  public Map<String, Boolean> mine(String accountId) {
    Map<String, Boolean> out = new HashMap<>();
    jdbc.query(
        "SELECT faq_id, helpful FROM rag_faq_feedback WHERE account_id = ?",
        rs -> {
          out.put(rs.getString("faq_id"), rs.getBoolean("helpful"));
        },
        accountId);
    return out;
  }

  /** 수정 필요 많은 순 → 마지막 의견 최근 순. */
  public List<Stat> stats() {
    return jdbc.query(
        "SELECT faq_id, COUNT(*) FILTER (WHERE helpful) AS yes, COUNT(*) FILTER (WHERE NOT helpful)"
            + " AS no, MAX(updated_at) AS last_at FROM rag_faq_feedback GROUP BY faq_id"
            + " ORDER BY no DESC, last_at DESC",
        (rs, i) ->
            new Stat(
                rs.getString("faq_id"),
                rs.getInt("yes"),
                rs.getInt("no"),
                rs.getTimestamp("last_at").toInstant()));
  }
}
