package com.pmart.hybridquery.application;

import com.pmart.common.web.ErrorCode;
import com.pmart.common.web.PmartException;
import com.pmart.hybridquery.domain.SearchHit;
import com.pmart.hybridquery.infrastructure.EsRag;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

/**
 * 상담 도우미(BR-115 ⑤, 2026-12-01 — 옛 ai-assistant ConsultGuideService 를 새 RAG 로, ADR-0093). 상담원이 고른 문의
 * 종류·회원 조회 결과·주문 상태로 본인 확인 절과 정책 근거를 먼저 보여 준다. <b>LLM·벡터를 쓰지 않는다</b> — 설정 검색어로 운영자 문서 색인을 키워드 검색할
 * 뿐이라 문서에 없는 말을 만들지 않는다. 요청을 저장하지 않는다(지표만). 개인정보·식별자를 받지 않는다.
 */
@Service
public class ConsultGuide {

  /** 상담 접수(case-service cs-intakes)와 같은 문의 종류. */
  public static final Set<String> CATEGORIES =
      Set.of("ORDER", "DELIVERY", "PAYMENT", "REFUND", "PRODUCT", "ACCOUNT", "OTHER");

  static final String ALIAS = "rag-operator";

  /** 근거 한 조각. */
  public record Evidence(
      String chunkId,
      String documentId,
      String sectionPath,
      @Nullable String heading,
      @Nullable String documentType,
      String excerpt) {}

  /** 결과. */
  public record Guide(
      String category,
      @Nullable Boolean memberFound,
      @Nullable String orderStatus,
      @Nullable Evidence identity,
      List<Evidence> policies) {}

  private final EsRag es;
  private final ConsultGuideProperties cfg;
  private final @Nullable MeterRegistry meters;

  public ConsultGuide(EsRag es, ConsultGuideProperties cfg, ObjectProvider<MeterRegistry> meters) {
    this.es = es;
    this.cfg = cfg;
    this.meters = meters.getIfAvailable();
  }

  public List<String> roles() {
    return cfg.roles();
  }

  public Guide guide(String category, @Nullable Boolean memberFound, @Nullable String orderStatus) {
    String cat = category == null ? "" : category.strip().toUpperCase(Locale.ROOT);
    if (!CATEGORIES.contains(cat)) {
      throw new PmartException(
          ErrorCode.VALIDATION_FAILED,
          "문의 종류가 맞지 않습니다.",
          List.of(new PmartException.Detail("category", CATEGORIES + " 중 하나입니다.")));
    }
    String status = orderStatus == null || orderStatus.isBlank() ? null : orderStatus.strip();
    if (status != null && !status.matches("[A-Z_]{1,40}")) {
      throw new PmartException(
          ErrorCode.VALIDATION_FAILED,
          "주문 상태가 맞지 않습니다.",
          List.of(new PmartException.Detail("orderStatus", "주문 서비스의 상태 이름(대문자·_ 40자 이하)입니다.")));
    }
    try {
      SearchHit identityHit = null;
      if (!cfg.identityQuery().isBlank()) {
        List<SearchHit> top = es.bm25(ALIAS, cfg.identityQuery(), 1);
        identityHit = top.isEmpty() ? null : top.get(0);
      }
      List<String> queries = new ArrayList<>(queriesFor(cfg.categories(), cat));
      if (status != null) {
        queries.addAll(cfg.orderStatuses().getOrDefault(status, List.of()));
      }
      Map<String, SearchHit> picked =
          pick(
              queries,
              q -> es.bm25(ALIAS, q, cfg.perQuery() + 4),
              identityHit,
              cfg.perQuery(),
              cfg.maxPolicies());
      List<String> ids = new ArrayList<>(picked.keySet());
      if (identityHit != null) {
        ids.add(identityHit.chunkId());
      }
      Map<String, String> text = es.contents(ALIAS, ids);
      Evidence identity = identityHit == null ? null : evidence(identityHit, text);
      List<Evidence> policies = picked.values().stream().map(h -> evidence(h, text)).toList();
      count(cat, policies.isEmpty() && identity == null ? "EMPTY" : "OK");
      return new Guide(cat, memberFound, status, identity, policies);
    } catch (PmartException e) {
      throw e;
    } catch (RuntimeException e) {
      count(cat, "FAILED");
      throw PmartException.dependencyUnavailable("근거를 찾지 못했습니다(검색 장애).", e);
    }
  }

  /** 검색어마다 앞 perQuery 개(겹치면 하나, 본인 확인 조각 제외), 전체 max 개까지. */
  static Map<String, SearchHit> pick(
      List<String> queries,
      java.util.function.Function<String, List<SearchHit>> search,
      @Nullable SearchHit identity,
      int perQuery,
      int max) {
    Map<String, SearchHit> picked = new LinkedHashMap<>();
    for (String q : queries) {
      if (picked.size() >= max) {
        break;
      }
      int taken = 0;
      for (SearchHit h : search.apply(q)) {
        if (taken >= perQuery || picked.size() >= max) {
          break;
        }
        if ((identity != null && identity.chunkId().equals(h.chunkId()))
            || picked.containsKey(h.chunkId())
            || preamble(h)) {
          continue;
        }
        picked.put(h.chunkId(), h);
        taken++;
      }
    }
    return picked;
  }

  /**
   * 문서 첫머리 조각(절이 없는 — 절 경로가 문서 제목뿐: 제목·시행일만 있음)은 근거로 쓰지 않는다(2026-12-02 사용자 "1번" — 배송 문의 상담 도우미에
   * "PMart 미수령·오배송 처리 안내" 카드가 "시행일: 2026년 11월 20일" 한 줄만 보였다). 그 자리는 같은 검색어의 다음 후보가 채운다.
   */
  static boolean preamble(SearchHit h) {
    String path = h.sectionPath();
    return path == null || !path.contains(">");
  }

  static List<String> queriesFor(Map<String, List<String>> categories, String cat) {
    List<String> q = categories.get(cat);
    if (q == null || q.isEmpty()) {
      q = categories.getOrDefault("OTHER", List.of());
    }
    return q;
  }

  private static Evidence evidence(SearchHit h, Map<String, String> text) {
    return new Evidence(
        h.chunkId(),
        h.documentId(),
        h.sectionPath(),
        h.heading() == null || h.heading().isBlank() ? null : h.heading(),
        h.documentType(),
        text.getOrDefault(h.chunkId(), ""));
  }

  private void count(String category, String result) {
    if (meters != null) {
      Counter.builder("pmart.rag.consult.guides")
          .description("상담 도우미 요청(ADR-0093, rag-query)")
          .tag("category", category)
          .tag("result", result)
          .register(meters)
          .increment();
    }
  }
}
