package com.pmart.hybridquery.domain;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * 고객 주문 목록 규칙(지시서 1011 §7, 2026-12-01) — order-service listOrders(0.28.0) 계약 그대로를 검색 사본 조회로 옮길 때의
 * 기간·검색어·커서. 모델·네트워크 없음(시험 가능).
 */
public final class OrderListRules {

  public static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
  public static final int MAX_Q = 100;

  /** 확정 시각 범위 [from, to) — null 은 그쪽 끝 없음. */
  public record Period(@Nullable Instant from, @Nullable Instant to) {}

  /** 잘못된 요청(400) — 메시지는 고객에게 보일 수 있다. */
  public static final class InvalidRequest extends RuntimeException {
    public InvalidRequest(String message) {
      super(message);
    }
  }

  private OrderListRules() {}

  /**
   * 기간: 둘 다 없으면 최근 3개월(오늘 서울 날짜 3개월 전 0시부터 — 끝 없음), from 만 → 그날 0시부터, to 만 → 그다음 날 0시 전까지, from >
   * to 는 400.
   *
   * @param today 첫 쪽의 오늘(커서에 묶어 다음 쪽도 같은 기간)
   */
  public static Period period(@Nullable LocalDate from, @Nullable LocalDate to, LocalDate today) {
    if (from != null && to != null && from.isAfter(to)) {
      throw new InvalidRequest("시작 날짜가 끝 날짜보다 늦습니다.");
    }
    if (from == null && to == null) {
      return new Period(today.minusMonths(3).atStartOfDay(SEOUL).toInstant(), null);
    }
    return new Period(
        from == null ? null : from.atStartOfDay(SEOUL).toInstant(),
        to == null ? null : to.plusDays(1).atStartOfDay(SEOUL).toInstant());
  }

  /** 검색어: 앞뒤 공백 제거, 비면 null, 100자 넘으면 400. */
  public static @Nullable String query(@Nullable String q) {
    if (q == null) {
      return null;
    }
    String t = q.strip();
    if (t.isEmpty()) {
      return null;
    }
    if (t.length() > MAX_Q) {
      throw new InvalidRequest("검색어는 100자까지입니다.");
    }
    return t;
  }

  /** ES wildcard 값 — 부분 일치("*q*"), 와일드카드 글자(* ? \)는 글자 그대로. */
  public static String wildcard(String q) {
    return "*" + q.replace("\\", "\\\\").replace("*", "\\*").replace("?", "\\?") + "*";
  }

  /** 커서를 묶는 조건 — 고객·상태·from·to·q·첫 쪽 날짜(기본 3개월 기준). */
  public static String binding(
      String customerId,
      @Nullable String status,
      @Nullable LocalDate from,
      @Nullable LocalDate to,
      @Nullable String q,
      LocalDate firstPageDay) {
    String raw =
        String.join(
            "\n",
            customerId,
            String.valueOf(status),
            String.valueOf(from),
            String.valueOf(to),
            String.valueOf(q),
            firstPageDay.toString());
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8)))
          .substring(0, 32);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  /** 커서 내용 — 마지막 정렬 값(확정 시각 ms·orderId), 묶은 조건, 첫 쪽 날짜. */
  public record Cursor(long confirmedAtMs, String orderId, String binding, LocalDate firstPageDay) {
    public List<Object> after() {
      return List.of(confirmedAtMs, orderId);
    }
  }

  public static String encode(Cursor c) {
    String raw = c.confirmedAtMs() + "|" + c.orderId() + "|" + c.binding() + "|" + c.firstPageDay();
    return Base64.getUrlEncoder()
        .withoutPadding()
        .encodeToString(raw.getBytes(StandardCharsets.UTF_8));
  }

  /** 읽을 수 없는 커서는 400. 조건 일치는 호출자가 binding 으로 본다. */
  public static Cursor decode(String cursor) {
    try {
      String raw = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
      String[] p = raw.split("\\|", -1);
      if (p.length != 4 || p[1].isEmpty()) {
        throw new InvalidRequest("잘못된 커서입니다. 처음부터 다시 조회하세요.");
      }
      return new Cursor(Long.parseLong(p[0]), p[1], p[2], LocalDate.parse(p[3]));
    } catch (IllegalArgumentException | java.time.DateTimeException e) {
      throw new InvalidRequest("잘못된 커서입니다. 처음부터 다시 조회하세요.");
    }
  }
}
