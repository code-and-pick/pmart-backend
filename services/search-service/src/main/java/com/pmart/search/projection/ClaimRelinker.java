package com.pmart.search.projection;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * 주문과 아직 이어지지 않은 클레임 검색 문서(PENDING_LINK)를 주기마다 잇는다(2026-12-01). 클레임 사건이 주문 사건보다 먼저 와도 고객 화면에는 주문과
 * 이어진 뒤에만 보인다. 실패는 다음 주기에(로그만).
 */
public class ClaimRelinker {

  private static final Logger log = LoggerFactory.getLogger(ClaimRelinker.class);

  private final ClaimSearchProjection projection;

  public ClaimRelinker(ClaimSearchProjection projection) {
    this.projection = projection;
  }

  @Scheduled(
      fixedDelayString = "${pmart.search.projection.claims.relink-interval:PT2M}",
      initialDelayString = "PT1M")
  public void tick() {
    try {
      projection.relink(200);
    } catch (RuntimeException e) {
      log.warn("클레임 잇기 실패 — 다음 주기에: {}", e.getClass().getSimpleName());
    }
  }
}
