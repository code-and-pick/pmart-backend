package com.pmart.search.domain;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;

/**
 * 사람이 확정한 상품 꼬리표(지시서 1011 §4.4, 2026-12-01 사용자 "추천대로 해줘"). 정본은 저장소 파일 {@code
 * semantic/tag-decisions.json} (검토 문서 tag-review-request.md 에서 만든 것 — 바꾸면 PR). 모델이 꼬리표를 다시 만들어도 사람
 * 결정이 이긴다:
 *
 * <ul>
 *   <li>REMOVE: 그 상품에서 그 낱말을 버린다.
 *   <li>REPLACE: 그 낱말을 바꿀 말로(같은 말이 여러 번이면 하나로).
 *   <li>KEEP: 근거 글에 없어도 사람이 확인한 낱말 — 모델이 이번에 만들지 않았어도 넣는다.
 * </ul>
 *
 * 상품별 결정 지문을 원문 해시에 넣어, 결정이 바뀐 상품만 다시 만든다.
 */
public final class TagDecisions {

  record ForProduct(Set<String> remove, Map<String, String> replace, List<String> keep) {}

  public static final TagDecisions EMPTY = new TagDecisions("none", Map.of());

  private final String version;
  private final Map<String, ForProduct> byProduct;

  TagDecisions(String version, Map<String, ForProduct> byProduct) {
    this.version = version;
    this.byProduct = byProduct;
  }

  public static TagDecisions from(@Nullable JsonNode doc) {
    if (doc == null || !doc.path("decisions").isArray()) {
      return EMPTY;
    }
    Map<String, Set<String>> remove = new HashMap<>();
    Map<String, Map<String, String>> replace = new HashMap<>();
    Map<String, List<String>> keep = new HashMap<>();
    for (JsonNode d : doc.path("decisions")) {
      String id = d.path("productId").asString("");
      String tag = d.path("tag").asString("");
      if (id.isEmpty() || tag.isEmpty()) {
        continue;
      }
      switch (d.path("decision").asString("")) {
        case "REMOVE" -> remove.computeIfAbsent(id, k -> new LinkedHashSet<>()).add(tag);
        case "REPLACE" ->
            replace
                .computeIfAbsent(id, k -> new HashMap<>())
                .put(tag, d.path("replacement").asString(""));
        case "KEEP" -> keep.computeIfAbsent(id, k -> new ArrayList<>()).add(tag);
        default -> {
          // 모르는 결정은 무시(지어내지 않음)
        }
      }
    }
    Set<String> ids = new LinkedHashSet<>();
    ids.addAll(remove.keySet());
    ids.addAll(replace.keySet());
    ids.addAll(keep.keySet());
    Map<String, ForProduct> by = new HashMap<>();
    for (String id : ids) {
      by.put(
          id,
          new ForProduct(
              remove.getOrDefault(id, Set.of()),
              replace.getOrDefault(id, Map.of()),
              keep.getOrDefault(id, List.of())));
    }
    return new TagDecisions(doc.path("version").asString("unversioned"), Map.copyOf(by));
  }

  /** 모델 꼬리표에 사람 결정을 입힌다(순서 유지, 중복 없음). */
  public List<String> apply(String productId, List<String> tags) {
    ForProduct f = byProduct.get(productId);
    if (f == null) {
      return tags;
    }
    Set<String> out = new LinkedHashSet<>();
    for (String t : tags) {
      if (f.remove().contains(t)) {
        continue;
      }
      String r = f.replace().get(t);
      if (r != null) {
        if (!r.isBlank()) {
          out.add(r);
        }
        continue;
      }
      out.add(t);
    }
    out.addAll(f.keep());
    return new ArrayList<>(out);
  }

  /** 원문 해시에 넣을 상품별 결정 지문 — 결정 없는 상품은 "" (해시가 바뀌지 않아 다시 만들지 않는다). */
  public String fingerprint(String productId) {
    ForProduct f = byProduct.get(productId);
    if (f == null) {
      return "";
    }
    return version
        + "|r="
        + new java.util.TreeSet<>(f.remove())
        + "|p="
        + new java.util.TreeMap<>(f.replace())
        + "|k="
        + f.keep();
  }
}
