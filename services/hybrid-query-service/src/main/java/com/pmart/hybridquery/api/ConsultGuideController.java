package com.pmart.hybridquery.api;

import com.pmart.common.security.PmartPrincipal;
import com.pmart.common.web.ErrorCode;
import com.pmart.common.web.PmartException;
import com.pmart.hybridquery.api.generated.ConsultApi;
import com.pmart.hybridquery.api.generated.model.ConsultEvidence;
import com.pmart.hybridquery.api.generated.model.ConsultGuide;
import com.pmart.hybridquery.application.ConsultGuide.Evidence;
import org.jspecify.annotations.Nullable;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

/** 상담 도우미(BR-115 ⑤, ADR-0093) — 직원 중 설정 역할(기본 CS_AGENT·OPERATOR_ADMIN)만. */
@RestController
public class ConsultGuideController implements ConsultApi {

  private final com.pmart.hybridquery.application.ConsultGuide guides;

  public ConsultGuideController(com.pmart.hybridquery.application.ConsultGuide guides) {
    this.guides = guides;
  }

  @Override
  public ResponseEntity<ConsultGuide> getRagConsultGuide(
      String xSourceSystem,
      String category,
      @Nullable Boolean memberFound,
      @Nullable String orderStatus) {
    PmartPrincipal p = PmartPrincipal.current().orElse(null);
    if (p == null
        || p.type() != PmartPrincipal.PrincipalType.OPERATOR
        || guides.roles().stream().noneMatch(p::hasRole)) {
      throw new PmartException(ErrorCode.FORBIDDEN, "상담 도우미는 " + guides.roles() + " 만 쓸 수 있습니다.");
    }
    var g = guides.guide(category, memberFound, orderStatus);
    return ResponseEntity.ok(
        new ConsultGuide()
            .category(g.category())
            .memberFound(g.memberFound())
            .orderStatus(g.orderStatus())
            .identity(g.identity() == null ? null : evidence(g.identity()))
            .policies(g.policies().stream().map(ConsultGuideController::evidence).toList()));
  }

  static ConsultEvidence evidence(Evidence e) {
    return new ConsultEvidence()
        .chunkId(e.chunkId())
        .documentId(e.documentId())
        .sectionPath(e.sectionPath())
        .heading(e.heading())
        .documentType(e.documentType())
        .excerpt(e.excerpt());
  }
}
