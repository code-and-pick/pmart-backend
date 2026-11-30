package com.pmart.ragquery.product.api;

import com.pmart.common.security.PmartPrincipal;
import com.pmart.common.web.ErrorCode;
import com.pmart.common.web.PmartException;
import com.pmart.ragquery.api.generated.SearchApi;
import com.pmart.ragquery.api.generated.model.SearchProducts200Response;
import com.pmart.ragquery.api.generated.model.SearchProducts200ResponseAsOf;
import com.pmart.ragquery.api.generated.model.SearchProducts200ResponseItemsInner;
import com.pmart.ragquery.api.generated.model.SearchProducts200ResponseItemsInnerAllergens;
import com.pmart.ragquery.api.generated.model.SearchProducts200ResponseItemsInnerNutrition;
import com.pmart.ragquery.api.generated.model.SearchProducts200ResponsePage;
import com.pmart.ragquery.product.application.CorrectedSearch;
import com.pmart.ragquery.product.application.ProductAvailability;
import com.pmart.ragquery.product.application.ProductSearch;
import com.pmart.ragquery.product.application.SearchActivity;
import com.pmart.ragquery.product.domain.ListAvailability;
import com.pmart.ragquery.product.domain.SearchRules;
import java.net.URI;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

/**
 * 상품 검색 {@code GET /search/products}(ADR-0104 초안, 2026-11-30) — search-service {@code
 * SearchController.searchProducts} 와 같은 요청·응답·순서(교정 → 기록 → 0건이면 비슷한 상품 → 판매 가능 사본). 판매 가능·카테고리는 ES
 * 사본만 읽는다. 설정 {@code pmart.rag-query.products.enabled} 가 켜질 때만 — 게이트웨이 전환 전에는 그림자 비교용.
 */
@RestController
@ConditionalOnProperty(name = "pmart.rag-query.products.enabled", havingValue = "true")
public class ProductSearchController implements SearchApi {

  private static final tools.jackson.databind.json.JsonMapper JSON =
      tools.jackson.databind.json.JsonMapper.builder().build();

  private final ProductSearch search;
  private final CorrectedSearch corrected;
  private final SearchActivity activity;
  private final ProductAvailability availability;
  private final Clock clock;
  private final io.micrometer.core.instrument.@Nullable MeterRegistry meters;

  public ProductSearchController(
      ProductSearch search,
      CorrectedSearch corrected,
      SearchActivity activity,
      ProductAvailability availability,
      Clock clock,
      org.springframework.beans.factory.ObjectProvider<io.micrometer.core.instrument.MeterRegistry>
          meters) {
    this.meters = meters.getIfAvailable();
    this.search = search;
    this.corrected = corrected;
    this.activity = activity;
    this.availability = availability;
    this.clock = clock;
  }

  @Override
  public ResponseEntity<SearchProducts200Response> searchProducts(
      @Nullable String q,
      @Nullable String categoryId,
      @Nullable String mfcId,
      String sort,
      @Nullable List<String> filters,
      Boolean includeNotCarried,
      @Nullable Long minPrice,
      @Nullable Long maxPrice,
      Boolean noCorrection,
      Boolean onSale,
      Integer size,
      @Nullable String cursor) {
    long started = System.nanoTime();
    ProductSearch.PriceRange price;
    try {
      price = new ProductSearch.PriceRange(minPrice, maxPrice);
    } catch (IllegalArgumentException e) {
      throw new PmartException(ErrorCode.VALIDATION_FAILED, "최저 가격이 최고 가격보다 큽니다.");
    }
    CorrectedSearch.Outcome o;
    try {
      o =
          corrected.search(
              q,
              categoryId,
              mfcId,
              Boolean.TRUE.equals(includeNotCarried),
              price,
              SearchRules.parseFilters(filters),
              Boolean.TRUE.equals(onSale),
              SearchRules.sort(sort),
              size,
              cursor,
              Boolean.TRUE.equals(noCorrection));
    } catch (SearchRules.InvalidCursorException e) {
      throw new PmartException(ErrorCode.VALIDATION_FAILED, "잘못된 커서입니다. 처음부터 다시 조회하세요.");
    }
    ProductSearch.Result r = o.result();
    activity.searched(PmartPrincipal.current().orElse(null), q, cursor, o.originalTotal());
    List<ProductSearch.Hit> similar =
        cursor == null && r.total() == 0 && SearchRules.normalizeQuery(q) != null
            ? search.similar(
                SearchRules.normalizeQuery(q), mfcId, Boolean.TRUE.equals(includeNotCarried))
            : List.of();
    ProductAvailability.Detailed detailed =
        availability.detailedWithFreshness(
            java.util.stream.Stream.concat(r.items().stream(), similar.stream())
                .map(ProductSearch.Hit::productId)
                .distinct()
                .toList(),
            mfcId);
    // 옵션 완전성(지시서 §7.2) — 대표 SKU 가 사본에 없으면 품절·N개 남음을 단정하지 않는다
    Map<String, String> representative = new java.util.HashMap<>();
    java.util.stream.Stream.concat(r.items().stream(), similar.stream())
        .filter(h -> h.representativeSku() != null)
        .forEach(h -> representative.put(h.productId(), h.representativeSku()));
    detailed = availability.withCompleteness(detailed, representative);
    Map<String, ListAvailability.Result> detail = detailed.results();
    // asOf·freshness(지시서 §7.4): 센터를 준 검색은 판매 가능 사본의 확인 시각·최신성. 센터 없는 검색은 지금 시각 CURRENT 그대로
    // (상품·가격 사본의 최신성 신호는 아직 없음 — 미연결 항목으로 보고)
    ProductAvailability.Freshness fr = detailed.freshness();
    OffsetDateTime asOf =
        fr.asOf() != null
            ? OffsetDateTime.ofInstant(fr.asOf(), ZoneOffset.UTC)
            : "UNAVAILABLE".equals(fr.state())
                ? null
                : OffsetDateTime.now(clock).withOffsetSameInstant(ZoneOffset.UTC);
    // 응답 시간(지시서 §10.4 — 단계별 p50/p95): pmart.search.product.request{exit}, 버킷은 설정
    // management.metrics.distribution.slo
    io.micrometer.core.instrument.MeterRegistry m = meters;
    if (m != null) {
      io.micrometer.core.instrument.Timer.builder("pmart.search.product.request")
          .description("상품 검색 응답 시간(끝난 단계별)")
          .tag("exit", r.exit().split(":")[0])
          .register(m)
          .record(System.nanoTime() - started, java.util.concurrent.TimeUnit.NANOSECONDS);
    }
    // 끝난 단계(ES·VECTOR:<사유>·KEYWORD…) — 측정·확인용 헤더(본문 계약은 그대로, 검색어는 넣지 않음)
    return ResponseEntity.ok()
        .header("X-Pmart-Search-Exit", r.exit())
        .body(
            new SearchProducts200Response()
                .query(SearchRules.normalizeQuery(q))
                .items(r.items().stream().map(h -> card(h, detail)).toList())
                .total((int) r.total())
                .page(
                    new SearchProducts200ResponsePage()
                        .nextCursor(r.nextCursor())
                        .size(r.items().size()))
                .appliedSort(
                    SearchProducts200Response.AppliedSortEnum.fromValue(r.appliedSort().name()))
                .correctedQuery(o.correctedQuery())
                .suggestedQuery(o.suggestedQuery())
                .appliedFilters(r.appliedFilters())
                .similarItems(
                    similar.isEmpty() ? null : similar.stream().map(h -> card(h, detail)).toList())
                .asOf(
                    new SearchProducts200ResponseAsOf()
                        .asOf(asOf)
                        .freshness(
                            SearchProducts200ResponseAsOf.FreshnessEnum.fromValue(fr.state()))));
  }

  /** 카드 + 판매 가능(센터를 줬을 때만, 없으면 UNKNOWN)·"N개 남음". */
  private static SearchProducts200ResponseItemsInner card(
      ProductSearch.Hit h, @Nullable Map<String, ListAvailability.Result> detail) {
    SearchProducts200ResponseItemsInner c = hit(h);
    if (detail == null) {
      return c;
    }
    ListAvailability.Result a =
        detail.getOrDefault(
            h.productId(), new ListAvailability.Result(ListAvailability.UNKNOWN, null));
    return c.availability(SearchProducts200ResponseItemsInner.AvailabilityEnum.fromValue(a.state()))
        .lowStockQty(a.lowStockQty());
  }

  private static SearchProducts200ResponseItemsInner hit(ProductSearch.Hit h) {
    return new SearchProducts200ResponseItemsInner()
        .productId(h.productId())
        .name(h.name())
        .imageUrl(h.imageUrl() == null ? null : URI.create(h.imageUrl()))
        .categoryPath(h.categoryPath())
        .representativeSku(h.representativeSku())
        .basePrice(h.basePrice() == null ? null : Math.toIntExact(h.basePrice()))
        .priceVersion(h.priceVersion())
        .salePrice(h.discount() == null ? null : Math.toIntExact(h.discount().salePrice()))
        .discountRatePercent(h.discount() == null ? null : h.discount().ratePercent())
        .discountName(h.discount() == null ? null : h.discount().name())
        .discountEndsAt(
            h.discount() == null || h.discount().endsAt() == null
                ? null
                : OffsetDateTime.ofInstant(h.discount().endsAt(), ZoneOffset.UTC))
        .saleState(SearchProducts200ResponseItemsInner.SaleStateEnum.fromValue(h.saleState()))
        .carried(h.carried())
        .rating(h.ratingAverage() == null ? null : java.math.BigDecimal.valueOf(h.ratingAverage()))
        .reviewCount(h.ratingCount())
        .nutrition(
            h.nutrition() == null
                ? null
                : JSON.convertValue(
                    h.nutrition(), SearchProducts200ResponseItemsInnerNutrition.class))
        .allergens(
            h.allergens() == null
                ? null
                : JSON.convertValue(
                    h.allergens(), SearchProducts200ResponseItemsInnerAllergens.class))
        .productVersion(h.productVersion());
  }
}
