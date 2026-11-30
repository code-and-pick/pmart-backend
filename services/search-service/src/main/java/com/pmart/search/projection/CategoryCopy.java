package com.pmart.search.projection;

import com.pmart.common.messaging.EventEnvelope;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 카테고리 트리·필터 패널 사본(search-categories — 상품 검색 ES First 단계 2). product-service 는 트리 판이 발효될 때만 {@code
 * CategoryChanged}(scope TREE, treeVersion)를 낸다 → 지금 발효 판의 트리와 노드마다 필터 패널을 <b>적재 때 한 번</b> 읽어 노드
 * 문서(id = categoryId, ES 외부 버전 = 트리 판)로 쓰고, 옛 판 문서는 지운다. 검색할 때는 ES 만 본다. 노드 노출 여부(exposed — 상품 상태에
 * 따라 사건 없이 바뀜)는 담지 않는다. 같거나 옛 판 사건은 아무것도 하지 않는다.
 */
public class CategoryCopy {

  private static final Logger log = LoggerFactory.getLogger(CategoryCopy.class);
  static final String EVENT = "CategoryChanged";

  /** 한 번 적재한 결과. */
  public record Loaded(long treeVersion, int nodes, int written, int panels, long deleted) {}

  private final RestClient product;
  private final ObjectMapper mapper;
  private final CopyIndex index;
  private final Clock clock;
  private volatile long loadedVersion = -1;

  public CategoryCopy(
      RestClient.Builder builder,
      String productBaseUrl,
      ObjectMapper mapper,
      CopyIndex index,
      Clock clock) {
    this.product = builder.clone().baseUrl(productBaseUrl).build();
    this.mapper = mapper;
    this.index = index;
    this.clock = clock;
  }

  /** 사건 하나 — 트리 판 발효만. 다른 상품 사건은 무시. */
  public @Nullable Loaded handle(EventEnvelope e) {
    if (!EVENT.equals(e.eventType())) {
      return null;
    }
    JsonNode p = e.payload();
    if (!"TREE".equals(p.path("scope").asString(""))) {
      return null;
    }
    long v = p.path("treeVersion").asLong(p.path("version").asLong(-1));
    if (v < 1 || v <= loadedVersion) {
      return null;
    }
    // 사건의 판이 아니라 지금 발효 판을 읽는다 — 새 소비 그룹이 옛 판 사건을 차례로 받아도 한 번만 적재하고 나머지는 위에서 건너뛴다
    return load(null);
  }

  /** 판 하나(null = 지금 발효 판)를 읽어 쓴다. */
  public synchronized Loaded load(@Nullable Long version) {
    String raw =
        product
            .get()
            .uri(
                b -> {
                  b.path("/api/v1/categories/tree");
                  if (version != null) {
                    b.queryParam("version", version);
                  }
                  return b.build();
                })
            .retrieve()
            .body(String.class);
    JsonNode tree = mapper.readTree(raw == null ? "{}" : raw);
    long v = tree.path("version").asLong(version == null ? -1 : version);
    if (v < 1) {
      throw new IllegalStateException("카테고리 트리 판 번호 없음");
    }
    Map<String, String> parents = new HashMap<>();
    List<JsonNode> nodes = new ArrayList<>();
    for (JsonNode n : tree.path("nodes")) {
      String id = n.path("categoryId").asString("");
      if (id.isBlank()) {
        continue;
      }
      nodes.add(n);
      String parent = n.path("parentId").asString("");
      if (!parent.isBlank()) {
        parents.put(id, parent);
      }
    }
    String at = clock.instant().toString();
    int written = 0;
    int panels = 0;
    for (JsonNode n : nodes) {
      String id = n.path("categoryId").asString();
      List<Map<String, Object>> groups = filters(id, v);
      if (!groups.isEmpty()) {
        panels++;
      }
      Map<String, Object> doc = new LinkedHashMap<>();
      doc.put("categoryId", id);
      doc.put("parentId", n.path("parentId").asString(null));
      doc.put("level", n.path("level").asString(null));
      doc.put("section", n.path("section").asString(null));
      doc.put("name", n.path("name").asString(""));
      String path = n.path("path").asString("");
      doc.put("path", path.isBlank() ? null : path);
      doc.put(
          "pathNames",
          Arrays.stream(path.split(">")).map(String::strip).filter(x -> !x.isEmpty()).toList());
      doc.put("ancestorIds", ancestors(id, parents));
      doc.put("sortOrder", n.path("sortOrder").isNumber() ? n.path("sortOrder").asInt() : null);
      doc.put("treeVersion", v);
      doc.put("effectiveFrom", tree.path("effectiveFrom").asString(null));
      doc.put("filterGroups", groups);
      doc.put("indexedAt", at);
      if (index.put(id, v, doc)) {
        written++;
      }
    }
    long deleted = index.deleteBelow("treeVersion", v);
    loadedVersion = Math.max(loadedVersion, v);
    log.info(
        "카테고리 사본 판 {} — 노드 {}·쓴 {}·패널 {}·옛 판 지움 {}", v, nodes.size(), written, panels, deleted);
    return new Loaded(v, nodes.size(), written, panels, deleted);
  }

  /** 가까운 조상부터가 아니라 최상위부터(검색 거르기용). 순환이면 멈춘다. */
  static List<String> ancestors(String id, Map<String, String> parents) {
    List<String> up = new ArrayList<>();
    String cur = parents.get(id);
    while (cur != null && !up.contains(cur) && up.size() < 10) {
      up.add(0, cur);
      cur = parents.get(cur);
    }
    return up;
  }

  private List<Map<String, Object>> filters(String categoryId, long version) {
    String raw =
        product
            .get()
            .uri("/api/v1/categories/{id}/filters?version={v}", categoryId, version)
            .retrieve()
            .onStatus(s -> s.value() == 404, (q, r) -> {})
            .body(String.class);
    if (raw == null || raw.isBlank()) {
      return List.of();
    }
    List<Map<String, Object>> out = new ArrayList<>();
    for (JsonNode g : mapper.readTree(raw).path("groups")) {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("filterGroupId", g.path("filterGroupId").asString(""));
      m.put("name", g.path("name").asString(""));
      m.put("selectionMode", g.path("selectionMode").asString(null));
      m.put("common", g.path("common").asBoolean(false));
      List<String> options = new ArrayList<>();
      g.path("options").forEach(o -> options.add(o.asString()));
      m.put("options", options);
      out.add(m);
    }
    return out;
  }
}
