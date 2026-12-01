package com.pmart.hybridquery.product.api;

import com.pmart.common.security.PmartPrincipal;
import com.pmart.hybridquery.api.generated.RecentSearchesApi;
import com.pmart.hybridquery.api.generated.model.ListRecentSearches200Response;
import com.pmart.hybridquery.api.generated.model.ListRecentSearches200ResponseItemsInner;
import com.pmart.hybridquery.product.application.RecentSearches;
import java.time.ZoneOffset;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

/**
 * 본인 최근 검색어 조회·삭제(ADR-0106, 2026-12-01 — search-service RecentSearchesController 를 옮김). 기록(검색할 때
 * 쓰기)도 이 서비스라 쓰기·읽기·삭제가 한곳. 고객 확인·규칙은 {@link RecentSearches}. 삭제는 본디 멱등이라(없어도 204) Idempotency-Key
 * 를 따로 저장하지 않는다.
 */
@RestController
@ConditionalOnProperty(name = "pmart.rag-query.products.enabled", havingValue = "true")
public class RecentSearchesController implements RecentSearchesApi {

  private final RecentSearches recent;

  public RecentSearchesController(RecentSearches recent) {
    this.recent = recent;
  }

  @Override
  public ResponseEntity<ListRecentSearches200Response> listRecentSearches() {
    var items =
        recent.list(PmartPrincipal.current().orElse(null)).stream()
            .map(
                e ->
                    new ListRecentSearches200ResponseItemsInner()
                        .keyword(e.keyword())
                        .searchedAt(e.searchedAt().atOffset(ZoneOffset.UTC)))
            .toList();
    return ResponseEntity.ok(new ListRecentSearches200Response().items(items));
  }

  @Override
  public ResponseEntity<Void> clearRecentSearches(String idempotencyKey, String xSourceSystem) {
    recent.clear(PmartPrincipal.current().orElse(null));
    return ResponseEntity.noContent().build();
  }

  @Override
  public ResponseEntity<Void> deleteRecentSearch(
      String keyword, String idempotencyKey, String xSourceSystem) {
    recent.delete(PmartPrincipal.current().orElse(null), keyword);
    return ResponseEntity.noContent().build();
  }
}
