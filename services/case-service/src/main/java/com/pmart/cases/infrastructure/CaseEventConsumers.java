package com.pmart.cases.infrastructure;

import com.pmart.cases.application.CaseInboxService;
import com.pmart.common.messaging.EventConsumers;
import com.pmart.common.messaging.PmartEventConsumer;
import java.util.Set;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 사건함 구독(2026-11-16, 설정 저장소 {@code case-service.yml} 의 바인딩). 처음 켤 때 소비 그룹 시작 위치는 latest(지난 도움요청은
 * delivery-execution 의 임시 처리함에 남아 있다).
 *
 * <ul>
 *   <li>{@code deliveryEvents-in-0} = delivery.delivery.v1 — {@code
 *       DeliveryIncidentRaised}(R-4)·{@code DispatchFailed}(배차 실패, 2026-11-16 — delivery-dispatch 가
 *       같은 토픽에 낸다), 오배송 회수 진행 {@code DeliveryCreated·ReturnPickedUp·ReturnDelivered}(purpose
 *       MISDELIVERY_RECOVERY 만 — DD-2, 2026-11-16). 같은 토픽의 다른 배송 사건은 버린다.
 *   <li>{@code trackingEvents-in-0} = delivery.tracking.v1 — {@code RiderLocationStale} 만(R-6).
 *   <li>{@code sagaEvents-in-0} = order.saga.v1, {@code paymentEvents-in-0} = order.payment.v1 —
 *       사가·결제 이상(R-3, 2026-11-16). 처음 켤 때 latest(지난 이상은 처리 대기 BO-12 에 이미 보인다).
 *   <li>{@code claimEvents-in-0} = order.claim.v1 — {@code ReturnRecoveryFailed}(R-8, 2026-11-17),
 *       {@code ClaimClosed}(2026-11-18 — 열린 반품 회수 실패 사건에 이력만).
 *   <li>{@code qualityEvents-in-0} = mfc.quality.v1 — {@code
 *       QualityIncidentImpactAssessed}(CS-MFC-Q, 2026-11-20 — 품질 사고 영향 주문마다 상담원 사건). 같은 토픽의 다른 사건은
 *       버린다.
 * </ul>
 */
@Configuration(proxyBeanMethods = false)
class CaseEventConsumers {

  @Bean
  PmartEventConsumer deliveryEvents(
      EventConsumers consumers,
      CaseInboxService cases,
      com.pmart.cases.application.MisdeliveryInquiryService misdelivery) {
    return consumers.of(
        e -> DELIVERY_TYPES.contains(e.eventType()),
        e -> {
          // R-16(ADR-0086): 배송 사본 — 고객 오배송 문의가 전달 완료 배송인지 본다
          if ("DeliveryCreated".equals(e.eventType())
              || "DeliveryCompleted".equals(e.eventType())) {
            misdelivery.onDelivery(e);
          }
          if ("DeliveryCompleted".equals(e.eventType())) {
            return;
          }
          if (RECOVERY_TYPES.contains(e.eventType())) {
            cases.onRecoveryProgress(e);
          } else if ("HelpRequestReopened".equals(e.eventType())) {
            cases.onHelpRequestReopened(e);
          } else if ("DispatchDelayed".equals(e.eventType())) {
            cases.onDispatchDelayed(e);
          } else if ("DispatchFailed".equals(e.eventType())) {
            cases.onDispatchFailed(e);
          } else {
            cases.onDeliveryIncident(e);
          }
        });
  }

  /**
   * commerce.customer.v1 — 고객 이용제한·정지 사본(2026-11-23 CU-7, CustomerRestricted). 바인딩이 설정에 있을 때만
   * 만든다(설정에 없는 함수 빈은 기동을 멈춘다 — 이미지·설정 순서 상관없게).
   */
  @Bean
  @org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(
      "spring.cloud.stream.bindings.customerEvents-in-0.destination")
  PmartEventConsumer customerEvents(
      EventConsumers consumers, com.pmart.cases.application.CustomerRestrictions restrictions) {
    return consumers.of(
        e -> com.pmart.cases.application.CustomerRestrictions.EVENT.equals(e.eventType()),
        restrictions::onEvent);
  }

  @Bean
  PmartEventConsumer trackingEvents(EventConsumers consumers, CaseInboxService cases) {
    return consumers.of(e -> "RiderLocationStale".equals(e.eventType()), cases::onLocationStale);
  }

  /**
   * R-3: order.saga.v1 — {@code ReconciliationRequired}·{@code CompensationExecuted}(성공 아닌 것만 사건).
   */
  @Bean
  PmartEventConsumer sagaEvents(EventConsumers consumers, CaseInboxService cases) {
    return consumers.of(e -> SAGA_TYPES.contains(e.eventType()), cases::onOrderException);
  }

  /**
   * R-3: order.payment.v1 — {@code PaymentMismatch}·{@code PaymentResultUnknown}(상신된 것만 사건), {@code
   * RefundResult}(0.44.0 오배송 환불 끝 안내).
   */
  @Bean
  PmartEventConsumer paymentEvents(
      EventConsumers consumers,
      CaseInboxService cases,
      com.pmart.cases.application.MisdeliveryInquiryService misdelivery) {
    return consumers.of(
        e -> PAYMENT_TYPES.contains(e.eventType()) || "RefundResult".equals(e.eventType()),
        e -> {
          if ("RefundResult".equals(e.eventType())) {
            misdelivery.onRefundResult(e); // 0.44.0 — 오배송 문의 환불 끝 안내
          } else {
            cases.onOrderException(e);
          }
        });
  }

  /**
   * R-8(2026-11-17): order.claim.v1 — {@code ReturnRecoveryFailed}(반품 회수 실패 → 상담원 재연락), {@code
   * ClaimClosed}(2026-11-18 — 열린 그 사건에 "반품 끝남" 이력만).
   */
  @Bean
  PmartEventConsumer claimEvents(
      EventConsumers consumers,
      CaseInboxService cases,
      com.pmart.cases.application.MisdeliveryInquiryService misdelivery) {
    return consumers.of(
        e ->
            "ReturnRecoveryFailed".equals(e.eventType())
                || "ClaimClosed".equals(e.eventType())
                || "RefundIntentCreated".equals(e.eventType()),
        e -> {
          if ("RefundIntentCreated".equals(e.eventType())) {
            misdelivery.onRefundIntent(e); // 0.44.0 — 오배송 문의 환불 선택에 잇기
          } else if ("ClaimClosed".equals(e.eventType())) {
            cases.onClaimClosed(e); // 2026-11-18 — 열린 반품 회수 실패 사건에 이력만
          } else {
            cases.onReturnRecoveryFailed(e);
          }
        });
  }

  /** CS-MFC-Q(2026-11-20): mfc.quality.v1 — {@code QualityIncidentImpactAssessed} 만. */
  @Bean
  PmartEventConsumer qualityEvents(EventConsumers consumers, CaseInboxService cases) {
    return consumers.of(
        e -> "QualityIncidentImpactAssessed".equals(e.eventType()), cases::onQualityImpactAssessed);
  }

  private static final Set<String> DELIVERY_TYPES =
      Set.of(
          "DeliveryIncidentRaised",
          "DispatchFailed",
          "DispatchDelayed",
          "HelpRequestReopened",
          "DeliveryCreated",
          "DeliveryCompleted",
          "ReturnPickedUp",
          "ReturnDelivered");

  /** 오배송 회수 진행(DD-2, 2026-11-16) — purpose MISDELIVERY_RECOVERY 만 사건에 잇는다. */
  private static final Set<String> RECOVERY_TYPES =
      Set.of("DeliveryCreated", "ReturnPickedUp", "ReturnDelivered");

  private static final Set<String> SAGA_TYPES =
      Set.of("ReconciliationRequired", "CompensationExecuted");
  private static final Set<String> PAYMENT_TYPES =
      Set.of("PaymentMismatch", "PaymentResultUnknown");
}
