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
  OrderBackfill orderBackfill(
      OrderExportClient exports,
      OrderSearchProjection projection,
      BackfillRunStore runs,
      Clock clock,
      ProjectionProperties props) {
    return new OrderBackfill(exports, projection, runs, clock, props.pageSize(), props.pause());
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
