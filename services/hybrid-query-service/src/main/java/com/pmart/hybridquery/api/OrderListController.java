package com.pmart.hybridquery.api;

import com.pmart.common.security.PmartPrincipal;
import com.pmart.common.web.ErrorCode;
import com.pmart.common.web.PmartException;
import com.pmart.hybridquery.api.generated.OrderListApi;
import com.pmart.hybridquery.api.generated.model.ListOrders200Response;
import com.pmart.hybridquery.api.generated.model.ListOrders200ResponseItemsInner;
import com.pmart.hybridquery.api.generated.model.ListOrders200ResponseItemsInnerLinesInner;
import com.pmart.hybridquery.api.generated.model.ListOrders200ResponseItemsInnerRepresentativeItem;
import com.pmart.hybridquery.api.generated.model.SearchProducts200ResponsePage;
import com.pmart.hybridquery.application.RagQueryProperties;
import com.pmart.hybridquery.domain.OrderListRules;
import com.pmart.hybridquery.domain.OrderScope;
import com.pmart.hybridquery.infrastructure.EsOrders;
import com.pmart.hybridquery.product.infrastructure.SearchIndex;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/**
 * 고객 본인 주문 목록을 검색 사본(order-search)으로(지시서 1011 §7, 2026-12-01). order-service listOrders(0.28.0) 와
 * 같은 파라미터·같은 줄 모양 — 게이트웨이는 GET /api/v1/orders 하나만 이리로 보낸다. 고객 ID 는 토큰에서만, 범위는 주문 질문과 같은 {@link
 * OrderScope}(본인·숨기지 않은 주문). 커서는 고객·조건·첫 쪽 날짜에 묶는다. 사본을 못 읽으면 503(빈 목록과 구분).
 */
@RestController
public class OrderListController implements OrderListApi {

  private static final Logger log = LoggerFactory.getLogger(OrderListController.class);

  static final Set<String> STATUSES =
      Set.of(
          "DRAFT",
          "RESOURCE_PENDING",
          "PAYMENT_PENDING",
          "PAYMENT_UNKNOWN",
          "CONFIRMED",
          "PREPARING",
          "PARTIALLY_HANDED_OVER",
          "IN_DELIVERY",
          "PARTIALLY_DELIVERED",
          "COMPLETED",
          "CANCELLED",
          "EXPIRED");

  /** 줄 수 상한(계약 lines maxItems 5). */
  static final int MAX_LINES = 5;

  private final RagQueryProperties props;
  private final EsOrders orders;
  private final ObjectProvider<SearchIndex> products;
  private final ObjectProvider<com.pmart.hybridquery.product.application.ProductSearch>
      productSearch;
  private final Clock clock;

  /** 상품 낱말로 찾는 상품 검색 상위 수(주문행 productId 로 거른다). */
  static final int KEYWORD_PRODUCTS = 30;

  public OrderListController(
      RagQueryProperties props,
      EsOrders orders,
      ObjectProvider<SearchIndex> products,
      ObjectProvider<com.pmart.hybridquery.product.application.ProductSearch> productSearch,
      ObjectProvider<Clock> clock) {
    this.props = props;
    this.orders = orders;
    this.products = products;
    this.productSearch = productSearch;
    this.clock = clock.getIfAvailable(Clock::systemUTC); // 시계 빈이 없는 구성(기능별 켬)도 있다
  }

  @Override
  public ResponseEntity<ListOrders200Response> listOrders(
      Integer size,
      @Nullable String cursor,
      @Nullable String status,
      @Nullable LocalDate from,
      @Nullable LocalDate to,
      @Nullable String q) {
    PmartPrincipal p = PmartPrincipal.current().orElse(null);
    if (p == null || p.type() != PmartPrincipal.PrincipalType.CUSTOMER) {
      throw new PmartException(ErrorCode.FORBIDDEN, "회원 고객만 볼 수 있습니다.");
    }
    if (props.orders() == null || !props.orders().enabled()) {
      throw PmartException.dependencyUnavailable("주문 조회가 꺼져 있습니다.", null);
    }
    if (status != null && !STATUSES.contains(status)) {
      throw new PmartException(ErrorCode.VALIDATION_FAILED, "알 수 없는 주문 상태입니다.");
    }
    int n = size == null ? 50 : size;
    String query;
    OrderListRules.Cursor after = null;
    LocalDate firstDay;
    OrderListRules.Period period;
    String binding;
    try {
      query = OrderListRules.query(q);
      if (cursor != null) {
        after = OrderListRules.decode(cursor);
        firstDay = after.firstPageDay();
      } else {
        firstDay = LocalDate.now(clock.withZone(OrderListRules.SEOUL));
      }
      binding = OrderListRules.binding(p.subject(), status, from, to, query, firstDay);
      if (after != null && !after.binding().equals(binding)) {
        // 다른 고객·다른 조건에 준 커서 — 존재 여부를 드러내지 않고 같은 400
        throw new OrderListRules.InvalidRequest("잘못된 커서입니다. 처음부터 다시 조회하세요.");
      }
      period = OrderListRules.period(from, to, firstDay);
    } catch (OrderListRules.InvalidRequest e) {
      throw new PmartException(ErrorCode.VALIDATION_FAILED, e.getMessage());
    }
    // 0.20.0 문장 이해(2026-12-02 사용자 "문장 이해 검색"): q 에서 상태·기간·상품 낱말 — 파라미터가 먼저, 첫 쪽 날짜 기준(커서와 같게)
    com.pmart.hybridquery.domain.OrderSearchText.Parsed parsed =
        query == null ? null : com.pmart.hybridquery.domain.OrderSearchText.parse(query, firstDay);
    List<String> textStatuses = parsed != null && status == null ? parsed.statuses() : List.of();
    if (parsed != null && from == null && to == null && parsed.from() != null) {
      period = new OrderListRules.Period(parsed.from(), parsed.to());
    }
    String keyword = parsed == null ? null : parsed.keyword();
    List<Map<String, Object>> filter =
        new ArrayList<>(
            OrderScope.filter(true, p.subject(), List.of(), List.of())
                .orElseThrow(() -> new PmartException(ErrorCode.FORBIDDEN, "회원 고객만 볼 수 있습니다.")));
    if (status != null) {
      filter.add(Map.of("term", Map.of("status", status)));
    } else if (!textStatuses.isEmpty()) {
      filter.add(Map.of("terms", Map.of("status", textStatuses)));
    }
    Map<String, Object> range = new HashMap<>();
    if (period.from() != null) {
      range.put("gte", period.from().toString());
    }
    if (period.to() != null) {
      range.put("lt", period.to().toString());
    }
    if (!range.isEmpty()) {
      filter.add(Map.of("range", Map.of("confirmedAt", range)));
    }
    if (keyword != null) {
      // 상품 낱말: 상품명 부분 일치(그대로·띄어쓰기 없앤 것) 또는 상품 검색 상위 상품(동의어·벡터 보완)의 주문행
      List<Map<String, Object>> should = new ArrayList<>();
      for (String v : new java.util.LinkedHashSet<>(List.of(keyword, keyword.replace(" ", "")))) {
        should.add(
            Map.of(
                "wildcard",
                Map.of(
                    "lines.productName.keyword",
                    Map.of("value", OrderListRules.wildcard(v), "case_insensitive", true))));
      }
      List<String> ids = keywordProducts(keyword);
      if (!ids.isEmpty()) {
        should.add(Map.of("terms", Map.of("lines.productId", ids)));
      }
      filter.add(
          Map.of(
              "nested",
              Map.of(
                  "path",
                  "lines",
                  "query",
                  Map.of("bool", Map.of("should", should, "minimum_should_match", 1)))));
    }
    List<EsOrders.Hit> hits;
    try {
      hits =
          orders.page(props.orders().alias(), filter, after == null ? null : after.after(), n + 1);
    } catch (RuntimeException e) {
      log.warn("고객 주문 목록 사본 조회 실패 — {}", e.getClass().getSimpleName());
      throw PmartException.dependencyUnavailable("주문 목록을 불러오지 못했습니다.", e);
    }
    boolean more = hits.size() > n;
    List<EsOrders.Hit> page = more ? hits.subList(0, n) : hits;
    Map<String, String> images = images(page);
    ListOrders200Response out = new ListOrders200Response();
    out.setItems(new ArrayList<>());
    String asOf = null;
    for (EsOrders.Hit h : page) {
      out.addItemsItem(summary(h.source(), images));
      String at = h.source().path("indexedAt").asString(null);
      if (at != null && (asOf == null || at.compareTo(asOf) > 0)) {
        asOf = at;
      }
    }
    String next = null;
    if (more && !page.isEmpty()) {
      EsOrders.Hit last = page.get(page.size() - 1);
      next =
          OrderListRules.encode(
              new OrderListRules.Cursor(
                  last.sort().path(0).asLong(), last.sort().path(1).asString(), binding, firstDay));
    }
    out.page(new SearchProducts200ResponsePage().nextCursor(next).size(page.size()));
    out.asOf(asOf == null ? null : OffsetDateTime.ofInstant(Instant.parse(asOf), ZoneOffset.UTC));
    out.queryLabel(parsed == null ? null : parsed.label());
    log.info(
        "고객 주문 목록 건수={} 다음쪽={} 상태조건={} 기간조건={} 검색어={} 글상태={} 글기간={} 상품낱말={}",
        page.size(),
        more,
        status != null,
        from != null || to != null,
        query != null,
        !textStatuses.isEmpty(),
        parsed != null && parsed.from() != null,
        keyword != null);
    return ResponseEntity.ok(out);
  }

  /** 상품 낱말 → 상품 검색 상위 상품 ID(센터·취급 무관). 상품 검색이 꺼져 있거나 실패하면 빈 목록(상품명 부분 일치만). */
  private List<String> keywordProducts(String keyword) {
    var search = productSearch.getIfAvailable();
    if (search == null) {
      return List.of();
    }
    try {
      return search
          .search(
              keyword,
              null,
              null,
              true,
              com.pmart.hybridquery.product.application.ProductSearch.PriceRange.ANY,
              Map.of(),
              false,
              com.pmart.hybridquery.product.domain.SearchRules.Sort.RELEVANCE,
              KEYWORD_PRODUCTS,
              null)
          .items()
          .stream()
          .map(com.pmart.hybridquery.product.application.ProductSearch.Hit::productId)
          .toList();
    } catch (RuntimeException e) {
      log.warn("주문 검색 상품 낱말 — 상품 검색 실패, 상품명만: {}", e.getClass().getSimpleName());
      return List.of();
    }
  }

  /** 줄의 지금 상품 대표 사진(products 사본 imageUrl) — 상품 검색이 꺼져 있거나 못 읽으면 비운다(계약: 조회 실패면 null). */
  private Map<String, String> images(List<EsOrders.Hit> page) {
    SearchIndex es = products.getIfAvailable();
    Set<String> ids = new LinkedHashSet<>();
    for (EsOrders.Hit h : page) {
      int i = 0;
      for (JsonNode l : h.source().path("lines")) {
        if (i++ >= MAX_LINES) {
          break;
        }
        String id = l.path("productId").asString(null);
        if (id != null) {
          ids.add(id);
        }
      }
    }
    Map<String, String> out = new HashMap<>();
    if (es == null || ids.isEmpty()) {
      return out;
    }
    try {
      Map<String, Object> req = new HashMap<>();
      req.put("size", ids.size());
      req.put("_source", List.of("productId", "imageUrl"));
      req.put("query", Map.of("terms", Map.of("productId", List.copyOf(ids))));
      for (JsonNode d : es.search(SearchIndex.PRODUCTS, req).path("hits").path("hits")) {
        JsonNode s = d.path("_source");
        if (s.hasNonNull("imageUrl")) {
          out.put(s.path("productId").asString(), s.path("imageUrl").asString());
        }
      }
    } catch (RuntimeException e) {
      log.warn("주문 목록 상품 사진 조회 실패 — 사진 없이: {}", e.getClass().getSimpleName());
    }
    return out;
  }

  static ListOrders200ResponseItemsInner summary(JsonNode o, Map<String, String> images) {
    ListOrders200ResponseItemsInner s =
        new ListOrders200ResponseItemsInner()
            .orderId(o.path("orderId").asString())
            .orderNumber(o.path("orderNumber").asString(null))
            .mfcName(o.path("mfcName").asString(null));
    String status = o.path("status").asString(null);
    if (status != null && STATUSES.contains(status)) {
      s.status(ListOrders200ResponseItemsInner.StatusEnum.fromValue(status));
    }
    String confirmed = o.path("confirmedAt").asString(null);
    if (confirmed != null) {
      s.orderedAt(OffsetDateTime.ofInstant(Instant.parse(confirmed), ZoneOffset.UTC));
    }
    if (o.path("totalAmount").isNumber()) {
      s.totalAmount(o.path("totalAmount").asInt());
    }
    String mode = o.path("deliveryMode").asString(null);
    if (mode != null) {
      try {
        s.deliveryMode(ListOrders200ResponseItemsInner.DeliveryModeEnum.fromValue(mode));
      } catch (IllegalArgumentException e) {
        // 모르는 값은 비운다
      }
    }
    int itemCount = 0;
    List<ListOrders200ResponseItemsInnerLinesInner> lines = new ArrayList<>();
    JsonNode first = null;
    for (JsonNode l : o.path("lines")) {
      int qty = l.path("qty").asInt(0);
      itemCount += qty;
      if (first == null) {
        first = l;
      }
      if (lines.size() < MAX_LINES) {
        ListOrders200ResponseItemsInnerLinesInner x =
            new ListOrders200ResponseItemsInnerLinesInner()
                .orderLineId(l.path("orderLineId").asString())
                .sku(l.path("sku").asString(""))
                .productId(l.path("productId").asString(null))
                .productName(l.path("productName").asString(null))
                .optionLabel(l.path("optionLabel").asString(null))
                .quantity(qty)
                .lineAmount(Math.toIntExact(l.path("unitPrice").asLong(0) * (long) qty))
                .offerPromotionId(l.path("offerPromotionId").asString(null));
        String pid = l.path("productId").asString(null);
        x.imageUrl(pid == null ? null : images.get(pid));
        // 무료 수량을 모르면(옛 사건·백필 전) 유상·무료를 비운다 — 0 으로 지어내지 않음
        if (l.path("freeQuantity").isNumber()) {
          int free = l.path("freeQuantity").asInt();
          x.freeQuantity(free).paidQuantity(qty - free);
        }
        lines.add(x);
      }
    }
    s.itemCount(itemCount);
    s.lines(lines);
    if (first != null) {
      s.representativeItem(
          new ListOrders200ResponseItemsInnerRepresentativeItem()
              .productId(first.path("productId").asString(null))
              .sku(first.path("sku").asString(""))
              .productName(first.path("productName").asString(null))
              .optionLabel(first.path("optionLabel").asString(null))
              .quantity(first.path("qty").asInt(0)));
    }
    return s;
  }
}
