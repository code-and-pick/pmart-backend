package com.pmart.hybridquery.api;

import com.pmart.common.security.PmartPrincipal;
import com.pmart.common.web.ErrorCode;
import com.pmart.common.web.PmartException;
import com.pmart.hybridquery.api.generated.OrdersApi;
import com.pmart.hybridquery.api.generated.model.ListRagRecentOrders200Response;
import com.pmart.hybridquery.api.generated.model.OrderBrief;
import com.pmart.hybridquery.api.generated.model.OrderBriefArrivalWindow;
import com.pmart.hybridquery.application.RagQueryProperties;
import com.pmart.hybridquery.domain.OrderAnswer;
import com.pmart.hybridquery.domain.OrderScope;
import com.pmart.hybridquery.infrastructure.EsOrders;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/**
 * 고객 최근 주문(BR-115 ⑦, 2026-12-01 — 사용자 "최근 주문 목록 조회 경로 하나만 추가해줘"). 옛 customer-assistant
 * /recent-orders 와 같은 응답. 주문 질문과 같은 범위(토큰 주체 본인, 숨긴 주문 제외), 확정 시각 최근 순. 고객이 아니면 403, 주문 질문이 꺼져 있거나
 * 사본을 못 읽으면 503(빈 목록과 구분).
 */
@RestController
public class RecentOrdersController implements OrdersApi {

  private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
  private static final DateTimeFormatter HM = DateTimeFormatter.ofPattern("HH:mm");

  private final RagQueryProperties props;
  private final EsOrders orders;

  public RecentOrdersController(RagQueryProperties props, EsOrders orders) {
    this.props = props;
    this.orders = orders;
  }

  @Override
  public ResponseEntity<ListRagRecentOrders200Response> listRagRecentOrders(Integer size) {
    PmartPrincipal p = PmartPrincipal.current().orElse(null);
    if (p == null || p.type() != PmartPrincipal.PrincipalType.CUSTOMER) {
      throw new PmartException(ErrorCode.FORBIDDEN, "회원 고객만 볼 수 있습니다.");
    }
    if (props.orders() == null || !props.orders().enabled()) {
      throw PmartException.dependencyUnavailable("주문 조회가 꺼져 있습니다.", null);
    }
    var scope =
        OrderScope.filter(true, p.subject(), List.of(), List.of())
            .orElseThrow(() -> new PmartException(ErrorCode.FORBIDDEN, "회원 고객만 볼 수 있습니다."));
    List<JsonNode> found;
    try {
      found = orders.recent(props.orders().alias(), scope, size == null ? 5 : size);
    } catch (RuntimeException e) {
      throw PmartException.dependencyUnavailable("주문 조회에 실패했습니다.", e);
    }
    return ResponseEntity.ok(
        new ListRagRecentOrders200Response()
            .items(found.stream().map(RecentOrdersController::brief).toList()));
  }

  static OrderBrief brief(JsonNode o) {
    String status = o.path("status").asString("");
    OrderBrief b =
        new OrderBrief()
            .orderId(o.path("orderId").asString())
            .orderNumber(o.path("orderNumber").asString(null))
            .status(status)
            .statusLabel(OrderAnswer.label(status))
            .itemCount(o.path("lines").isArray() ? o.path("lines").size() : null)
            .totalAmount(o.path("totalAmount").isNumber() ? o.path("totalAmount").asInt() : null);
    String confirmed = o.path("confirmedAt").asString(null);
    if (confirmed != null) {
      b.orderedAt(OffsetDateTime.ofInstant(Instant.parse(confirmed), ZoneOffset.UTC));
    }
    JsonNode w = o.path("arrivalWindow");
    if (w.hasNonNull("start") && w.hasNonNull("end")) {
      var start = Instant.parse(w.path("start").asString()).atZone(SEOUL);
      var end = Instant.parse(w.path("end").asString()).atZone(SEOUL);
      b.arrivalWindow(
          new OrderBriefArrivalWindow()
              .date(start.toLocalDate())
              .start(start.format(HM))
              .end(end.format(HM)));
    }
    return b;
  }
}
