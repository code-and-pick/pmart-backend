package com.pmart.search.api;

import com.pmart.search.api.generated.InternalApi;
import com.pmart.search.api.generated.model.GetIndexStatus200Response;
import com.pmart.search.application.IndexStatus;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.ObjectMapper;

/**
 * 계약 InternalApi 의 구현 진입점. 아직 구현하지 않은 메서드는 인터페이스 default 가 501 을 돌려준다. 업무 규칙은 application/domain 에
 * 두고 여기서는 요청·응답 변환만 한다. 구현: 색인 신선도(2026-11-03). 재색인 요청은 501(색인 주체가 Logstash — 방식 결정 대기).
 */
@RestController
public class InternalController implements InternalApi {

  private final IndexStatus indexStatus;
  private final ObjectMapper mapper;
  // 주문 검색 투영이 켜져 있을 때만 있다(ADR-0103 D-1) — 없으면 백필 경로는 404
  private final org.springframework.beans.factory.ObjectProvider<
          com.pmart.search.projection.OrderBackfill>
      backfill;

  public InternalController(
      IndexStatus indexStatus,
      ObjectMapper mapper,
      org.springframework.beans.factory.ObjectProvider<com.pmart.search.projection.OrderBackfill>
          backfill) {
    this.indexStatus = indexStatus;
    this.mapper = mapper;
    this.backfill = backfill;
  }

  private com.pmart.search.projection.OrderBackfill backfill() {
    var b = backfill.getIfAvailable();
    if (b == null) {
      throw com.pmart.common.web.PmartException.notFound(
          "PROJECTION_DISABLED", "주문 검색 투영이 꺼져 있습니다.");
    }
    return b;
  }

  private static com.pmart.search.api.generated.model.BackfillRun run(
      com.pmart.search.projection.BackfillRunStore.Run r) {
    return new com.pmart.search.api.generated.model.BackfillRun()
        .runId(r.runId())
        .source(com.pmart.search.api.generated.model.BackfillRun.SourceEnum.fromValue(r.source()))
        .state(com.pmart.search.api.generated.model.BackfillRun.StateEnum.fromValue(r.state()))
        .cursor(r.cursor())
        .pages(r.pages())
        .items(r.items())
        .written(r.written())
        .error(r.error())
        .startedAt(java.time.OffsetDateTime.ofInstant(r.startedAt(), java.time.ZoneOffset.UTC))
        .finishedAt(
            r.finishedAt() == null
                ? null
                : java.time.OffsetDateTime.ofInstant(r.finishedAt(), java.time.ZoneOffset.UTC));
  }

  @Override
  public ResponseEntity<com.pmart.search.api.generated.model.BackfillRun> startOrderBackfill(
      String idempotencyKey, String xSourceSystem) {
    return ResponseEntity.accepted().body(run(backfill().start(xSourceSystem)));
  }

  @Override
  public ResponseEntity<com.pmart.search.api.generated.model.BackfillRun> getOrderBackfill(
      String runId) {
    return ResponseEntity.ok(
        run(
            backfill()
                .get(runId)
                .orElseThrow(
                    () ->
                        com.pmart.common.web.PmartException.notFound(
                            "BACKFILL_NOT_FOUND", "백필 실행이 없습니다."))));
  }

  @Override
  public ResponseEntity<com.pmart.search.api.generated.model.BackfillRun> stopOrderBackfill(
      String idempotencyKey, String runId, String xSourceSystem) {
    return ResponseEntity.accepted()
        .body(
            run(
                backfill()
                    .stop(runId)
                    .orElseThrow(
                        () ->
                            com.pmart.common.web.PmartException.notFound(
                                "BACKFILL_NOT_FOUND", "백필 실행이 없습니다."))));
  }

  @Override
  public ResponseEntity<GetIndexStatus200Response> getIndexStatus() {
    IndexStatus.Status s = indexStatus.status();
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("documents", s.documents());
    List<Map<String, Object>> sources =
        s.sources().stream()
            .map(
                x -> {
                  Map<String, Object> y = new LinkedHashMap<>();
                  y.put("eventType", x.eventType());
                  y.put("lastAppliedAt", x.lastAppliedAt().toString());
                  y.put("lagSeconds", x.lagSeconds());
                  return y;
                })
            .toList();
    m.put("sources", sources);
    m.put("asOf", Map.of("asOf", s.asOf().toString(), "freshness", "CURRENT"));
    return ResponseEntity.ok(mapper.convertValue(m, GetIndexStatus200Response.class));
  }
}
