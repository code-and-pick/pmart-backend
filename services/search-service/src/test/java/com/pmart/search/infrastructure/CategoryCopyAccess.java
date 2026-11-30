package com.pmart.search.infrastructure;

import com.pmart.search.application.SearchProperties;
import java.time.Clock;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.ObjectMapper;

/** 시험용 — 사본 모드 카테고리 클라이언트(같은 스레드에서 읽음). */
public final class CategoryCopyAccess {

  private CategoryCopyAccess() {}

  public static CategoryTreeClient copyClient(ObjectMapper mapper, SearchIndex index) {
    CategoryTreeClient c =
        new CategoryTreeClient(
            RestClient.builder(),
            new SearchProperties(
                "http://es:9200", "http://product:1", null, null, null, null, null, null),
            mapper,
            Clock.systemUTC(),
            Runnable::run);
    c.useCopy(index);
    return c;
  }
}
