package com.pmart.common.web;

import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.http.HttpHeaders;
import org.springframework.web.client.RestClient;

/**
 * 서비스가 Elasticsearch 에 붙을 때의 인증·HTTPS 신뢰({@code pmart.elasticsearch.*}) — 검색 ES 에 인증·역할·HTTPS 를 켜는
 * 준비(docs/rag/planning/2026-11-30-es-search-auth-tls-plan.md). 접속 방법만 다룬다(업무 로직 없음).
 *
 * <ul>
 *   <li>모두 비어 있으면 지금처럼 인증 없음·JDK 기본 신뢰(로컬·시험·전환 전 LAN).
 *   <li>{@code username}·{@code password}: 기본 인증. 비밀번호는 Vault 에서 오며 로그·예외 메시지에 넣지 않는다.
 *   <li>{@code sslBundle}: Spring SSL 묶음 이름({@code
 *       spring.ssl.bundle.pem.<이름>.truststore.certificate} 에 LAN 루트 CA) — <b>ES 연결에만</b> 그 신뢰를
 *       쓴다(다른 외부 HTTPS 는 JDK 기본 신뢰 그대로). 인증서 검증을 끄는 설정은 두지 않는다.
 * </ul>
 *
 * 잘못 짝지은 설정(계정만 있고 비밀번호 없음, 없는 묶음 이름)은 시작할 때 실패한다 — 조용히 인증 없이 붙지 않는다.
 */
@ConfigurationProperties(prefix = "pmart.elasticsearch")
public record ElasticsearchAccess(
    @Nullable String username, @Nullable String password, @Nullable String sslBundle) {

  public ElasticsearchAccess {
    username = blankToNull(username);
    password = blankToNull(password);
    sslBundle = blankToNull(sslBundle);
    if ((username == null) != (password == null)) {
      throw new IllegalStateException(
          "pmart.elasticsearch.username 과 password 는 함께 정해야 한다(하나만 있음)");
    }
  }

  /** 인증 없음·기본 신뢰 — 지금 동작(시험·로컬). */
  public static ElasticsearchAccess none() {
    return new ElasticsearchAccess(null, null, null);
  }

  public boolean authenticated() {
    return username != null;
  }

  /** ES 용 HTTP 클라이언트에 묶음의 신뢰를 건다. 묶음이 없으면 그대로. */
  public HttpClient.Builder applyTls(HttpClient.Builder http, @Nullable SslBundles bundles) {
    if (sslBundle == null) {
      return http;
    }
    if (bundles == null) {
      throw new IllegalStateException("SSL 묶음을 쓸 수 없음: " + sslBundle);
    }
    return http.sslContext(bundles.getBundle(sslBundle).createSslContext());
  }

  /** ES 용 RestClient 에 기본 인증 머리글을 단다. 계정이 없으면 그대로. */
  public RestClient.Builder applyAuth(RestClient.Builder rest) {
    if (username == null) {
      return rest;
    }
    String token =
        Base64.getEncoder()
            .encodeToString((username + ":" + password).getBytes(StandardCharsets.UTF_8));
    return rest.defaultHeader(HttpHeaders.AUTHORIZATION, "Basic " + token);
  }

  /** 비밀번호는 문자열로 내보내지 않는다(로그에 설정 객체가 찍혀도). */
  @Override
  public String toString() {
    return "ElasticsearchAccess[username="
        + username
        + ", password="
        + (password == null ? "null" : "****")
        + ", sslBundle="
        + sslBundle
        + "]";
  }

  private static @Nullable String blankToNull(@Nullable String s) {
    return s == null || s.isBlank() ? null : s;
  }
}
