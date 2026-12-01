package com.pmart.search.projection;

import com.pmart.common.messaging.EventEnvelopeCodec;
import com.pmart.common.web.ElasticsearchAccess;
import com.pmart.search.application.SearchProperties;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.messaging.Message;
import tools.jackson.databind.ObjectMapper;

/**
 * 업무 검색 투영(ADR-0103 C1). {@code pmart.search.projection.enabled=true} 일 때만 빈을 만든다 — 꺼져 있으면 상품 검색에
 * 아무것도 더하지 않는다. 소비는 바인딩 {@code orderSearchEvents-in-0}(토픽 order.order.v1, <b>검색 전용 소비 그룹</b> — 기존
 * 업무 소비자 offset 과 따로)이 설정에 있을 때만. 바인더의 소비 스레드에서 돈다(웹 요청 스레드와 따로). 그룹·재시도·DLQ 는 다른 업무 바인딩과 같은 기본값.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "pmart.search.projection", name = "enabled", havingValue = "true")
@EnableConfigurationProperties(ProjectionProperties.class)
class ProjectionConfiguration {

  @Bean
  @org.springframework.context.annotation.Primary // 클레임 색인(claimSearchIndex)과 구분 — 그냥 주입하면 주문
  OrderSearchIndex orderSearchIndex(
      SearchProperties search,
      ProjectionProperties props,
      ElasticsearchAccess serviceAccess,
      @Nullable SslBundles bundles,
      ObjectMapper mapper,
      @Value("${pmart.search.create-indices:true}") boolean createIndices) {
    return new OrderSearchIndex(
        search.elasticsearchUrl(),
        props.alias(),
        props.access(serviceAccess),
        bundles,
        mapper,
        createIndices);
  }

  @Bean
  OrderSearchProjection orderSearchProjection(
      OrderSearchIndex index, ObjectMapper mapper, Clock clock) {
    return new OrderSearchProjection(index, mapper, clock);
  }

  @Bean
  BackfillRunStore backfillRunStore(org.springframework.jdbc.core.JdbcTemplate jdbc) {
    return new BackfillRunStore(jdbc);
  }

  @Bean
  OrderExportClient orderExportClient(
      org.springframework.web.client.RestClient.Builder builder,
      ProjectionProperties props,
      ObjectMapper mapper) {
    return new OrderExportClient(builder, props.orderBaseUrl(), mapper);
  }

  /** 주문 백필(D-1) — 내부 관리 API(InternalController)가 시작·멈춤·조회. */
  @Bean
  @org.springframework.context.annotation.Primary // 클레임 백필(claimBackfill)과 구분
  OrderBackfill orderBackfill(
      OrderExportClient exports,
      OrderSearchProjection projection,
      BackfillRunStore runs,
      Clock clock,
      ProjectionProperties props) {
    return new OrderBackfill(exports, projection, runs, clock, props.pageSize(), props.pause());
  }

  @Bean
  CopyIndex skuAvailabilityIndex(
      SearchProperties search,
      ProjectionProperties props,
      ElasticsearchAccess serviceAccess,
      @Nullable SslBundles bundles,
      ObjectMapper mapper,
      @Value("${pmart.search.create-indices:true}") boolean createIndices) {
    return new CopyIndex(
        "sku-availability-v1",
        search.elasticsearchUrl(),
        props.availabilityAlias(),
        props.access(serviceAccess),
        bundles,
        mapper,
        createIndices);
  }

  @Bean
  SkuAvailabilityProjection skuAvailabilityProjection(
      @org.springframework.beans.factory.annotation.Qualifier("skuAvailabilityIndex")
          CopyIndex index,
      Clock clock,
      org.springframework.beans.factory.ObjectProvider<io.micrometer.core.instrument.MeterRegistry>
          meters) {
    SkuAvailabilityProjection p = new SkuAvailabilityProjection(index, clock);
    p.bindMeters(meters.getIfAvailable());
    return p;
  }

  @Bean
  CopyIndex searchCategoriesIndex(
      SearchProperties search,
      ProjectionProperties props,
      ElasticsearchAccess serviceAccess,
      @Nullable SslBundles bundles,
      ObjectMapper mapper,
      @Value("${pmart.search.create-indices:true}") boolean createIndices) {
    return new CopyIndex(
        "search-categories-v1",
        search.elasticsearchUrl(),
        props.categoriesAlias(),
        props.access(serviceAccess),
        bundles,
        mapper,
        createIndices);
  }

  @Bean
  CategoryCopy categoryCopy(
      org.springframework.web.client.RestClient.Builder builder,
      SearchProperties search,
      ObjectMapper mapper,
      @org.springframework.beans.factory.annotation.Qualifier("searchCategoriesIndex")
          CopyIndex index,
      Clock clock) {
    return new CategoryCopy(builder, search.productBaseUrl(), mapper, index, clock);
  }

  /**
   * commerce.product.v1 — 바인딩 categoryEvents-in-0(설정 저장소). CategoryChanged(TREE)만 쓰고 나머지 상품 사건은
   * 넘긴다.
   */
  @Bean
  @ConditionalOnProperty(name = "spring.cloud.stream.bindings.categoryEvents-in-0.destination")
  Consumer<Message<byte[]>> categoryEvents(EventEnvelopeCodec codec, CategoryCopy copy) {
    return message ->
        copy.handle(codec.decode(new String(message.getPayload(), StandardCharsets.UTF_8)));
  }

  /** 판매 가능 백필(IV-11 내보내기) — 내부 관리 API 가 시작·멈춤·조회. */
  @Bean
  AvailabilityBackfill availabilityBackfill(
      org.springframework.web.client.RestClient.Builder builder,
      ProjectionProperties props,
      ObjectMapper mapper,
      SkuAvailabilityProjection projection,
      BackfillRunStore runs,
      Clock clock) {
    return new AvailabilityBackfill(
        builder,
        props.inventoryBaseUrl(),
        mapper,
        projection,
        runs,
        clock,
        props.pageSize(),
        props.pause());
  }

  /**
   * mfc.inventory.v1 — 바인딩 availabilityEvents-in-0(설정 저장소). SkuAvailabilityChanged 만 쓰고 나머지 재고 사건은
   * 넘긴다.
   */
  @Bean
  @ConditionalOnProperty(name = "spring.cloud.stream.bindings.availabilityEvents-in-0.destination")
  Consumer<Message<byte[]>> availabilityEvents(
      EventEnvelopeCodec codec, SkuAvailabilityProjection projection) {
    return message ->
        projection.handle(codec.decode(new String(message.getPayload(), StandardCharsets.UTF_8)));
  }

  // ---------- 클레임 검색(2026-12-01 지시서 1011 클레임 연결 — 사용자 "추천대로") ----------

  @Bean
  OrderSearchIndex claimSearchIndex(
      SearchProperties search,
      ProjectionProperties props,
      ElasticsearchAccess serviceAccess,
      @Nullable SslBundles bundles,
      ObjectMapper mapper,
      @Value("${pmart.search.create-indices:true}") boolean createIndices) {
    return new OrderSearchIndex(
        "claim-search-v1",
        search.elasticsearchUrl(),
        props.claimAlias(),
        props.access(serviceAccess),
        bundles,
        mapper,
        createIndices);
  }

  @Bean
  ClaimExportClient claimExportClient(
      org.springframework.web.client.RestClient.Builder builder,
      ProjectionProperties props,
      ObjectMapper mapper) {
    return new ClaimExportClient(builder, props.claimBaseUrl(), mapper);
  }

  @Bean
  ClaimSearchProjection claimSearchProjection(
      @org.springframework.beans.factory.annotation.Qualifier("claimSearchIndex")
          OrderSearchIndex claims,
      @org.springframework.beans.factory.annotation.Qualifier("orderSearchIndex")
          OrderSearchIndex orders,
      ClaimExportClient exports,
      ObjectMapper mapper,
      Clock clock) {
    return new ClaimSearchProjection(claims, orders, exports, mapper, clock);
  }

  /** 클레임 백필 — 내부 관리 API(InternalController)가 시작·멈춤·조회. 원천 CLAIM. */
  @Bean
  OrderBackfill claimBackfill(
      ClaimExportClient exports,
      ClaimSearchProjection projection,
      BackfillRunStore runs,
      Clock clock,
      ProjectionProperties props) {
    return new OrderBackfill(
        "CLAIM",
        "클레임",
        exports::page,
        projection::handleSnapshot,
        runs,
        clock,
        props.pageSize(),
        props.pause());
  }

  /** order.claim.v1 — 바인딩 claimSearchEvents-in-0(설정 저장소). 사건마다 그 클레임의 지금 값을 다시 읽는다. */
  @Bean
  @ConditionalOnProperty(name = "spring.cloud.stream.bindings.claimSearchEvents-in-0.destination")
  Consumer<Message<byte[]>> claimSearchEvents(
      EventEnvelopeCodec codec, ClaimSearchProjection projection) {
    return message ->
        projection.handle(codec.decode(new String(message.getPayload(), StandardCharsets.UTF_8)));
  }

  /** 주문 사본이 클레임보다 늦게 온 경우 잇기 — 주기마다 PENDING_LINK 최대 200건. */
  @Bean
  ClaimRelinker claimRelinker(ClaimSearchProjection projection) {
    return new ClaimRelinker(projection);
  }

  /** order.order.v1 — 바인딩 orderSearchEvents-in-0(설정 저장소). */
  @Bean
  @ConditionalOnProperty(name = "spring.cloud.stream.bindings.orderSearchEvents-in-0.destination")
  Consumer<Message<byte[]>> orderSearchEvents(
      EventEnvelopeCodec codec, OrderSearchProjection projection) {
    return message ->
        projection.handle(codec.decode(new String(message.getPayload(), StandardCharsets.UTF_8)));
  }
}
