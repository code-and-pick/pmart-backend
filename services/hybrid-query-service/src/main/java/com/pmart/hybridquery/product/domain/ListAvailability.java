// 상품 검색 ES First(ADR-0104 초안, 2026-11-30): search-service domain/ListAvailability 를 옮겨 온 사본 — 패키지만
// 바꿈. 전환 뒤 search-service 쪽은 정리한다.
package com.pmart.hybridquery.product.domain;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * 목록 카드의 판매 가능 여부(계약 0.10.0, 2026-11-23 사용자 "모든 옵션 품절일 때만"). 옵션마다 product-content 가 준 센터 가용
 * 사본(carried·state)으로 상품 하나의 값을 정한다. 모르면 품절이라고 하지 않는다(UNKNOWN).
 */
public final class ListAvailability {

  public static final String AVAILABLE = "AVAILABLE";
  public static final String SOLD_OUT = "SOLD_OUT";
  public static final String UNKNOWN = "UNKNOWN";

  /** 옵션 하나의 사본. carried 가 null 이면 조회 실패(모름). state 는 AVAILABLE·LOW·SOLD_OUT·UNKNOWN. */
  public record Option(
      @Nullable Boolean carried, @Nullable String state, @Nullable Integer lowStockQty) {
    public Option(@Nullable Boolean carried, @Nullable String state) {
      this(carried, state, null);
    }
  }

  /** 상품 하나의 판매 가능 여부와 "N개 남음"(2026-11-25 BR-100 R7). */
  public record Result(String state, @Nullable Integer lowStockQty) {}

  /**
   * "N개 남음"(BR-100 R7 — product-content 0.10.0 옵션 LOW·lowStockQty): 취급 옵션 중 넉넉한(AVAILABLE) 것이 없고
   * LOW 가 있으면 LOW 옵션 수량의 합, 아니면 null.
   */
  public static @Nullable Integer lowStockQty(List<Option> options) {
    int sum = 0;
    boolean anyLow = false;
    for (Option o : options) {
      if (!Boolean.TRUE.equals(o.carried())) {
        continue;
      }
      if (AVAILABLE.equals(o.state())) {
        return null;
      }
      if ("LOW".equals(o.state()) && o.lowStockQty() != null && o.lowStockQty() > 0) {
        anyLow = true;
        sum += o.lowStockQty();
      }
    }
    return anyLow ? sum : null;
  }

  /**
   * 판매 가능 사본(sku-availability) 한 SKU → 옵션 하나 — product-content {@code ContentRules.availability} 와
   * 같은 규칙(상품 검색 ES First 단계 3 준비, 2026-11-30). 수량은 출하 가능 몫(shippableAvailable — null 은 판정 불가). 임계값이
   * 있으면 0 < A ≤ 임계값을 LOW·lowStockQty = A, 취급 OFF 는 carried=false·UNKNOWN.
   */
  public static Option option(
      @Nullable Integer shippable, boolean handlingEnabled, @Nullable Integer lowStockThreshold) {
    if (handlingEnabled
        && shippable != null
        && lowStockThreshold != null
        && shippable > 0
        && shippable <= lowStockThreshold) {
      return new Option(true, "LOW", shippable);
    }
    if (!handlingEnabled) {
      return new Option(false, UNKNOWN);
    }
    if (shippable == null) {
      return new Option(true, UNKNOWN);
    }
    return new Option(true, shippable <= 0 ? SOLD_OUT : AVAILABLE);
  }

  private ListAvailability() {}

  /**
   * 그 센터가 취급하는(carried=true) 옵션 중 하나라도 AVAILABLE·LOW 면 AVAILABLE, 취급 옵션이 있고 모두 SOLD_OUT 이면
   * SOLD_OUT, 그 밖(취급 옵션 없음·하나라도 모름이고 팔 수 있는 것 없음)은 UNKNOWN.
   */
  public static String of(List<Option> options) {
    boolean anyCarried = false;
    boolean allSoldOut = true;
    for (Option o : options) {
      if (!Boolean.TRUE.equals(o.carried())) {
        continue;
      }
      anyCarried = true;
      if (AVAILABLE.equals(o.state()) || "LOW".equals(o.state())) {
        return AVAILABLE;
      }
      if (!SOLD_OUT.equals(o.state())) {
        allSoldOut = false;
      }
    }
    return anyCarried && allSoldOut ? SOLD_OUT : UNKNOWN;
  }
}
