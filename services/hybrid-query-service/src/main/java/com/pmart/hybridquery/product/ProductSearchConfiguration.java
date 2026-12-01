package com.pmart.hybridquery.product;

import com.pmart.common.web.ElasticsearchAccess;
import com.pmart.hybridquery.product.application.SearchProperties;
import com.pmart.hybridquery.product.application.SemanticProperties;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * 상품 검색(ADR-0104 초안, 2026-11-30 — 사용자 "(가)로 옮기자"·"상품검색부터 한다고했어"). {@code
 * pmart.rag-query.products.enabled} 이 true 일 때만 켜진다(기본 꺼짐 — 게이트웨이 전환 전에는 그림자 비교용). 검색 동작 설정은
 * search-service 와 같은 {@code pmart.search.*}, ES 는 상품 전용 계정 {@code
 * pmart.rag-query.products.elasticsearch.*}(pmart-rag-product — 문서·주문 인덱스 권한 없음). 판매 가능·카테고리는 ES
 * 사본만 읽는다(업무 API 를 부르지 않음).
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "pmart.rag-query.products.enabled", havingValue = "true")
@EnableConfigurationProperties({
  SearchProperties.class,
  SemanticProperties.class,
  ProductSearchConfiguration.ProductsProperties.class
})
public class ProductSearchConfiguration {

  /**
   * {@code pmart.rag-query.products.*}.
   *
   * @param elasticsearch 상품 전용 ES 계정(비면 인증 없음 — 로컬·시험). 비밀번호는 Vault config/rag-query-service,lan 의
   *     pmart.rag-query.products.elasticsearch.password
   */
  @ConfigurationProperties(prefix = "pmart.rag-query.products")
  public record ProductsProperties(boolean enabled, @Nullable ElasticsearchAccess elasticsearch) {
    /** 상품 전용 계정 — 비면 인증 없음(로컬·시험). 다른 ES 접속 빈과 섞이지 않게 빈으로 두지 않는다. */
    public ElasticsearchAccess access() {
      return elasticsearch == null ? ElasticsearchAccess.none() : elasticsearch;
    }
  }

  /** 상품 검색이 쓰는 시계(search-service 와 같음 — 할인 끝 시각·asOf). 다른 시계 빈이 있으면 그것을 쓴다. */
  @org.springframework.context.annotation.Bean
  @org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
  java.time.Clock productSearchClock() {
    return java.time.Clock.systemUTC();
  }
}
