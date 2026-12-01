package com.pmart.hybridquery.product.api;

import com.pmart.common.security.PmartPrincipal;
import com.pmart.common.web.ErrorCode;
import com.pmart.common.web.PmartException;
import com.pmart.hybridquery.api.generated.SearchApi;
import com.pmart.hybridquery.api.generated.model.SearchProducts200Response;
import com.pmart.hybridquery.api.generated.model.SearchProducts200ResponseAsOf;
import com.pmart.hybridquery.api.generated.model.SearchProducts200ResponseItemsInner;
import com.pmart.hybridquery.api.generated.model.SearchProducts200ResponseItemsInnerAllergens;
import com.pmart.hybridquery.api.generated.model.SearchProducts200ResponseItemsInnerNutrition;
import com.pmart.hybridquery.api.generated.model.SearchProducts200ResponsePage;
import com.pmart.hybridquery.product.application.CorrectedSearch;
import com.pmart.hybridquery.product.application.ProductAvailability;
import com.pmart.hybridquery.product.application.ProductSearch;
import com.pmart.hybridquery.product.application.SearchActivity;
import com.pmart.hybridquery.product.domain.LabelRules;
import com.pmart.hybridquery.product.domain.ListAvailability;
import com.pmart.hybridquery.product.domain.NutritionWords;
import com.pmart.hybridquery.product.domain.PriceCondition;
import com.pmart.hybridquery.product.domain.QueryPreference;
import com.pmart.hybridquery.product.domain.SearchRules;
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
  // 검색 조회 전부 rag-query 로(ADR-0106, 2026-12-01) — 자동완성·필터·카테고리 이미지·0건 검색어
  private final com.pmart.hybridquery.product.application.PopularKeywords popular;
  private final com.pmart.hybridquery.product.infrastructure.CategoryTreeClient categories;
  private final com.pmart.hybridquery.product.application.CategoryImages categoryImages;
  private final com.pmart.hybridquery.product.application.ZeroResultKeywords zeroResults;

  public ProductSearchController(
      ProductSearch search,
      CorrectedSearch corrected,
      SearchActivity activity,
      ProductAvailability availability,
      Clock clock,
      org.springframework.beans.factory.ObjectProvider<io.micrometer.core.instrument.MeterRegistry>
          meters,
      com.pmart.hybridquery.product.application.PopularKeywords popular,
      com.pmart.hybridquery.product.infrastructure.CategoryTreeClient categories,
      com.pmart.hybridquery.product.application.CategoryImages categoryImages,
      com.pmart.hybridquery.product.application.ZeroResultKeywords zeroResults) {
    this.popular = popular;
    this.categories = categories;
    this.categoryImages = categoryImages;
    this.zeroResults = zeroResults;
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
    String typed = q; // 최근 검색어·검색 기록은 고객이 친 그대로
    // 검색어 안의 가격 조건(지시서 1011 §6.2): 파라미터가 없을 때만 — 파라미터가 이긴다. 뗀 검색어로 찾는다
    // 모든 쪽에서 같은 규칙으로 — 다음 쪽도 같은 검색어를 보내므로 첫 쪽과 같은 조건이 된다(2026-12-01 고침: 전에는 첫 쪽만 풀어 둘째 쪽부터
    // 가격 조건이 빠졌다)
    PriceCondition.Parsed parsed =
        minPrice == null && maxPrice == null
            ? PriceCondition.parse(q)
            : new PriceCondition.Parsed(q, null, null, "");
    boolean fromQuery = parsed.min() != null || parsed.max() != null;
    if (fromQuery) {
      q = parsed.query();
      minPrice = parsed.min();
      maxPrice = parsed.max();
    }
    // 취향·평가 낱말("저렴한·맛있는·추천")은 거르는 조건이 아니다 — 필수 키워드에서 뗀다(지시서 1011 §8.1). 정렬은 바꾸지 않는다
    q = QueryPreference.strip(q).query();
    // 영양 강조 낱말("저당 과자")은 기존 영양 필터로(지시서 1011 §6.2) — 원천 영양 값으로만, 화면에서 영양 필터를 이미 골랐으면 그것을 따른다
    List<String> effectiveFilters = filters;
    {
      NutritionWords.Parsed nw = NutritionWords.parse(q);
      boolean picked =
          filters != null
              && filters.stream()
                  .anyMatch(f -> f != null && f.startsWith(LabelRules.NUTRITION_KEY + "."));
      if (!nw.options().isEmpty() && !picked) {
        q = nw.query();
        effectiveFilters = new java.util.ArrayList<>(filters == null ? List.of() : filters);
        for (String o : nw.options()) {
          effectiveFilters.add(LabelRules.NUTRITION_KEY + "." + o);
        }
      }
    }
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
              SearchRules.parseFilters(effectiveFilters),
              Boolean.TRUE.equals(onSale),
              SearchRules.sort(sort),
              size,
              cursor,
              Boolean.TRUE.equals(noCorrection));
    } catch (SearchRules.InvalidCursorException e) {
      throw new PmartException(ErrorCode.VALIDATION_FAILED, "잘못된 커서입니다. 처음부터 다시 조회하세요.");
    }
    ProductSearch.Result r = o.result();
    activity.searched(PmartPrincipal.current().orElse(null), typed, cursor, o.originalTotal());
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
    Map<String, java.util.Set<String>> expected = new java.util.HashMap<>();
    java.util.stream.Stream.concat(r.items().stream(), similar.stream())
        .filter(h -> !h.skuIds().isEmpty())
        .forEach(h -> expected.put(h.productId(), new java.util.HashSet<>(h.skuIds())));
    detailed = availability.withCompleteness(detailed, expected);
    Map<String, ListAvailability.Result> detail = detailed.results();
    // asOf·freshness(지시서 §7.4): 센터를 준 검색은 판매 가능 사본의 확인 시각·최신성. 센터 없는 검색은 응답 시각 CURRENT —
    // 원본 DB 최신성 보장이 아니다(계약 0.17.2). 상품·가격 사본 지연은 운영 경보(Kafka 소비 지연)로 본다 — 별도 신선도 구조는
    // 두지 않는다(2026-12-01 사용자 결정)
    ProductAvailability.Freshness fr = detailed.freshness();
    OffsetDateTime asOf =
        fr.asOf() != null
            ? OffsetDateTime.ofInstant(fr.asOf(), ZoneOffset.UTC)
            : "UNAVAILABLE".equals(fr.state())
                ? null
                : OffsetDateTime.now(clock).withOffsetSameInstant(ZoneOffset.UTC);
    // 응답 시간(지시서 §10.4 — 단계별 p50/p95): pmart.search.product.request{exit}. 버킷은 Micrometer 기본
    // 히스토그램(2026-12-01 — 전에는 설정에 버킷이 없어 count·sum·max 만 나갔다)
    io.micrometer.core.instrument.MeterRegistry m = meters;
    if (m != null) {
      io.micrometer.core.instrument.Timer.builder("pmart.search.product.request")
          .description("상품 검색 응답 시간(끝난 단계별)")
          .publishPercentileHistogram()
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
                .appliedPriceRange(
                    minPrice == null && maxPrice == null
                        ? null
                        : new com.pmart.hybridquery.api.generated.model
                                .SearchProducts200ResponseAppliedPriceRange()
                            .min(minPrice)
                            .max(maxPrice)
                            .source(
                                fromQuery
                                    ? com.pmart.hybridquery.api.generated.model
                                        .SearchProducts200ResponseAppliedPriceRange.SourceEnum.QUERY
                                    : com.pmart.hybridquery.api.generated.model
                                        .SearchProducts200ResponseAppliedPriceRange.SourceEnum
                                        .PARAM)
                            .text(fromQuery ? parsed.text() : null))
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

  // ---- 검색 조회(ADR-0106, 2026-12-01 — search-service SearchController 와 같은 응답. LLM·임베딩·판정기 없음, ES 를
  // 바로) ----

  private com.pmart.hybridquery.api.generated.model.SearchProducts200ResponseAsOf nowAsOf() {
    return new com.pmart.hybridquery.api.generated.model.SearchProducts200ResponseAsOf()
        .asOf(OffsetDateTime.now(clock).withOffsetSameInstant(ZoneOffset.UTC))
        .freshness(
            com.pmart.hybridquery.api.generated.model.SearchProducts200ResponseAsOf.FreshnessEnum
                .CURRENT);
  }

  /** 자동완성·추천 키워드 — q 없음·공백뿐이면 인기 키워드만(0.5.2). 후보가 없으면 고친 검색어로(ADR-0073). */
  @Override
  public ResponseEntity<com.pmart.hybridquery.api.generated.model.GetSearchSuggestions200Response>
      getSearchSuggestions(@Nullable String q, Integer limit) {
    List<String> keywords =
        com.pmart.hybridquery.product.domain.SearchRules.normalizeQuery(q) == null
            ? List.of()
            : corrected.suggestions(q, limit == null ? 10 : limit);
    return ResponseEntity.ok(
        new com.pmart.hybridquery.api.generated.model.GetSearchSuggestions200Response()
            .keywords(keywords)
            .popular(popular.current())); // 메모리 사본. 설정 없음·집계 실패면 빈 목록
  }

  /** 필터 — 색인 집계(지금 조건의 건수) + product-service 필터 패널의 이름·선택 방식·옵션 순서. */
  @Override
  public ResponseEntity<com.pmart.hybridquery.api.generated.model.GetSearchFilters200Response>
      getSearchFilters(
          @Nullable String q, @Nullable String categoryId, @Nullable String mfcId, Boolean onSale) {
    var facets = search.facets(q, categoryId, Boolean.TRUE.equals(onSale));
    var attributes =
        com.pmart.hybridquery.product.application.FilterAttributes.build(
                facets,
                categories.filterGroupsFor(categoryId),
                facets.isEmpty() ? java.util.Map.of() : categories.allFilterGroups())
            .stream()
            .map(
                a ->
                    new com.pmart.hybridquery.api.generated.model
                            .GetSearchFilters200ResponseAttributesInner()
                        .key(a.key())
                        .label(a.label())
                        .multiSelect(a.multiSelect())
                        .values(
                            a.values().stream()
                                .map(
                                    v ->
                                        new com.pmart.hybridquery.api.generated.model
                                                .GetSearchFilters200ResponseAttributesInnerValuesInner()
                                            .value(v.value())
                                            .label(v.value())
                                            .count((int) v.count()))
                                .toList()))
            .toList();
    return ResponseEntity.ok(
        new com.pmart.hybridquery.api.generated.model.GetSearchFilters200Response()
            .attributes(attributes)
            .asOf(nowAsOf()));
  }

  /** 카테고리 대표 사진(BR-89 — 인기 1위 상품, 5분 사본). */
  @Override
  public ResponseEntity<com.pmart.hybridquery.api.generated.model.GetCategoryImages200Response>
      getCategoryImages(@Nullable String mfcId) {
    return ResponseEntity.ok(
        new com.pmart.hybridquery.api.generated.model.GetCategoryImages200Response()
            .items(
                categoryImages.of(mfcId).stream()
                    .map(
                        i ->
                            new com.pmart.hybridquery.api.generated.model
                                    .GetCategoryImages200ResponseItemsInner()
                                .categoryId(i.categoryId())
                                .imageUrl(i.imageUrl())
                                .productId(i.productId()))
                    .toList())
            .asOf(nowAsOf()));
  }

  /** 결과 0건 검색어(ADR-0073) — MD·OPERATOR_ADMIN. */
  @Override
  public ResponseEntity<com.pmart.hybridquery.api.generated.model.ListZeroResultKeywords200Response>
      listZeroResultKeywords(Integer days, Integer size) {
    com.pmart.common.security.PmartPrincipal who =
        com.pmart.common.security.PmartPrincipal.current().orElse(null);
    if (who == null || !(who.hasRole("MD") || who.hasRole("OPERATOR_ADMIN"))) {
      throw new com.pmart.common.web.PmartException(
          com.pmart.common.web.ErrorCode.FORBIDDEN, "상품 담당(MD)·운영 관리자만 볼 수 있습니다.");
    }
    var rows = zeroResults.list(days, size == null ? 50 : size);
    return ResponseEntity.ok(
        new com.pmart.hybridquery.api.generated.model.ListZeroResultKeywords200Response()
            .days(days)
            .items(
                rows.stream()
                    .map(
                        x ->
                            new com.pmart.hybridquery.api.generated.model
                                    .ListZeroResultKeywords200ResponseItemsInner()
                                .keyword(x.keyword())
                                .searches((int) x.searches())
                                .searchers((int) x.searchers())
                                .lastSearchedAt(
                                    x.lastSearchedAt() == null
                                        ? null
                                        : x.lastSearchedAt().atOffset(ZoneOffset.UTC)))
                    .toList())
            .asOf(nowAsOf()));
  }
}
