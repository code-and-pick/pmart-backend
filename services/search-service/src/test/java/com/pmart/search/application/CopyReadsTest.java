package com.pmart.search.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.pmart.search.domain.ListAvailability;
import com.pmart.search.infrastructure.CategoryCopyAccess;
import com.pmart.search.infrastructure.ContentAvailabilityClient;
import com.pmart.search.infrastructure.SearchIndex;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 상품 검색 ES First(2026-11-30): 사본 모드에서 판매 가능은 sku-availability 를, 카테고리는 search-categories 를 읽는다 —
 * product-content·product-service 를 부르지 않고, 판정은 product-content 와 같은 규칙(LOW 임계값·취급 OFF·판정 불가).
 */
class CopyReadsTest {

  final JsonMapper mapper = JsonMapper.builder().build();

  JsonNode hits(String... sources) {
    return mapper.readTree(
        "{\"hits\":{\"hits\":["
            + String.join(
                ",", java.util.Arrays.stream(sources).map(s -> "{\"_source\":" + s + "}").toList())
            + "]}}");
  }

  static String sku(String product, String sku, String shippable, boolean handling) {
    return "{\"productId\":\"%s\",\"sku\":\"%s\",\"shippableAvailableQty\":%s,\"handlingEnabled\":%s}"
        .formatted(product, sku, shippable, handling);
  }

  @Test
  void optionRuleMatchesProductContent() {
    assertThat(ListAvailability.option(5, true, 10))
        .isEqualTo(new ListAvailability.Option(true, "LOW", 5));
    assertThat(ListAvailability.option(10, true, 10))
        .isEqualTo(new ListAvailability.Option(true, "LOW", 10));
    assertThat(ListAvailability.option(11, true, 10))
        .isEqualTo(new ListAvailability.Option(true, "AVAILABLE"));
    assertThat(ListAvailability.option(5, true, null))
        .isEqualTo(new ListAvailability.Option(true, "AVAILABLE"));
    assertThat(ListAvailability.option(0, true, 10))
        .isEqualTo(new ListAvailability.Option(true, "SOLD_OUT"));
    assertThat(ListAvailability.option(null, true, 10))
        .isEqualTo(new ListAvailability.Option(true, "UNKNOWN"));
    assertThat(ListAvailability.option(50, false, 10))
        .isEqualTo(new ListAvailability.Option(false, "UNKNOWN"));
  }

  @Test
  void availabilityFromCopyDoesNotCallProductContent() {
    ContentAvailabilityClient content = mock(ContentAvailabilityClient.class);
    SearchIndex index = mock(SearchIndex.class);
    when(index.search(eq(SearchIndex.SKU_AVAILABILITY), any()))
        .thenReturn(
            hits(
                sku("P-1", "E-00000001", "3", true), // LOW 3
                sku("P-2", "E-00000002", "0", true), // 품절
                sku("P-3", "E-00000003", "40", true), // 넉넉
                sku("P-4", "E-00000004", "null", true), // 판정 불가
                sku("P-5", "E-00000005", "9", false))); // 미취급
    ProductAvailability a = new ProductAvailability(content, index, true, 10);
    Map<String, ListAvailability.Result> r =
        a.detailed(List.of("P-1", "P-2", "P-3", "P-4", "P-5", "P-6"), "MFC-1");
    assertThat(r.get("P-1")).isEqualTo(new ListAvailability.Result("AVAILABLE", 3));
    assertThat(r.get("P-2")).isEqualTo(new ListAvailability.Result("SOLD_OUT", null));
    assertThat(r.get("P-3")).isEqualTo(new ListAvailability.Result("AVAILABLE", null));
    assertThat(r.get("P-4")).isEqualTo(new ListAvailability.Result("UNKNOWN", null));
    assertThat(r.get("P-5")).isEqualTo(new ListAvailability.Result("UNKNOWN", null));
    assertThat(r.get("P-6")).isEqualTo(new ListAvailability.Result("UNKNOWN", null)); // 사본 없음
    verify(content, never()).options(any(), any());
  }

  @Test
  void copyFailureIsUnknownNotSoldOut() {
    SearchIndex index = mock(SearchIndex.class);
    when(index.search(eq(SearchIndex.SKU_AVAILABILITY), any()))
        .thenThrow(new IllegalStateException("es down"));
    ProductAvailability a =
        new ProductAvailability(mock(ContentAvailabilityClient.class), index, true, 10);
    assertThat(a.of(List.of("P-1"), "MFC-1")).containsEntry("P-1", "UNKNOWN");
    assertThat(a.of(List.of("P-1"), null)).isNull(); // 센터가 없으면 칸을 비운다(지금과 같음)
  }

  @Test
  void switchOffKeepsTheApiPath() {
    ContentAvailabilityClient content = mock(ContentAvailabilityClient.class);
    when(content.enabled()).thenReturn(true);
    when(content.options(any(), any())).thenReturn(Map.of());
    SearchIndex index = mock(SearchIndex.class);
    new ProductAvailability(content, index, false, 10).detailed(List.of("P-1"), "MFC-1");
    verify(content).options(List.of("P-1"), "MFC-1");
    verify(index, never()).search(any(), any());
  }

  @Test
  void categoryTreeAndPanelsComeFromOneCopyQuery() {
    SearchIndex index = mock(SearchIndex.class);
    when(index.search(eq(SearchIndex.SEARCH_CATEGORIES), any()))
        .thenReturn(
            hits(
                "{\"categoryId\":\"t01\",\"level\":\"TOP\",\"path\":\"신선\",\"filterGroups\":[]}",
                "{\"categoryId\":\"t01-c01\",\"parentId\":\"t01\",\"level\":\"MIDDLE\",\"path\":\"신선 > 두부\","
                    + "\"filterGroups\":[{\"filterGroupId\":\"g1\",\"name\":\"원산지\",\"selectionMode\":\"TOGGLE\","
                    + "\"options\":[\"국산\"]}]}"));
    var client = CategoryCopyAccess.copyClient(mapper, index);
    assertThat(client.path("t01-c01")).containsExactly("신선", "두부");
    var groups = client.filterGroupsFor("t01-c01");
    assertThat(groups).hasSize(1);
    assertThat(groups.get(0).name()).isEqualTo("원산지");
    assertThat(groups.get(0).multiSelect()).isFalse();
    assertThat(groups.get(0).options()).containsExactly("국산");
    verify(index, never()).get(any(), any()); // 패널은 트리 조회에서 같이 — 노드마다 읽지 않음
  }
}
