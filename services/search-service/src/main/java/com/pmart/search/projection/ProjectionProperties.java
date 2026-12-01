package com.pmart.search.projection;

import com.pmart.common.web.ElasticsearchAccess;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 업무 검색 투영(ADR-0103 C1 — search-service 안, 기본 꺼짐) 설정 {@code pmart.search.projection.*}.
 *
 * @param enabled 켜면 투영 빈을 만든다(바인딩 orderSearchEvents-in-0 도 설정에 있어야 소비한다). 끄면 아무것도 만들지 않는다 — 장애 때 상품
 *     검색만 살리는 스위치
 * @param orderAlias 주문 검색 색인 별칭(기본 order-search)
 * @param elasticsearch 투영 전용 ES 계정(업무 색인 쓰기만 — 상품 검색 계정 {@code pmart.elasticsearch.*} 와 분리). 비면 인증
 *     없음
 */
@ConfigurationProperties(prefix = "pmart.search.projection")
public record ProjectionProperties(
    boolean enabled,
    @Nullable String orderAlias,
    @Nullable Es elasticsearch,
    @Nullable Backfill backfill,
    @Nullable Availability availability,
    @Nullable String categoriesAlias,
    @Nullable Claims claims) {

  /**
   * 클레임 검색 투영(2026-12-01 지시서 1011 클레임 연결) — 설정 {@code pmart.search.projection.claims.*}.
   *
   * @param alias 별칭(기본 claim-search)
   * @param claimBaseUrl claim-service(기본 http://claim-service:8204)
   */
  public record Claims(@Nullable String alias, @Nullable String claimBaseUrl) {}

  public String claimAlias() {
    return claims == null || claims.alias() == null || claims.alias().isBlank()
        ? "claim-search"
        : claims.alias();
  }

  public String claimBaseUrl() {
    return claims == null || claims.claimBaseUrl() == null || claims.claimBaseUrl().isBlank()
        ? "http://claim-service:8204"
        : claims.claimBaseUrl();
  }

  /**
   * 판매 가능 사본(IV-11, 상품 검색 ES First 단계 2).
   *
   * @param alias 색인 별칭(기본 sku-availability)
   * @param inventoryBaseUrl mfc-inventory(내보내기 백필)
   */
  public record Availability(@Nullable String alias, @Nullable String inventoryBaseUrl) {}

  /** 카테고리 사본 별칭(search-categories) — 설정 {@code pmart.search.projection.categories-alias}. */
  public String categoriesAlias() {
    return categoriesAlias == null || categoriesAlias.isBlank()
        ? "search-categories"
        : categoriesAlias;
  }

  public String availabilityAlias() {
    return availability == null || availability.alias() == null || availability.alias().isBlank()
        ? "sku-availability"
        : availability.alias();
  }

  public String inventoryBaseUrl() {
    return availability == null
            || availability.inventoryBaseUrl() == null
            || availability.inventoryBaseUrl().isBlank()
        ? "http://mfc-inventory-service:8301"
        : availability.inventoryBaseUrl();
  }

  /**
   * 백필(ADR-0103 D-1). 쪽 크기·쉼은 사용자 결정(2026-11-30 — 100건·0.2초, 쪽 상한 500 은 order-service 계약).
   *
   * @param orderBaseUrl order-service(내보내기 O-14)
   */
  public record Backfill(
      @Nullable String orderBaseUrl,
      @Nullable Integer pageSize,
      java.time.@Nullable Duration pause) {}

  public String orderBaseUrl() {
    return backfill == null || backfill.orderBaseUrl() == null
        ? "http://order-service:8201"
        : backfill.orderBaseUrl();
  }

  public int pageSize() {
    return backfill == null || backfill.pageSize() == null ? 100 : backfill.pageSize();
  }

  public java.time.Duration pause() {
    return backfill == null || backfill.pause() == null
        ? java.time.Duration.ofMillis(200)
        : backfill.pause();
  }

  /**
   * @param sslBundle 비면 상품 검색과 같은 묶음 이름({@code pmart.elasticsearch.ssl-bundle})을 쓴다
   */
  public record Es(
      @Nullable String username, @Nullable String password, @Nullable String sslBundle) {}

  public String alias() {
    return orderAlias == null || orderAlias.isBlank() ? "order-search" : orderAlias;
  }

  /** 투영 계정. 묶음 이름이 비면 서비스의 묶음 이름을 물려받는다. */
  public ElasticsearchAccess access(ElasticsearchAccess service) {
    Es e = elasticsearch;
    if (e == null) {
      return new ElasticsearchAccess(null, null, service.sslBundle());
    }
    return new ElasticsearchAccess(
        e.username(), e.password(), e.sslBundle() == null ? service.sslBundle() : e.sslBundle());
  }
}
