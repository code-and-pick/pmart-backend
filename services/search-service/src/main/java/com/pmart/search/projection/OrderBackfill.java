package com.pmart.search.projection;

import java.time.Clock;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import tools.jackson.databind.JsonNode;

/**
 * 주문 검색 백필(ADR-0103 단계 D-1, 2026-11-30). order-service 내보내기(O-14)를 처음부터 끝까지 넘기며 지금 색인 order-search
 * 에 버전 비교로 덮어 쓴다(사용자 결정 — 새 색인·별칭 전환 없이). 이벤트 소비와 함께 돌아도 된다(옛 버전은 버림).
 *
 * <p>전용 스레드 하나(검색 요청·이벤트 소비 스레드와 따로), 쪽 사이 쉼(사용자 결정 쪽 100건·0.2초). 실행 기록은 DB(search_backfill_run) —
 * 원천마다 RUNNING 하나. 로그에는 실행 ID·수만(주문 내용·계정 없음).
 */
public class OrderBackfill implements DisposableBean {

  private static final Logger log = LoggerFactory.getLogger(OrderBackfill.class);
  static final String SOURCE = "ORDER";

  /** 한 쪽 읽기(after, size → items·nextCursor). */
  public interface Pager {
    JsonNode page(@Nullable String after, int size);
  }

  /** 한 건 쓰기 — 바꿨으면 true. */
  public interface Handler {
    boolean handle(JsonNode item);
  }

  private final String source;
  private final String label;
  private final Pager exports;
  private final Handler projection;
  private final BackfillRunStore runs;
  private final Clock clock;
  private final int pageSize;
  private final Duration pause;
  private final ExecutorService worker;

  public OrderBackfill(
      OrderExportClient exports,
      OrderSearchProjection projection,
      BackfillRunStore runs,
      Clock clock,
      int pageSize,
      Duration pause) {
    this(SOURCE, "주문", exports::page, projection::handleSnapshot, runs, clock, pageSize, pause);
  }

  /**
   * @param source 실행 기록의 원천(ORDER·CLAIM — 원천마다 RUNNING 하나)
   */
  public OrderBackfill(
      String source,
      String label,
      Pager exports,
      Handler projection,
      BackfillRunStore runs,
      Clock clock,
      int pageSize,
      Duration pause) {
    this.source = source;
    this.label = label;
    this.worker =
        Executors.newSingleThreadExecutor(
            r -> {
              Thread t =
                  new Thread(r, source.toLowerCase(java.util.Locale.ROOT) + "-search-backfill");
              t.setDaemon(true);
              return t;
            });
    this.exports = exports;
    this.projection = projection;
    this.runs = runs;
    this.clock = clock;
    this.pageSize = pageSize;
    this.pause = pause;
  }

  /** 지난 프로세스에서 RUNNING 으로 남은 것은 FAILED(이 프로세스가 돌리지 않는다). */
  @EventListener(ApplicationReadyEvent.class)
  public void abandonLeftovers() {
    int n = runs.abandon(clock.instant());
    if (n > 0) {
      log.warn("지난 실행에서 끝나지 않은 주문 백필 {}건을 FAILED 로 남김", n);
    }
  }

  /** 시작. 이미 RUNNING 이면 그것. */
  public BackfillRunStore.Run start(String requestedBy) {
    Optional<BackfillRunStore.Run> running = runs.running(source);
    if (running.isPresent()) {
      return running.get();
    }
    String runId = "BF-" + UUID.randomUUID();
    Optional<BackfillRunStore.Run> started =
        runs.start(runId, source, requestedBy, clock.instant());
    if (started.isEmpty()) {
      return runs.running(source).orElseThrow(); // 같은 때 다른 요청이 먼저 넣었다
    }
    log.info("{} 백필 시작 {} (쪽 {}건, 쉼 {}ms)", label, runId, pageSize, pause.toMillis());
    worker.submit(() -> run(runId));
    return started.get();
  }

  public Optional<BackfillRunStore.Run> get(String runId) {
    return runs.get(runId);
  }

  public Optional<BackfillRunStore.Run> stop(String runId) {
    runs.requestStop(runId, clock.instant());
    return runs.get(runId);
  }

  void run(String runId) {
    @Nullable String after = null;
    try {
      while (true) {
        if (runs.stopRequested(runId)) {
          runs.finish(runId, "STOPPED", null, clock.instant());
          log.info("{} 백필 멈춤 {}", label, runId);
          return;
        }
        JsonNode page = exports.page(after, pageSize);
        int items = 0;
        int written = 0;
        for (JsonNode it : page.path("items")) {
          items++;
          if (projection.handle(it)) {
            written++;
          }
        }
        JsonNode next = page.path("nextCursor");
        after = next.isNull() || next.isMissingNode() ? null : next.asString();
        runs.page(runId, after, items, written, clock.instant());
        if (after == null) {
          runs.finish(runId, "DONE", null, clock.instant());
          log.info("{} 백필 끝 {}", label, runId);
          return;
        }
        Thread.sleep(pause.toMillis());
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      runs.finish(runId, "FAILED", "중단됨(서비스 종료)", clock.instant());
    } catch (RuntimeException e) {
      // 까닭은 예외 종류·HTTP 상태 정도만(본문·주문 내용 없음)
      String why = e.getClass().getSimpleName() + ": " + String.valueOf(e.getMessage());
      runs.finish(
          runId, "FAILED", why.length() > 300 ? why.substring(0, 300) : why, clock.instant());
      log.warn("{} 백필 실패 {} — {}", label, runId, e.getClass().getSimpleName());
    }
  }

  @Override
  public void destroy() {
    worker.shutdownNow();
  }
}
