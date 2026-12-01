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
          backfill,
      org.springframework.beans.factory.ObjectProvider<
              com.pmart.search.projection.AvailabilityBackfill>
          availabilityBackfill,
      org.springframework.beans.factory.ObjectProvider<com.pmart.search.projection.CategoryCopy>
          categoryCopy,
      @org.springframework.beans.factory.annotation.Qualifier("claimBackfill")
          org.springframework.beans.factory.ObjectProvider<
                  com.pmart.search.projection.OrderBackfill>
              claimBackfill) {
    this.claimBackfill = claimBackfill;
    this.availabilityBackfill = availabilityBackfill;
    this.categoryCopy = categoryCopy;
    this.indexStatus = indexStatus;
    this.mapper = mapper;
    this.backfill = backfill;
  }

  // 판매 가능 사본 백필(상품 검색 ES First 단계 2) — 투영이 꺼져 있으면 없다(404)
  private final org.springframework.beans.factory.ObjectProvider<
          com.pmart.search.projection.AvailabilityBackfill>
      availabilityBackfill;

  private com.pmart.search.projection.AvailabilityBackfill availabilityBackfill() {
    var b = availabilityBackfill.getIfAvailable();
    if (b == null) {
      throw com.pmart.common.web.PmartException.notFound("PROJECTION_DISABLED", "검색 투영이 꺼져 있습니다.");
    }
    return b;
  }

  private final org.springframework.beans.factory.ObjectProvider<
          com.pmart.search.projection.CategoryCopy>
      categoryCopy;

  /** 카테고리 사본 다시 채우기(단계 2) — 지금 발효 판. 투영이 꺼져 있으면 404. */
  @Override
  public ResponseEntity<com.pmart.search.api.generated.model.ReloadCategoryCopy200Response>
      reloadCategoryCopy(String idempotencyKey, String xSourceSystem) {
    var copy = categoryCopy.getIfAvailable();
    if (copy == null) {
      throw com.pmart.common.web.PmartException.notFound("PROJECTION_DISABLED", "검색 투영이 꺼져 있습니다.");
    }
    com.pmart.search.projection.CategoryCopy.Loaded l;
    try {
      l = copy.load(null);
    } catch (org.springframework.web.client.RestClientException e) {
      throw com.pmart.common.web.PmartException.dependencyUnavailable(
          "product-service 카테고리 트리를 읽지 못했습니다.", e);
    }
    return ResponseEntity.ok(
        new com.pmart.search.api.generated.model.ReloadCategoryCopy200Response()
            .treeVersion(l.treeVersion())
            .nodes(l.nodes())
            .written(l.written())
            .panels(l.panels())
            .deleted(l.deleted()));
  }

  private static com.pmart.common.web.PmartException noRun() {
    return com.pmart.common.web.PmartException.notFound("BACKFILL_NOT_FOUND", "백필 실행이 없습니다.");
  }

  @Override
  public ResponseEntity<com.pmart.search.api.generated.model.BackfillRun> startAvailabilityBackfill(
      String idempotencyKey,
      String xSourceSystem,
      com.pmart.search.api.generated.model.StartAvailabilityBackfillRequest body) {
    var ids =
        body.getMfcIds().stream().map(String::trim).filter(x -> !x.isEmpty()).distinct().toList();
    if (ids.isEmpty()) {
      throw new com.pmart.common.web.PmartException(
          com.pmart.common.web.ErrorCode.VALIDATION_FAILED, "mfcIds 가 비었습니다.");
    }
    return ResponseEntity.accepted().body(run(availabilityBackfill().start(ids, xSourceSystem)));
  }

  @Override
  public ResponseEntity<com.pmart.search.api.generated.model.BackfillRun> getAvailabilityBackfill(
      String runId) {
    return ResponseEntity.ok(
        run(availabilityBackfill().get(runId).orElseThrow(InternalController::noRun)));
  }

  @Override
  public ResponseEntity<com.pmart.search.api.generated.model.BackfillRun> stopAvailabilityBackfill(
      String idempotencyKey, String runId, String xSourceSystem) {
    return ResponseEntity.accepted()
        .body(run(availabilityBackfill().stop(runId).orElseThrow(InternalController::noRun)));
  }

  // 클레임 검색 백필(2026-12-01 지시서 1011 클레임 연결) — 투영이 꺼져 있으면 404
  private final org.springframework.beans.factory.ObjectProvider<
          com.pmart.search.projection.OrderBackfill>
      claimBackfill;

  private com.pmart.search.projection.OrderBackfill claimBackfill() {
    var b = claimBackfill.getIfAvailable();
    if (b == null) {
      throw com.pmart.common.web.PmartException.notFound("PROJECTION_DISABLED", "검색 투영이 꺼져 있습니다.");
    }
    return b;
  }

  @Override
  public ResponseEntity<com.pmart.search.api.generated.model.BackfillRun> startClaimBackfill(
      String idempotencyKey, String xSourceSystem) {
    return ResponseEntity.accepted().body(run(claimBackfill().start(xSourceSystem)));
  }

  @Override
  public ResponseEntity<com.pmart.search.api.generated.model.BackfillRun> getClaimBackfill(
      String runId) {
    return ResponseEntity.ok(
        run(claimBackfill().get(runId).orElseThrow(InternalController::noRun)));
  }

  @Override
  public ResponseEntity<com.pmart.search.api.generated.model.BackfillRun> stopClaimBackfill(
      String idempotencyKey, String runId, String xSourceSystem) {
    return ResponseEntity.accepted()
        .body(run(claimBackfill().stop(runId).orElseThrow(InternalController::noRun)));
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
