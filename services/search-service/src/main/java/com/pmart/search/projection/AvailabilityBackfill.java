package com.pmart.search.projection;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 판매 가능 사본 백필(IV-11 내보내기 → sku-availability, 상품 검색 ES First 단계 2). 센터 목록은 요청이 준다(설정·추측 없음). 센터마다
 * mfc-inventory {@code GET /internal/availability-exports} 를 끝까지 넘기며 ES 외부 버전으로 쓴다 — 사건 소비와 같이 돌아도
 * 된다. 실행 기록은 search_backfill_run(원천 AVAILABILITY — 원천마다 RUNNING 하나). 쪽 크기·쉼은 주문 백필과 같은 설정(사용자 결정
 * 100건·0.2초).
 */
public class AvailabilityBackfill implements DisposableBean {

  private static final Logger log = LoggerFactory.getLogger(AvailabilityBackfill.class);
  static final String SOURCE = "AVAILABILITY";

  private final RestClient inventory;
  private final ObjectMapper mapper;
  private final SkuAvailabilityProjection projection;
  private final BackfillRunStore runs;
  private final Clock clock;
  private final int pageSize;
  private final Duration pause;
  private final ExecutorService worker =
      Executors.newSingleThreadExecutor(
          r -> {
            Thread t = new Thread(r, "availability-backfill");
            t.setDaemon(true);
            return t;
          });

  public AvailabilityBackfill(
      RestClient.Builder builder,
      String inventoryBaseUrl,
      ObjectMapper mapper,
      SkuAvailabilityProjection projection,
      BackfillRunStore runs,
      Clock clock,
      int pageSize,
      Duration pause) {
    JdkClientHttpRequestFactory rf = new JdkClientHttpRequestFactory();
    rf.setReadTimeout(Duration.ofSeconds(30));
    this.inventory = builder.clone().baseUrl(inventoryBaseUrl).requestFactory(rf).build();
    this.mapper = mapper;
    this.projection = projection;
    this.runs = runs;
    this.clock = clock;
    this.pageSize = pageSize;
    this.pause = pause;
  }

  public BackfillRunStore.Run start(List<String> mfcIds, String requestedBy) {
    Optional<BackfillRunStore.Run> running = runs.running(SOURCE);
    if (running.isPresent()) {
      return running.get();
    }
    String runId = "BF-" + UUID.randomUUID();
    Optional<BackfillRunStore.Run> started =
        runs.start(runId, SOURCE, requestedBy, clock.instant());
    if (started.isEmpty()) {
      return runs.running(SOURCE).orElseThrow();
    }
    List<String> centers = List.copyOf(mfcIds);
    log.info("판매 가능 백필 시작 {} 센터 {}개", runId, centers.size());
    worker.submit(() -> run(runId, centers));
    return started.get();
  }

  public Optional<BackfillRunStore.Run> get(String runId) {
    return runs.get(runId);
  }

  public Optional<BackfillRunStore.Run> stop(String runId) {
    runs.requestStop(runId, clock.instant());
    return runs.get(runId);
  }

  JsonNode page(String mfcId, @Nullable String after) {
    String body =
        inventory
            .get()
            .uri(
                b -> {
                  b.path("/api/v1/internal/availability-exports")
                      .queryParam("mfcId", mfcId)
                      .queryParam("size", pageSize);
                  if (after != null) {
                    b.queryParam("after", after);
                  }
                  return b.build();
                })
            .retrieve()
            .body(String.class);
    return mapper.readTree(body);
  }

  void run(String runId, List<String> centers) {
    try {
      for (String mfcId : centers) {
        @Nullable String after = null;
        while (true) {
          if (runs.stopRequested(runId)) {
            runs.finish(runId, "STOPPED", null, clock.instant());
            return;
          }
          JsonNode page = page(mfcId, after);
          int items = 0;
          int written = 0;
          for (JsonNode it : page.path("items")) {
            items++;
            if (projection.handleExport(mfcId, it)) {
              written++;
            }
          }
          JsonNode next = page.path("nextCursor");
          after = next.isNull() || next.isMissingNode() ? null : next.asString();
          runs.page(
              runId, mfcId + (after == null ? "" : ":" + after), items, written, clock.instant());
          if (after == null) {
            break;
          }
          Thread.sleep(pause.toMillis());
        }
      }
      runs.finish(runId, "DONE", null, clock.instant());
      log.info("판매 가능 백필 끝 {}", runId);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      runs.finish(runId, "FAILED", "중단됨(서비스 종료)", clock.instant());
    } catch (RuntimeException e) {
      String why = e.getClass().getSimpleName() + ": " + String.valueOf(e.getMessage());
      runs.finish(
          runId, "FAILED", why.length() > 300 ? why.substring(0, 300) : why, clock.instant());
      log.warn("판매 가능 백필 실패 {} — {}", runId, e.getClass().getSimpleName());
    }
  }

  @Override
  public void destroy() {
    worker.shutdownNow();
  }
}
