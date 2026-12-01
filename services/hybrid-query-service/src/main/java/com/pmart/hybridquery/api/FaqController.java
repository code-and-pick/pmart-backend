package com.pmart.hybridquery.api;

import com.pmart.common.security.PmartPrincipal;
import com.pmart.common.web.ErrorCode;
import com.pmart.common.web.PmartException;
import com.pmart.hybridquery.api.generated.FaqsApi;
import com.pmart.hybridquery.api.generated.model.FaqCategory;
import com.pmart.hybridquery.api.generated.model.FaqItem;
import com.pmart.hybridquery.api.generated.model.FaqList;
import com.pmart.hybridquery.api.generated.model.ListRagFaqFeedback200Response;
import com.pmart.hybridquery.api.generated.model.ListRagFaqFeedback200ResponseItemsInner;
import com.pmart.hybridquery.api.generated.model.SendRagFaqFeedback200Response;
import com.pmart.hybridquery.api.generated.model.SendRagFaqFeedbackRequest;
import com.pmart.hybridquery.application.FaqCatalog;
import com.pmart.hybridquery.infrastructure.FaqFeedbackStore;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

/**
 * 고객 FAQ·FAQ 답 의견(BR-115 ③④, 2026-12-01 — 옛 customer-assistant /faqs·/faq-feedback 을 새 RAG 로). 목록·한
 * 항목·의견 보내기는 회원 고객만(토큰 주체 CUSTOMER — 그 밖 403), 의견 집계는 상담원·운영 관리자만. 색인에 FAQ 가 없으면 422
 * CONFIG_REQUIRED.
 */
@RestController
public class FaqController implements FaqsApi {

  private final FaqCatalog faqs;
  private final FaqFeedbackStore feedback;
  private final Clock clock;

  public FaqController(FaqCatalog faqs, FaqFeedbackStore feedback, ObjectProvider<Clock> clock) {
    this.faqs = faqs;
    this.feedback = feedback;
    this.clock = clock.getIfAvailable(Clock::systemUTC);
  }

  static PmartPrincipal requireCustomer() {
    PmartPrincipal p = PmartPrincipal.current().orElse(null);
    if (p == null || p.type() != PmartPrincipal.PrincipalType.CUSTOMER) {
      throw new PmartException(ErrorCode.FORBIDDEN, "회원 고객만 볼 수 있습니다.");
    }
    return p;
  }

  private FaqCatalog.Faq faqOr404(String faqId) {
    return faqs.get(faqId)
        .orElseThrow(() -> PmartException.notFound("FAQ_NOT_FOUND", "지금 색인에 없는 FAQ 입니다."));
  }

  @Override
  public ResponseEntity<FaqList> listRagFaqs(@Nullable String q, @Nullable String category) {
    PmartPrincipal who = requireCustomer();
    FaqCatalog.Listing l = faqs.list(q, category);
    if (l.categories().isEmpty()) {
      throw PmartException.configRequired("rag-customer FAQ");
    }
    Map<String, Boolean> mine = feedback.mine(who.subject());
    return ResponseEntity.ok(
        new FaqList()
            .items(l.items().stream().map(f -> item(f, mine.get(f.faqId()))).toList())
            .categories(
                l.categories().stream()
                    .map(
                        c ->
                            new FaqCategory()
                                .category(c.category())
                                .title(c.title())
                                .count(c.count()))
                    .toList()));
  }

  @Override
  public ResponseEntity<FaqItem> getRagFaq(String faqId) {
    PmartPrincipal who = requireCustomer();
    return ResponseEntity.ok(item(faqOr404(faqId), feedback.mine(who.subject()).get(faqId)));
  }

  /** BR-115 ④ — 한 고객 한 FAQ 하나(다시 누르면 마지막 값, 같은 요청 재전송 안전). 지금 색인에 없는 FAQ 404. */
  @Override
  public ResponseEntity<SendRagFaqFeedback200Response> sendRagFaqFeedback(
      String faqId, String idempotencyKey, String xSourceSystem, SendRagFaqFeedbackRequest body) {
    PmartPrincipal who = requireCustomer();
    faqOr404(faqId);
    boolean helpful = Boolean.TRUE.equals(body.getHelpful());
    feedback.put(who.subject(), faqId, helpful, clock.instant());
    return ResponseEntity.ok(new SendRagFaqFeedback200Response().faqId(faqId).helpful(helpful));
  }

  /** BR-115 ④ — 운영(CS_AGENT·OPERATOR_ADMIN) 집계, 지금 색인의 질문·분류를 붙인다(없어진 FAQ 면 null). */
  @Override
  public ResponseEntity<ListRagFaqFeedback200Response> listRagFaqFeedback() {
    PmartPrincipal p = PmartPrincipal.current().orElse(null);
    if (p == null
        || p.type() != PmartPrincipal.PrincipalType.OPERATOR
        || !(p.hasRole("CS_AGENT") || p.hasRole("OPERATOR_ADMIN"))) {
      throw new PmartException(ErrorCode.FORBIDDEN, "상담원·운영 관리자만 볼 수 있습니다.");
    }
    ListRagFaqFeedback200Response out =
        new ListRagFaqFeedback200Response().items(new ArrayList<>());
    for (FaqFeedbackStore.Stat st : feedback.stats()) {
      FaqCatalog.Faq f = faqs.get(st.faqId()).orElse(null);
      out.addItemsItem(
          new ListRagFaqFeedback200ResponseItemsInner()
              .faqId(st.faqId())
              .category(f == null ? null : f.category())
              .categoryTitle(f == null ? null : f.categoryTitle())
              .question(f == null ? null : f.question())
              .helpfulCount(st.helpful())
              .notHelpfulCount(st.notHelpful())
              .lastAt(OffsetDateTime.ofInstant(st.lastAt(), ZoneOffset.UTC)));
    }
    return ResponseEntity.ok(out);
  }

  static FaqItem item(FaqCatalog.Faq f, @Nullable Boolean myFeedback) {
    return new FaqItem()
        .faqId(f.faqId())
        .category(f.category())
        .categoryTitle(f.categoryTitle())
        .question(f.question())
        .answer(f.answer())
        .myFeedback(myFeedback);
  }
}
