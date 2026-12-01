package com.pmart.hybridquery.domain;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * 고객 FAQ 규칙(BR-115 ③, 2026-12-01 — 옛 customer-assistant 0.6.0 FaqExtractor 와 같은 뜻). 분류 = 문서 파일 이름의
 * 번호 뒤( "customer/faq/02-cancel.md" → cancel), 질문 = 절 제목에서 지위 표시 태그("[확정 정책]" 등)를 뗀 것, faqId = 분류 +
 * "-" + 질문 SHA-256 앞 10자(재색인해도 같은 문서·같은 질문이면 같다).
 */
public final class FaqRules {

  private static final Pattern TAG = Pattern.compile("\\s*\\[[^\\[\\]]{1,20}\\]\\s*$");
  private static final Pattern FILE = Pattern.compile("^(?:.*/)?(?:\\d+-)?([a-z0-9-]+)\\.md$");

  private FaqRules() {}

  public static @Nullable String category(String documentId) {
    var m = FILE.matcher(documentId);
    return m.matches() ? m.group(1) : null;
  }

  public static String question(String heading) {
    return TAG.matcher(heading).replaceAll("").strip();
  }

  public static String faqId(String category, String question) {
    try {
      byte[] h =
          MessageDigest.getInstance("SHA-256").digest(question.getBytes(StandardCharsets.UTF_8));
      return category + "-" + HexFormat.of().formatHex(h).substring(0, 10);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  /** 질문·답에서 부분 문자열(대소문자·앞뒤 공백 무시, 답의 굵게·코드 표시는 빼고). 빈 검색어는 모두 맞음. */
  public static boolean matches(@Nullable String q, String question, String answer) {
    if (q == null || q.isBlank()) {
      return true;
    }
    String needle = q.strip().toLowerCase(Locale.ROOT);
    String plain = answer.replace("**", "").replace("`", "");
    return question.toLowerCase(Locale.ROOT).contains(needle)
        || plain.toLowerCase(Locale.ROOT).contains(needle);
  }
}
