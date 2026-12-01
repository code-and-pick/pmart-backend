package com.pmart.hybridquery.application;

import com.pmart.hybridquery.domain.FaqRules;
import com.pmart.hybridquery.infrastructure.EsRag;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

/**
 * 고객 FAQ 목록·한 항목(BR-115 ③, 2026-12-01 — 옛 customer-assistant /faqs 와 같은 뜻). 원천 = 새 RAG 고객 색인의 FAQ
 * 조각(ES 읽기만, DB 없음). 60초 사본 — 재색인 뒤 1분 안에 바뀐다.
 */
@Service
public class FaqCatalog {

  /** FAQ 한 항목. */
  public record Faq(
      String faqId, String category, String categoryTitle, String question, String answer) {}

  /** 분류와 전체 항목 수(검색어와 무관). */
  public record Category(String category, String title, int count) {}

  public record Listing(List<Faq> items, List<Category> categories) {}

  private final EsRag es;
  private final Clock clock;
  private volatile @Nullable List<Faq> cache;
  private volatile long loadedAt;

  public FaqCatalog(EsRag es, org.springframework.beans.factory.ObjectProvider<Clock> clock) {
    this.es = es;
    this.clock = clock.getIfAvailable(Clock::systemUTC);
  }

  List<Faq> all() {
    long now = clock.millis();
    List<Faq> c = cache;
    if (c != null && now - loadedAt < 60_000) {
      return c;
    }
    List<Faq> out = new ArrayList<>();
    for (JsonNode n : es.faqChunks()) {
      String category = FaqRules.category(n.path("documentId").asString(""));
      String heading = n.path("heading").asString("");
      if (category == null || heading.isBlank()) {
        continue;
      }
      String question = FaqRules.question(heading);
      out.add(
          new Faq(
              FaqRules.faqId(category, question),
              category,
              n.path("title").asString(category),
              question,
              n.path("content").asString("")));
    }
    cache = List.copyOf(out);
    loadedAt = now;
    return cache;
  }

  /** 비어 있으면 색인에 FAQ 가 없는 것(호출자가 CONFIG_REQUIRED). */
  public Listing list(@Nullable String q, @Nullable String category) {
    List<Faq> all = all();
    Map<String, Category> cats = new LinkedHashMap<>();
    for (Faq f : all) {
      Category c = cats.get(f.category());
      cats.put(
          f.category(),
          new Category(f.category(), f.categoryTitle(), c == null ? 1 : c.count() + 1));
    }
    List<Faq> items =
        all.stream()
            .filter(f -> category == null || category.isBlank() || category.equals(f.category()))
            .filter(f -> FaqRules.matches(q, f.question(), f.answer()))
            .toList();
    return new Listing(items, List.copyOf(cats.values()));
  }

  public Optional<Faq> get(String faqId) {
    return all().stream().filter(f -> f.faqId().equals(faqId)).findFirst();
  }
}
