package com.pmart.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpStatusCode;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.client.RestClient;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * config-server 가 Vault <b>만</b> 백엔드로 쓸 때(Eum 구조 — 일반 설정까지 Vault, 2026-11-29 LAN 시험 전 확인).
 *
 * <p>pmart-config 의 파일 하나 = Vault 경로 하나({@code application}, {@code application,lan}, {@code <앱>},
 * {@code <앱>,lan})로 옮겼을 때, 같은 속성의 우선순위가 Git 과 같은지 본다. Git(config-server) 순서: {@code <앱>-lan} >
 * {@code application-lan} > {@code <앱>} > {@code application}.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("vault")
class ConfigServerVaultOnlyIT {

  static final String PASSWORD = "it-vault-only-password";
  static final String CA_IN_CONTAINER = "/tmp/vault-ca.pem";
  static final GenericContainer<?> VAULT;
  static final String ROLE_ID;
  static final String SECRET_ID;
  static final Path CA;

  static {
    try {
      VAULT =
          new GenericContainer<>("hashicorp/vault:1.21.4")
              .withCommand(
                  "server",
                  "-dev",
                  "-dev-tls",
                  "-dev-tls-cert-dir=/tmp",
                  "-dev-tls-san=localhost",
                  "-dev-root-token-id=root",
                  "-dev-listen-address=0.0.0.0:8200")
              .withExposedPorts(8200)
              .waitingFor(Wait.forLogMessage(".*Vault server started.*", 1));
      VAULT.start();
      CA = Files.createTempFile("vault-only-ca", ".pem");
      VAULT.copyFileFromContainer(CA_IN_CONTAINER, CA.toString());
      System.setProperty("PMART_VAULT_CA_PEM", CA.toString());
      sh("vault secrets enable -path=appconfig -version=2 kv");
      // 네 경로 모두에 order 를 두고, 각 경로에만 있는 값도 하나씩
      sh("vault kv put appconfig/application order=application only.application=a");
      sh("vault kv put 'appconfig/application,lan' order=application-lan only.application-lan=b");
      sh("vault kv put appconfig/demo-service order=demo only.demo=c x.shared=demo");
      sh(
          "vault kv put 'appconfig/demo-service,lan' order=demo-lan only.demo-lan=d"
              + " spring.datasource.password=s3");
      // application-lan 과 <앱> 이 겹치는 속성 — Git 에서는 application-lan 이 이긴다
      sh("vault kv patch 'appconfig/application,lan' x.shared=application-lan");
      sh(
          "printf 'path \"appconfig/data/*\" { capabilities = [\"read\"] }\\n'"
              + " | vault policy write config-server-vault-only -");
      sh("vault auth enable approle");
      sh("vault write auth/approle/role/cs token_policies=config-server-vault-only token_ttl=1h");
      ROLE_ID = sh("vault read -field=role_id auth/approle/role/cs/role-id").strip();
      SECRET_ID = sh("vault write -f -field=secret_id auth/approle/role/cs/secret-id").strip();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  static String sh(String cmd) throws Exception {
    var r =
        VAULT.execInContainer(
            "sh",
            "-c",
            "export VAULT_ADDR=https://127.0.0.1:8200 VAULT_CACERT="
                + CA_IN_CONTAINER
                + " VAULT_TOKEN=root; "
                + cmd);
    assertThat(r.getExitCode()).as(cmd + " → " + r.getStderr()).isZero();
    return r.getStdout();
  }

  @DynamicPropertySource
  static void props(DynamicPropertyRegistry r) {
    r.add("spring.security.user.password", () -> PASSWORD);
    // Git 은 쓰지 않지만 Git 설정 검증이 SSH 키를 요구하지 않게(LAN 은 configtree 에 키가 있다)
    r.add("spring.cloud.config.server.git.ignore-local-ssh-settings", () -> "false");
    r.add("PMART_VAULT_HOST", () -> "localhost");
    r.add("PMART_VAULT_PORT", () -> VAULT.getMappedPort(8200));
    r.add("spring.cloud.config.server.vault.backend", () -> "appconfig");
    r.add("spring.cloud.config.server.vault.app-role.role-id", () -> ROLE_ID);
    r.add("spring.cloud.config.server.vault.app-role.secret-id", () -> SECRET_ID);
  }

  @AfterAll
  static void cleanup() throws Exception {
    System.clearProperty("PMART_VAULT_CA_PEM");
    VAULT.stop();
    Files.deleteIfExists(CA);
  }

  @LocalServerPort int port;

  @Test
  void 경로_순서가_Git_과_같다() {
    String body =
        RestClient.builder()
            .baseUrl("http://localhost:" + port)
            .defaultStatusHandler(HttpStatusCode::isError, (req, resp) -> {})
            .build()
            .get()
            .uri("/demo-service/lan")
            .headers(h -> h.setBasicAuth("pmart", PASSWORD))
            .exchange(
                (req, resp) -> {
                  assertThat(resp.getStatusCode().value()).isEqualTo(200);
                  return new String(resp.getBody().readAllBytes(), StandardCharsets.UTF_8);
                });
    JsonNode sources = new ObjectMapper().readTree(body).path("propertySources");
    List<String> names = new ArrayList<>();
    sources.forEach(s -> names.add(s.path("name").asString()));
    assertThat(names)
        .containsExactly(
            "vault:demo-service,lan",
            "vault:application,lan",
            "vault:demo-service",
            "vault:application");
    Map<String, String> merged = new HashMap<>();
    for (int i = sources.size() - 1; i >= 0; i--) {
      sources
          .get(i)
          .path("source")
          .properties()
          .forEach(e -> merged.put(e.getKey(), e.getValue().asString()));
    }
    assertThat(merged)
        .containsEntry("order", "demo-lan")
        .containsEntry("x.shared", "application-lan")
        .containsEntry("only.application", "a")
        .containsEntry("only.application-lan", "b")
        .containsEntry("only.demo", "c")
        .containsEntry("only.demo-lan", "d")
        .containsEntry("spring.datasource.password", "s3");
  }
}
