package com.pmart.hybridquery.application;

import com.pmart.hybridquery.domain.CompareTargets;
import com.pmart.hybridquery.product.infrastructure.CategoryTreeClient;
import com.pmart.hybridquery.product.infrastructure.SearchIndex;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * 상품 비교표(지시서 1011 §8.2, 2026-12-01 사용자 결정 "코드 비교표만") — 모델 문장을 만들지 않는다. 대상 상품을 상품 사본(products)에서 찾고
 * 확인된 칸만 나란히 둔다. 모르는 칸은 null(확인 불가 — 모델 지식으로 채우지 않음). 수치 차이는 코드가 계산하되 영양 정보는 기준 단위가 같을 때만.
 */
@Component
public class ProductCompare {

  private static final Logger log = LoggerFactory.getLogger(ProductCompare.class);

  public enum Status {
    READY,
    NEED_TARGETS,
    UNAVAILABLE
  }

  /** 한 상품의 출처 — 상품 ID 와 사본 반영 시각(updatedAtMs). */
  public record Product(String query, String productId, String name, @Nullable String updatedAt) {}

  /** 한 줄. values 는 products 순서, null = 확인 불가. difference 는 코드가 계산한 값(두 상품·같은 기준일 때만, 그 밖 null). */
  public record Row(
      String field,
      String label,
      @Nullable String unit,
      List<@Nullable Object> values,
      @Nullable Object difference) {}

  /**
   * @param candidates NEED_TARGETS 일 때 낱말별 후보 이름(최대 3) — 대상을 지어내지 않고 고르게 한다
   */
  public record Comparison(
      Status status,
      List<String> targets,
      List<Product> products,
      List<Row> rows,
      Map<String, List<String>> candidates,
      String note) {}

  static final String NOTE = "상품 정보에 있는 값만 비교했어요. 비어 있는 칸은 확인할 수 없는 정보예요. 가격은 할인 전 기본가예요.";

  static final List<String> SOURCE =
      List.of(
          "productId",
          "name",
          "basePrice",
          "primaryCategoryId",
          "nutrition",
          "allergens",
          "ingredientTop3",
          "originText",
          "ratingAverage",
          "ratingCount",
          "saleState",
          "updatedAtMs");

  private final ObjectProvider<SearchIndex> index;
  private final ObjectProvider<CategoryTreeClient> categories;

  public ProductCompare(
      ObjectProvider<SearchIndex> index, ObjectProvider<CategoryTreeClient> categories) {
    this.index = index;
    this.categories = categories;
  }

  public Comparison compare(String question) {
    List<String> targets = CompareTargets.of(question);
    SearchIndex es = index.getIfAvailable();
    if (es == null) {
      return new Comparison(Status.UNAVAILABLE, targets, List.of(), List.of(), Map.of(), NOTE);
    }
    if (targets.size() < 2) {
      return new Comparison(
          Status.NEED_TARGETS,
          targets,
          List.of(),
          List.of(),
          Map.of(),
          "비교할 상품 두 개를 상품 이름으로 알려 주세요. 예: 신라면이랑 진라면 차이");
    }
    List<JsonNode> found = new ArrayList<>();
    List<Product> products = new ArrayList<>();
    Map<String, List<String>> candidates = new LinkedHashMap<>();
    try {
      for (String t : targets.subList(0, Math.min(targets.size(), 3))) {
        List<JsonNode> hits = lookup(es, t);
        JsonNode pick = pick(t, hits);
        if (pick == null) {
          candidates.put(t, hits.stream().map(h -> h.path("name").asString("")).limit(3).toList());
          continue;
        }
        found.add(pick);
        long upd = pick.path("updatedAtMs").asLong(0);
        products.add(
            new Product(
                t,
                pick.path("productId").asString(),
                pick.path("name").asString(""),
                upd > 0 ? Instant.ofEpochMilli(upd).toString() : null));
      }
    } catch (RuntimeException e) {
      log.warn("상품 비교 사본 조회 실패 — {}", e.getClass().getSimpleName());
      return new Comparison(Status.UNAVAILABLE, targets, List.of(), List.of(), Map.of(), NOTE);
    }
    if (!candidates.isEmpty() || found.size() < 2) {
      return new Comparison(
          Status.NEED_TARGETS,
          targets,
          products,
          List.of(),
          candidates,
          "어느 상품인지 확실하지 않아요. 후보 중에서 상품 이름을 골라 다시 물어봐 주세요.");
    }
    log.info("상품 비교표 상품={}개", found.size());
    return new Comparison(Status.READY, targets, products, rows(found), Map.of(), NOTE);
  }

  private static List<JsonNode> lookup(SearchIndex es, String term) {
    Map<String, Object> req = new LinkedHashMap<>();
    req.put("size", 5);
    req.put("_source", SOURCE);
    req.put(
        "query",
        Map.of(
            "bool",
            Map.of(
                "must",
                List.of(Map.of("match", Map.of("name", Map.of("query", term, "operator", "and")))),
                "must_not",
                List.of(Map.of("term", Map.of("saleState", "SALE_STOPPED"))))));
    List<JsonNode> out = new ArrayList<>();
    es.search(SearchIndex.PRODUCTS, req)
        .path("hits")
        .path("hits")
        .forEach(h -> out.add(h.path("_source")));
    return out;
  }

  /** 낱말(공백 무시)이 이름에 들어 있는 첫 상품 — 없으면 null(대상을 지어내지 않음). 이름에 든 상품이 여럿이면 가장 짧은 이름(가장 가까운 것). */
  static @Nullable JsonNode pick(String term, List<JsonNode> hits) {
    String t = term.replaceAll("\\s+", "");
    JsonNode best = null;
    for (JsonNode h : hits) {
      String name = h.path("name").asString("").replaceAll("\\s+", "");
      if (name.contains(t)
          && (best == null || name.length() < best.path("name").asString("").length())) {
        best = h;
      }
    }
    return best;
  }

  private List<Row> rows(List<JsonNode> ps) {
    List<Row> out = new ArrayList<>();
    out.add(row("basePrice", "기본가", "원", ps, p -> num(p.path("basePrice")), true));
    CategoryTreeClient cats = categories.getIfAvailable();
    out.add(
        row(
            "category",
            "카테고리",
            null,
            ps,
            p -> {
              String id = p.path("primaryCategoryId").asString(null);
              if (id == null || cats == null) {
                return null;
              }
              List<String> path = cats.path(id);
              return path.isEmpty() ? null : String.join(" > ", path);
            },
            false));
    // 영양 — 기준 단위가 모두 같을 때만 차이 계산
    List<String> bases =
        ps.stream().map(p -> p.path("nutrition").path("basisUnit").asString(null)).toList();
    boolean sameBasis = bases.stream().allMatch(b -> b != null && b.equals(bases.get(0)));
    out.add(
        row(
            "nutrition.basisUnit",
            "영양 기준",
            null,
            ps,
            p -> p.path("nutrition").path("basisUnit").asString(null),
            false));
    for (String[] n :
        new String[][] {
          {"energyKcal", "열량", "kcal"},
          {"sodiumMg", "나트륨", "mg"},
          {"sugarsG", "당류", "g"},
          {"proteinG", "단백질", "g"},
          {"fatG", "지방", "g"}
        }) {
      out.add(
          row(
              "nutrition." + n[0],
              n[1],
              n[2],
              ps,
              p -> num(p.path("nutrition").path(n[0])),
              sameBasis));
    }
    out.add(
        row(
            "allergens",
            "알레르기 유발 성분",
            null,
            ps,
            p -> {
              JsonNode c = p.path("allergens").path("contains");
              if (!c.isArray()) {
                return null;
              }
              List<String> l = new ArrayList<>();
              c.forEach(x -> l.add(x.asString()));
              return String.join(", ", l);
            },
            false));
    out.add(
        row(
            "ingredientTop3",
            "주요 원재료",
            null,
            ps,
            p -> {
              JsonNode c = p.path("ingredientTop3");
              if (!c.isArray() || c.isEmpty()) {
                return null;
              }
              List<String> l = new ArrayList<>();
              c.forEach(x -> l.add(x.asString()));
              return String.join(", ", l);
            },
            false));
    out.add(row("originText", "원산지", null, ps, p -> p.path("originText").asString(null), false));
    out.add(row("ratingAverage", "별점", null, ps, p -> num(p.path("ratingAverage")), false));
    out.add(row("ratingCount", "리뷰 수", "개", ps, p -> num(p.path("ratingCount")), false));
    return out;
  }

  private static @Nullable Object num(JsonNode n) {
    if (!n.isNumber()) {
      return null;
    }
    return n.isIntegralNumber() ? (Object) n.asLong() : (Object) n.asDouble();
  }

  private static Row row(
      String field,
      String label,
      @Nullable String unit,
      List<JsonNode> ps,
      java.util.function.Function<JsonNode, @Nullable Object> f,
      boolean diff) {
    List<@Nullable Object> values = new ArrayList<>();
    for (JsonNode p : ps) {
      values.add(f.apply(p));
    }
    Object d = null;
    if (diff
        && values.size() == 2
        && values.get(0) instanceof Number a
        && values.get(1) instanceof Number b) {
      double x = a.doubleValue() - b.doubleValue();
      d =
          (a instanceof Long && b instanceof Long)
              ? (Object) (long) x
              : (Object) (Math.round(x * 10) / 10.0);
    }
    return new Row(field, label, unit, values, d);
  }
}
