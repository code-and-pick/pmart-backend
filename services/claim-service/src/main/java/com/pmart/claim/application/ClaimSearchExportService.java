package com.pmart.claim.application;

import com.pmart.claim.domain.ClaimListRules;
import com.pmart.claim.infrastructure.ClaimStore;
import com.pmart.claim.infrastructure.ClaimStore.ClaimRow;
import com.pmart.claim.infrastructure.ClaimStore.LineRow;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 검색 적재용 클레임 내보내기(0.16.0, 지시서 1011 클레임 연결 — 사용자 "추천대로"). 한 쪽은 한 읽기 트랜잭션, asOf = 읽기 시각. 고객에게 보일 칸만
 * 꺼낸다(계정 ID·사유 상세·귀책·본인 확인·금액 상세는 넣지 않음 — 매핑은 api 계층).
 */
@Service
public class ClaimSearchExportService {

  public static final int MAX_SIZE = 500;

  /** 클레임 하나 — 줄·환불 상태·순번. */
  public record Item(
      ClaimRow claim, List<LineRow> lines, String refundState, @Nullable Integer claimSeq) {}

  public record Page(List<Item> items, @Nullable String nextCursor, Instant asOf) {}

  private final ClaimStore store;
  private final Clock clock;

  public ClaimSearchExportService(ClaimStore store, Clock clock) {
    this.store = store;
    this.clock = clock;
  }

  /** 지정한 클레임만(최대 100, 사건 뒤 다시 읽기). nextCursor 없음. */
  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public Page byIds(List<String> claimIds) {
    if (claimIds.size() > 100) {
      throw new IllegalArgumentException("claimIds 100개까지");
    }
    Instant asOf = clock.instant();
    List<Item> items = items(store.exportByIds(claimIds));
    return new Page(items, null, asOf);
  }

  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public Page page(@Nullable String after, int size) {
    if (size < 1 || size > MAX_SIZE) {
      throw new IllegalArgumentException("size 1~" + MAX_SIZE);
    }
    Instant asOf = clock.instant();
    List<ClaimRow> rows = store.exportPage(after, size);
    String next = rows.size() < size ? null : rows.get(rows.size() - 1).claimId();
    return new Page(items(rows), next, asOf);
  }

  private List<Item> items(List<ClaimRow> rows) {
    List<String> ids = rows.stream().map(ClaimRow::claimId).toList();
    Map<String, List<ClaimStore.RefundBrief>> refunds = store.refundBriefs(ids);
    Map<String, Integer> seqs = store.claimSeqs(ids);
    List<Item> items =
        rows.stream()
            .map(
                c ->
                    new Item(
                        c,
                        store.lines(c.claimId()),
                        ClaimListRules.refundState(
                            refunds.getOrDefault(c.claimId(), List.of()).stream()
                                .map(ClaimStore.RefundBrief::state)
                                .toList()),
                        seqs.get(c.claimId())))
            .toList();
    return items;
  }
}
