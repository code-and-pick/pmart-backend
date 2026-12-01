package com.pmart.search.application;

import com.pmart.search.domain.SemanticRules;
import com.pmart.search.domain.TagDecisions;
import com.pmart.search.infrastructure.CategoryTreeClient;
import com.pmart.search.infrastructure.OllamaClient;
import com.pmart.search.infrastructure.SearchIndex;
import java.time.Clock;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 상품 꼬리표·벡터 뒤 작업(ADR-0088). 주기마다 상품 문서를 훑어 원문 해시(이름·카테고리·설명·모델)가 다르거나 벡터가 없는 문서만 — 한 번에 {@code
 * batchSize} 개 — 꼬리표(qwen3:4b) → 벡터(qwen3-embedding)를 만들어 부분 갱신한다. 실패한 상품은 다음 주기에 다시. 한 인스턴스 전제(겹쳐
 * 돌지 않게 synchronized). 상품 글·꼬리표는 로그에 남기지 않는다(건수만).
 */
@Service
public class SemanticEnricher {

  private static final Logger log = LoggerFactory.getLogger(SemanticEnricher.class);

  private final SemanticProperties props;
  private final SearchIndex index;
  private final OllamaClient ollama;
  private final CategoryTreeClient categories;
  private final ObjectMapper mapper;
  private final Clock clock;

  /** 사람이 확정한 꼬리표(semantic/tag-decisions.json, 지시서 1011 §4.4). 파일이 없거나 읽지 못하면 결정 없음. */
  private final TagDecisions decisions;

  public SemanticEnricher(
      SemanticProperties props,
      SearchIndex index,
      OllamaClient ollama,
      CategoryTreeClient categories,
      ObjectMapper mapper,
      Clock clock) {
    this.props = props;
    this.index = index;
    this.ollama = ollama;
    this.categories = categories;
    this.mapper = mapper;
    this.clock = clock;
    TagDecisions d = TagDecisions.EMPTY;
    try (var in =
        new org.springframework.core.io.ClassPathResource("semantic/tag-decisions.json")
            .getInputStream()) {
      d = TagDecisions.from(mapper.readTree(in));
    } catch (java.io.IOException | RuntimeException e) {
      log.warn("꼬리표 결정 파일을 읽지 못함 — 결정 없이: {}", e.getClass().getSimpleName());
    }
    this.decisions = d;
  }

  @Scheduled(
      fixedDelayString = "${pmart.search.semantic.interval:PT2M}",
      initialDelayString = "PT1M")
  public void tick() {
    if (!props.enrichReady()) {
      return;
    }
    try {
      int made = runOnce();
      if (made > 0) {
        log.info("의미 검색 꼬리표·벡터 {}건 만듦", made);
      }
    } catch (RuntimeException e) {
      log.warn("의미 검색 뒤 작업 실패 — 다음 주기에: {}", e.getClass().getSimpleName());
    }
  }

  /** 훑기 한 쪽 크기(productId 순, search_after). */
  static final int PAGE = 500;

  private static final List<String> SOURCE =
      List.of(
          "productId",
          "name",
          "description",
          "originText",
          "primaryCategoryId",
          "semanticHash",
          "semanticInputHash",
          "productVersion",
          "contentVersion");

  /**
   * 다음 주기에 이어서 훑을 자리(마지막으로 본 productId) — [0] 벡터 없는 상품, [1] 전체. 끝까지 가면 null 로 돌아가 처음부터. 한 인스턴스
   * 전제(메모리에만 — 재시작하면 처음부터).
   */
  private final @Nullable String[] cursors = new String[2];

  /**
   * 한 주기. 만든 건수.
   *
   * <ol>
   *   <li><b>벡터가 없는 상품</b>을 먼저(해시가 같아도 — 예전에는 해시만 보고 건너뛰어 벡터가 빠진 상품을 다시 만들지 못했다, 지시서 v2 §4.2).
   *   <li>남은 몫으로 전체를 productId 순으로 훑어 원문 해시가 다른 상품.
   * </ol>
   *
   * 두 훑기 모두 지난 주기에 멈춘 자리부터 이어 가고 끝까지 가면 처음부터 — 상한(예전 2,000건) 없이 다 돌고, 앞쪽에서 계속 실패하는 상품이 뒤쪽을 막지 않는다.
   * 실패도 센다 — ollama 가 계속 실패하면 한 주기에 batch-size 번만 부른다(2026-11-26 LAN: 500 을 연달아 받으며 전 상품을 훑었다).
   */
  public synchronized int runOnce() {
    int[] made = {0};
    int[] tried = {0};
    Set<String> seen = new HashSet<>();
    List<Object> noVector = List.of(Map.of("exists", Map.of("field", "semanticVector")));
    scan(0, noVector, true, seen, made, tried);
    scan(1, List.of(), false, seen, made, tried);
    return made[0];
  }

  /** 한 훑기 — {@code cursors[slot]} 부터 productId 순, 몫이 다 차거나 끝까지. */
  private void scan(
      int slot, List<Object> mustNot, boolean force, Set<String> seen, int[] made, int[] tried) {
    while (tried[0] < props.batchSize()) {
      Map<String, Object> page = new LinkedHashMap<>();
      page.put("size", PAGE);
      page.put("_source", SOURCE);
      page.put("sort", List.of(Map.of("productId", "asc")));
      page.put("query", Map.of("bool", Map.of("filter", productFilter(), "must_not", mustNot)));
      if (cursors[slot] != null) {
        page.put("search_after", List.of(cursors[slot]));
      }
      JsonNode hits = index.search(SearchIndex.PRODUCTS, page).path("hits").path("hits");
      for (JsonNode h : hits) {
        if (tried[0] >= props.batchSize()) {
          return;
        }
        cursors[slot] = h.path("_source").path("productId").asString(h.path("_id").asString());
        if (seen.add(h.path("_id").asString())) {
          enrich(h, force, made, tried);
        }
      }
      if (hits.size() < PAGE) {
        cursors[slot] = null; // 끝 — 다음 주기는 처음부터
        return;
      }
    }
  }

  private static @Nullable Object json(@Nullable JsonNode n) {
    if (n == null || n.isNull() || n.isMissingNode()) {
      return null;
    }
    return n.isNumber() ? (Object) n.longValue() : n.asString();
  }

  private static List<Object> productFilter() {
    return List.of(
        Map.of("exists", Map.of("field", "name")),
        Map.of("exists", Map.of("field", "productVersion")),
        Map.of("exists", Map.of("field", "productId")));
  }

  /** 상품 하나 — 원문 해시가 같고 벡터도 있으면({@code force} 아님) 건너뛴다. */
  private void enrich(JsonNode h, boolean force, int[] made, int[] tried) {
    JsonNode d = h.path("_source");
    String id = h.path("_id").asString();
    String primary = d.path("primaryCategoryId").asString(null);
    SemanticRules.Source s =
        new SemanticRules.Source(
            d.path("productId").asString(id),
            d.path("name").asString(""),
            primary == null ? List.of() : categories.path(primary),
            d.path("description").asString(null),
            d.path("originText").asString(null));
    // 사람 결정이 있는 상품은 결정 지문을 꼬리표 모델 자리에 붙여 해시에 넣는다 — 결정이 바뀐 상품만 다시 만든다
    String fp = decisions.fingerprint(s.productId());
    String hash =
        SemanticRules.hash(
            s,
            props.embeddingModel(),
            fp.isEmpty() ? props.tagModel() : props.tagModel() + "#" + fp);
    // 원문 해시가 같아도 실제 입력 해시가 없으면(지금 태그로 만든 벡터인지 증명 못 함 — 지시서 1011 §4.4·사용자 "기존 입력 미검증도 포함")
    // 다시 만든다. 입력 해시가 생긴 뒤로는 원문·모델이 바뀐 것만.
    if (!force
        && hash.equals(d.path("semanticHash").asString(null))
        && d.hasNonNull("semanticInputHash")) {
      return;
    }
    tried[0]++;
    try {
      List<String> tags =
          SemanticRules.parseTags(
              ollama.generateJson(SemanticRules.tagPrompt(s), props.tagTimeout()),
              s.name(),
              mapper);
      tags = decisions.apply(s.productId(), tags); // 사람 결정이 이긴다(지운 말·바꾼 말·확인한 말)
      String text = SemanticRules.embeddingText(s, tags);
      float[] vector = ollama.embed(List.of(text), props.tagTimeout()).get(0);
      Map<String, Object> doc = new LinkedHashMap<>();
      doc.put("aiTags", String.join(" ", tags));
      doc.put("aiTagList", tags); // 태그 경계를 지킨 배열(aiTags 는 검색용 문자열 그대로)
      doc.put("semanticInputHash", SemanticRules.inputHash(text, props.embeddingModel()));
      doc.put("semanticVector", vector);
      doc.put("semanticHash", hash);
      doc.put("semanticModel", props.embeddingModel() + "+" + props.tagModel());
      doc.put("semanticAtMs", clock.millis());
      // 모델을 부르는 동안 상품·콘텐츠 판이 바뀌었으면 쓰지 않는다(다음 주기에 새 입력으로)
      index.updateIfVersions(
          SearchIndex.PRODUCTS,
          id,
          doc,
          json(d.get("productVersion")),
          json(d.get("contentVersion")));
      made[0]++;
    } catch (RuntimeException e) {
      log.warn("의미 검색 상품 하나 실패 — 다음 주기에: {}", e.getClass().getSimpleName());
    }
  }
}
