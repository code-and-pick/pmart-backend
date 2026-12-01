// 상품 검색 ES First(ADR-0104 초안, 2026-11-30): search-service application/ProductAvailability 를 옮겨 온 사본
// — 패키지만 바꿈. 전환 뒤 search-service 쪽은 정리한다.
package com.pmart.hybridquery.product.application;

import com.pmart.hybridquery.product.domain.ListAvailability;
import com.pmart.hybridquery.product.infrastructure.ContentAvailabilityClient;
import com.pmart.hybridquery.product.infrastructure.SearchIndex;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

/**
 * 검색 결과 쪽 상품의 센터 판매 가능 여부(계약 0.10.0 {@code availability}, 2026-11-23 — 사용자 "조회 때 바로 묻기"). mfcId 를
 * 줬을 때만 product-content 카드 일괄 조회를 한 번(100건씩) 부른다. 실패·시간 초과는 모두 UNKNOWN — 검색은 실패시키지 않는다.
 *
 * <p>상품 검색 ES First(2026-11-30 — 사용자 "진행해줘"): {@code pmart.search.copies.enabled} 이면 업무 API 대신 판매
 * 가능 사본 {@code sku-availability}(mfc-inventory SkuAvailabilityChanged 사본)를 한 번 읽어, product-content
 * 와 같은 옵션 규칙 ({@link ListAvailability#option} — 임계값 {@code pmart.search.low-stock-threshold},
 * product-content 의 low-stock-threshold 와 같은 값)으로 정한다. 사본에 없는 상품은 UNKNOWN.
 */
@Service
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(
    name = "pmart.rag-query.products.enabled",
    havingValue = "true")
public class ProductAvailability {

  private static final Logger log = LoggerFactory.getLogger(ProductAvailability.class);

  private final ContentAvailabilityClient content;
  private final @Nullable SearchIndex index;
  private final boolean copies;
  private final @Nullable Integer lowStockThreshold;

  /** 판매 가능 사본의 허용 지연(2026-11-30 사용자 "너가 말한대로" 2분 — 지시서 §7.4). 없으면 최신성을 보지 않는다. */
  private final java.time.@Nullable Duration maxDelay;

  private final java.time.Clock clock;

  /** 최신성: CURRENT·STALE(허용 지연 넘음 — 판매 가능 모두 UNKNOWN)·UNAVAILABLE(확인 신호 없음·읽기 실패). */
  public record Freshness(java.time.@Nullable Instant asOf, String state) {
    public static final Freshness NOT_CHECKED = new Freshness(null, "CURRENT");
  }

  /** 판매 가능 + 그 기준 시각·최신성. */
  public record Detailed(
      @Nullable Map<String, ListAvailability.Result> results, Freshness freshness) {}

  public ProductAvailability(ContentAvailabilityClient content) {
    this(content, null, false, null, null, java.time.Clock.systemUTC());
  }

  @org.springframework.beans.factory.annotation.Autowired
  public ProductAvailability(
      ContentAvailabilityClient content,
      @Nullable SearchIndex index,
      @Value("${pmart.search.copies.enabled:true}") boolean copies,
      @Value("${pmart.search.low-stock-threshold:#{null}}") @Nullable Integer lowStockThreshold,
      @Value("${pmart.search.availability-max-delay:#{null}}")
          java.time.@Nullable Duration maxDelay,
      java.time.Clock clock) {
    this.maxDelay = maxDelay;
    this.clock = clock;
    this.content = content;
    this.index = index;
    this.copies = copies && index != null;
    this.lowStockThreshold = lowStockThreshold;
  }

  /** 상품 ID → AVAILABLE·SOLD_OUT·UNKNOWN. mfcId 가 없거나 주소 설정이 없으면 null(칸을 비운다). */
  public @Nullable Map<String, String> of(List<String> productIds, @Nullable String mfcId) {
    Map<String, ListAvailability.Result> d = detailed(productIds, mfcId);
    if (d == null) {
      return null;
    }
    Map<String, String> out = new HashMap<>();
    d.forEach((k, v) -> out.put(k, v.state()));
    return out;
  }

  /** 상품 ID → 판매 가능 여부 + "N개 남음"(BR-100 R7). mfcId 가 없으면 null. */
  public @Nullable Map<String, ListAvailability.Result> detailed(
      List<String> productIds, @Nullable String mfcId) {
    if (mfcId == null || mfcId.isBlank() || (!copies && !content.enabled())) {
      return null;
    }
    Map<String, ListAvailability.Result> out = new HashMap<>();
    if (productIds.isEmpty()) {
      return out;
    }
    Map<String, List<ListAvailability.Option>> options;
    try {
      options = copies ? fromCopy(productIds, mfcId) : content.options(productIds, mfcId);
    } catch (RuntimeException e) {
      // 상품 ID·센터는 남기지 않는다(예외 종류만)
      log.warn("목록 가용 조회 실패 — UNKNOWN 으로: {}", e.getClass().getSimpleName());
      options = Map.of();
    }
    for (String id : productIds) {
      List<ListAvailability.Option> o = options.get(id);
      out.put(
          id,
          o == null
              ? new ListAvailability.Result(ListAvailability.UNKNOWN, null)
              : new ListAvailability.Result(
                  ListAvailability.of(o), ListAvailability.lowStockQty(o)));
    }
    return out;
  }

  /**
   * 판매 가능 + 최신성(지시서 §7.4). 허용 지연이 정해져 있고 사본 모드면 센터 확인 신호({@code {mfcId}:_checkpoint} —
   * mfc-inventory SkuAvailabilityCheckpoint, 30초마다)의 시각을 본다: 없으면 UNAVAILABLE, 허용 지연을 넘으면 STALE — 둘
   * 다 판매 가능을 모두 UNKNOWN 으로(품절·0 으로 바꾸지 않고, 업무 API 로 우회하지 않는다). asOf = 확인 시각.
   */
  public Detailed detailedWithFreshness(List<String> productIds, @Nullable String mfcId) {
    Map<String, ListAvailability.Result> d = detailed(productIds, mfcId);
    if (d == null || maxDelay == null || !copies || index == null) {
      return new Detailed(d, Freshness.NOT_CHECKED);
    }
    Freshness f;
    try {
      f =
          index
              .get(SearchIndex.SKU_AVAILABILITY, mfcId + ":_checkpoint")
              .map(c -> java.time.Instant.parse(c.path("changedAt").asString()))
              .map(
                  at ->
                      new Freshness(
                          at,
                          java.time.Duration.between(at, clock.instant()).compareTo(maxDelay) > 0
                              ? "STALE"
                              : "CURRENT"))
              .orElse(new Freshness(null, "UNAVAILABLE"));
    } catch (RuntimeException e) {
      log.warn("판매 가능 확인 신호 조회 실패 — 모름으로: {}", e.getClass().getSimpleName());
      f = new Freshness(null, "UNAVAILABLE");
    }
    if ("CURRENT".equals(f.state())) {
      return new Detailed(d, f);
    }
    Map<String, ListAvailability.Result> unknown = new HashMap<>();
    d.keySet()
        .forEach(k -> unknown.put(k, new ListAvailability.Result(ListAvailability.UNKNOWN, null)));
    return new Detailed(unknown, f);
  }

  /** 사본 한 쪽 크기·최대 쪽 수(상품 100개 × 옵션 50개까지 — 넘으면 완전하지 않아 실패). */
  static final int COPY_PAGE = 1000;

  static final int MAX_COPY_PAGES = 5;

  /** 판매 가능 사본에서 상품 ID → 옵션(SKU) 목록. sku 순으로 쪽을 끝까지 읽는다(C-4). */
  Map<String, List<ListAvailability.Option>> fromCopy(List<String> productIds, String mfcId) {
    SearchIndex es = index;
    if (es == null) {
      throw new IllegalStateException("검색 색인 없음");
    }
    Map<String, List<ListAvailability.Option>> out = new HashMap<>();
    Map<String, java.util.Set<String>> seen = new HashMap<>();
    // 쪽 넘김(지시서 1011 C-4): 예전 고정 size=2000 한 번은 상품 100개 × 옵션 20개를 넘으면 뒤 옵션을 조용히 잃었다.
    // sku 순 search_after 로 끝까지, 상한(MAX_COPY_PAGES 쪽)을 넘으면 완전하지 않으므로 실패(→ 호출자가 모름으로).
    List<JsonNode> hitsAll = new ArrayList<>();
    @Nullable String after = null;
    for (int pageNo = 0; ; pageNo++) {
      if (pageNo >= MAX_COPY_PAGES) {
        throw new IllegalStateException("판매 가능 사본 쪽 상한 초과");
      }
      Map<String, Object> request = new LinkedHashMap<>();
      request.put("size", COPY_PAGE);
      request.put(
          "_source", List.of("productId", "sku", "shippableAvailableQty", "handlingEnabled"));
      request.put("sort", List.of(Map.of("sku", "asc")));
      request.put(
          "query",
          Map.of(
              "bool",
              Map.of(
                  "filter",
                  List.of(
                      Map.of("term", Map.of("mfcId", mfcId)),
                      Map.of("terms", Map.of("productId", productIds))))));
      if (after != null) {
        request.put("search_after", List.of(after));
      }
      JsonNode page = es.search(SearchIndex.SKU_AVAILABILITY, request).path("hits").path("hits");
      page.forEach(hitsAll::add);
      if (page.size() < COPY_PAGE) {
        break;
      }
      after = page.get(page.size() - 1).path("_source").path("sku").asString();
    }
    for (JsonNode h : hitsAll) {
      JsonNode d = h.path("_source");
      JsonNode sh = d.path("shippableAvailableQty");
      seen.computeIfAbsent(d.path("productId").asString(""), k -> new java.util.HashSet<>())
          .add(d.path("sku").asString(""));
      out.computeIfAbsent(d.path("productId").asString(""), k -> new ArrayList<>())
          .add(
              ListAvailability.option(
                  sh.isNumber() ? sh.asInt() : null,
                  d.path("handlingEnabled").asBoolean(false),
                  lowStockThreshold));
    }
    lastSeen.set(seen);
    return out;
  }

  /** 마지막 사본 조회에서 상품마다 본 SKU(옵션 완전성 — 같은 요청 스레드에서 detailed 바로 뒤에 읽는다). */
  private final ThreadLocal<Map<String, java.util.Set<String>>> lastSeen =
      ThreadLocal.withInitial(Map::of);

  /**
   * 옵션 집합 완전성(지시서 §7.2, 1011 C-4): 상품의 <b>기대 SKU 집합 전체</b>(색인 skuIds) 중 하나라도 사본에 없으면 옵션이 다 왔다고 볼 수
   * 없다 — "모두 품절"(SOLD_OUT)을 단정하지 않고 UNKNOWN, "N개 남음"은 일부 옵션의 합일 수 있어 비운다. 다른 옵션이 판매 가능이면 AVAILABLE
   * 그대로(현행 정책: 어느 하나라도 가능 → 가능 — "일부 옵션 판매 가능"이지 "모든 옵션 완비"는 아니다). 판매 집계 정책(대표 SKU 기준)은 바꾸지 않는다.
   *
   * @param expected 상품 ID → 기대 SKU 집합(없으면 검사 안 함)
   */
  public Detailed withCompleteness(Detailed d, Map<String, java.util.Set<String>> expected) {
    Map<String, ListAvailability.Result> r = d.results();
    if (r == null || !copies) {
      return d;
    }
    Map<String, java.util.Set<String>> seen = lastSeen.get();
    lastSeen.remove();
    Map<String, ListAvailability.Result> out = new HashMap<>(r);
    expected.forEach(
        (productId, skus) -> {
          ListAvailability.Result cur = out.get(productId);
          if (cur == null
              || skus.isEmpty()
              || seen.getOrDefault(productId, java.util.Set.of()).containsAll(skus)) {
            return;
          }
          if (ListAvailability.SOLD_OUT.equals(cur.state()) || cur.lowStockQty() != null) {
            out.put(
                productId,
                new ListAvailability.Result(
                    ListAvailability.SOLD_OUT.equals(cur.state())
                        ? ListAvailability.UNKNOWN
                        : cur.state(),
                    null));
          }
        });
    return new Detailed(out, d.freshness());
  }
}
