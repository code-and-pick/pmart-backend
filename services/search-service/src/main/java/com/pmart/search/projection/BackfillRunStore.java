package com.pmart.search.projection;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;

/** 백필 실행 기록(search_backfill_run, ADR-0103 D-1). 개인정보 없음 — 주문 ID 커서·수·까닭만. */
public class BackfillRunStore {

  /** 실행 한 번. */
  public record Run(
      String runId,
      String source,
      String state,
      @Nullable String cursor,
      int pages,
      int items,
      int written,
      boolean stopRequested,
      @Nullable String error,
      Instant startedAt,
      @Nullable Instant finishedAt) {}

  private final JdbcTemplate jdbc;

  public BackfillRunStore(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  /** RUNNING 으로 새로 넣는다. 같은 원천에 RUNNING 이 이미 있으면 빈 값(유일 색인). */
  public Optional<Run> start(String runId, String source, String requestedBy, Instant at) {
    try {
      jdbc.update(
          "INSERT INTO search_backfill_run (run_id, source, state, requested_by, started_at,"
              + " updated_at) VALUES (?,?,'RUNNING',?,?,?)",
          runId,
          source,
          requestedBy,
          Timestamp.from(at),
          Timestamp.from(at));
      return get(runId);
    } catch (DuplicateKeyException running) {
      return Optional.empty();
    }
  }

  public Optional<Run> get(String runId) {
    return jdbc
        .query("SELECT * FROM search_backfill_run WHERE run_id = ?", BackfillRunStore::row, runId)
        .stream()
        .findFirst();
  }

  public Optional<Run> running(String source) {
    return jdbc
        .query(
            "SELECT * FROM search_backfill_run WHERE source = ? AND state = 'RUNNING'",
            BackfillRunStore::row,
            source)
        .stream()
        .findFirst();
  }

  /** 한 쪽을 끝냈다. */
  public void page(String runId, @Nullable String cursor, int items, int written, Instant at) {
    jdbc.update(
        "UPDATE search_backfill_run SET cursor_id = ?, pages = pages + 1, items = items + ?,"
            + " written = written + ?, updated_at = ? WHERE run_id = ?",
        cursor,
        items,
        written,
        Timestamp.from(at),
        runId);
  }

  public void requestStop(String runId, Instant at) {
    jdbc.update(
        "UPDATE search_backfill_run SET stop_requested = true, updated_at = ? WHERE run_id = ? AND"
            + " state = 'RUNNING'",
        Timestamp.from(at),
        runId);
  }

  public boolean stopRequested(String runId) {
    Boolean b =
        jdbc.queryForObject(
            "SELECT stop_requested FROM search_backfill_run WHERE run_id = ?",
            Boolean.class,
            runId);
    return Boolean.TRUE.equals(b);
  }

  /** 끝(DONE·STOPPED·FAILED). */
  public void finish(String runId, String state, @Nullable String error, Instant at) {
    jdbc.update(
        "UPDATE search_backfill_run SET state = ?, error = ?, finished_at = ?, updated_at = ? WHERE"
            + " run_id = ? AND state = 'RUNNING'",
        state,
        error == null ? null : error.substring(0, Math.min(error.length(), 500)),
        Timestamp.from(at),
        Timestamp.from(at),
        runId);
  }

  /** 기동 때: 지난 프로세스에서 RUNNING 으로 남은 실행은 FAILED(다시 시작하면 처음부터 — 버전 비교라 겹쳐도 된다). */
  public int abandon(Instant at) {
    return jdbc.update(
        "UPDATE search_backfill_run SET state = 'FAILED', error = '서비스 재시작으로 중단 — 다시 시작하세요',"
            + " finished_at = ?, updated_at = ? WHERE state = 'RUNNING'",
        Timestamp.from(at),
        Timestamp.from(at));
  }

  private static Run row(ResultSet rs, int i) throws SQLException {
    Timestamp fin = rs.getTimestamp("finished_at");
    return new Run(
        rs.getString("run_id"),
        rs.getString("source"),
        rs.getString("state"),
        rs.getString("cursor_id"),
        rs.getInt("pages"),
        rs.getInt("items"),
        rs.getInt("written"),
        rs.getBoolean("stop_requested"),
        rs.getString("error"),
        rs.getTimestamp("started_at").toInstant(),
        fin == null ? null : fin.toInstant());
  }
}
