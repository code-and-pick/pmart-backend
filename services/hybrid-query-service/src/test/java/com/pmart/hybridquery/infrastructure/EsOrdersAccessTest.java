package com.pmart.hybridquery.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import com.pmart.common.web.ElasticsearchAccess;
import com.pmart.hybridquery.application.RagQueryProperties;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/** 주문 읽기 전용 ES 계정(2026-11-30) — 있으면 그 계정, 없으면 서비스 계정. */
class EsOrdersAccessTest {

  static RagQueryProperties props(ElasticsearchAccess orders) {
    return new RagQueryProperties(
        null,
        null,
        1.5,
        20,
        0.7,
        0.1,
        3,
        0.58,
        60,
        Duration.ofSeconds(1),
        null,
        new RagQueryProperties.Orders(true, null, 0, orders));
  }

  @Test
  void ordersUseOwnAccountWhenConfigured() {
    var service = new ElasticsearchAccess("pmart-rag-query", "s", "es-search");
    var own =
        EsOrders.ordersAccess(
            props(new ElasticsearchAccess("pmart-rag-orders", "o", null)), service);
    assertThat(own.username()).isEqualTo("pmart-rag-orders");
    assertThat(own.password()).isEqualTo("o");
    assertThat(own.sslBundle()).isEqualTo("es-search");
    assertThat(EsOrders.ordersAccess(props(null), service)).isSameAs(service);
    assertThat(EsOrders.ordersAccess(props(new ElasticsearchAccess(null, null, null)), service))
        .isSameAs(service);
  }
}
