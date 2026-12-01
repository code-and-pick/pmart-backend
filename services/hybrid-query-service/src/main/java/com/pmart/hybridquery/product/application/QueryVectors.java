// 상품 검색 ES First(ADR-0104 초안, 2026-11-30): search-service application/QueryVectors 를 옮겨 온 사본 — 패키지만
// 바꿈. 전환 뒤 search-service 쪽은 정리한다.
package com.pmart.hybridquery.product.application;

import com.pmart.hybridquery.product.infrastructure.OllamaClient;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 검색어 벡터(ADR-0088) — ollama 로 한 번, 같은 검색어는 최근 {@link #MAX} 개 사본. 설정이 없거나 시간 상한을 넘거나 실패하면 null(검색은
 * 키워드만). 검색어는 로그에 남기지 않는다.
 */
@Service
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(
    name = "pmart.rag-query.products.enabled",
    havingValue = "true")
public class QueryVectors {

  private static final Logger log = LoggerFactory.getLogger(QueryVectors.class);
  static final int MAX = 500;

  private final SemanticProperties props;
  private final OllamaClient ollama;

  private final Map<String, float[]> cache =
      new LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, float[]> e) {
          return size() > MAX;
        }
      };

  private final io.micrometer.core.instrument.@Nullable MeterRegistry meters;

  public QueryVectors(
      SemanticProperties props,
      OllamaClient ollama,
      org.springframework.beans.factory.ObjectProvider<io.micrometer.core.instrument.MeterRegistry>
          meters) {
    this.props = props;
    this.ollama = ollama;
    this.meters = meters.getIfAvailable();
  }

  /**
   * 검색어 임베딩 Ollama 호출 시간(지시서 1011 §10.2 — Ollama 몰림 관측, 사본에서 꺼낸 것은 세지 않음). outcome = ok·fail(시간 상한
   * 넘김 포함).
   */
  private void timed(long t0, String outcome) {
    io.micrometer.core.instrument.MeterRegistry m = meters;
    if (m != null) {
      io.micrometer.core.instrument.Timer.builder("pmart.search.product.embed")
          .description("상품 검색어 임베딩(Ollama) 시간")
          .tag("outcome", outcome)
          .publishPercentileHistogram()
          .register(m)
          .record(System.nanoTime() - t0, java.util.concurrent.TimeUnit.NANOSECONDS);
    }
  }

  public float @Nullable [] of(String query) {
    if (!props.searchReady()) {
      return null;
    }
    synchronized (cache) {
      float[] hit = cache.get(query);
      if (hit != null) {
        return hit;
      }
    }
    long t0 = System.nanoTime();
    try {
      float[] v = ollama.embed(List.of(props.instruction() + query), props.queryTimeout()).get(0);
      timed(t0, "ok");
      synchronized (cache) {
        cache.put(query, v);
      }
      return v;
    } catch (RuntimeException e) {
      timed(t0, "fail");
      log.warn("검색어 벡터 실패 — 키워드만: {}", e.getClass().getSimpleName());
      return null;
    }
  }
}
