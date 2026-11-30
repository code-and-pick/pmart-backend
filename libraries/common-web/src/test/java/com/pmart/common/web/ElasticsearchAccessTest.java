package com.pmart.common.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.http.HttpClient;
import org.junit.jupiter.api.Test;

class ElasticsearchAccessTest {

  @Test
  void emptySettingsKeepTodaysBehaviour() {
    ElasticsearchAccess a = new ElasticsearchAccess(" ", "", null);
    assertThat(a.authenticated()).isFalse();
    HttpClient.Builder b = HttpClient.newBuilder();
    assertThat(a.applyTls(b, null)).isSameAs(b); // 묶음이 없으면 JDK 기본 신뢰 그대로
  }

  @Test
  void usernameWithoutPasswordFailsAtStartup() {
    assertThatThrownBy(() -> new ElasticsearchAccess("pmart-x", null, null))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageNotContaining("****");
  }

  @Test
  void namedBundleWithoutBundlesFailsInsteadOfConnectingWithoutTrust() {
    assertThatThrownBy(
            () ->
                new ElasticsearchAccess(null, null, "es-search")
                    .applyTls(HttpClient.newBuilder(), null))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void passwordIsNotPrinted() {
    assertThat(new ElasticsearchAccess("pmart-x", "s3cret-value", "es-search").toString())
        .doesNotContain("s3cret-value")
        .contains("****");
  }
}
