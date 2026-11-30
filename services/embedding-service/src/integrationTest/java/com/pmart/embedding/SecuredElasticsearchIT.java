package com.pmart.embedding;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.pmart.common.web.ElasticsearchAccess;
import com.pmart.embedding.application.EmbeddingProperties;
import com.pmart.embedding.domain.Scope;
import com.pmart.embedding.infrastructure.EsChunks;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.ssl.DefaultSslBundleRegistry;
import org.springframework.boot.ssl.SslBundle;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.boot.ssl.pem.PemSslStoreBundle;
import org.springframework.boot.ssl.pem.PemSslStoreDetails;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import tools.jackson.databind.json.JsonMapper;

/**
 * 검색 ES 에 인증·역할·HTTPS 를 켠 상태(2026-11-30 결정 A안 + TLS)에서 이 서비스의 ES 클라이언트가 동작하는지 — 실제 ES 8.18 이 처음 뜰 때
 * 만드는 자체 CA·HTTPS 인증서(LAN 사설 CA 대신)를 Spring SSL 묶음으로 신뢰한다.
 *
 * <ul>
 *   <li>읽기 계정(`pmart_rag_read` 역할)으로 ACTIVE 청크를 읽는다.
 *   <li>비밀번호가 틀리면 401 — 빈 색인으로 읽지 않는다(예외).
 *   <li>CA 를 신뢰하지 않으면(JDK 기본 신뢰) 연결 실패 — 인증서 검증을 끄지 않았다.
 *   <li>읽기 계정은 쓰기 403(최소 권한). `_analyze` 가 읽기 권한으로 되는지(rag-query 용 역할 확인).
 * </ul>
 */
class SecuredElasticsearchIT {

  /** 시험 컨테이너 전용 값(운영 비밀 아님). */
  static final String ELASTIC_PASSWORD = "it-" + UUID.randomUUID();

  static final String READER_PASSWORD = "it-" + UUID.randomUUID();

  static final String QUERY_PASSWORD = "it-" + UUID.randomUUID();

  static final GenericContainer<?> ES =
      new GenericContainer<>("docker.elastic.co/elasticsearch/elasticsearch:8.18.0")
          // 보안 설정을 주지 않으면 처음 뜰 때 CA·HTTPS 인증서를 스스로 만든다(config/certs/http_ca.crt)
          .withEnv("discovery.type", "single-node")
          .withEnv("ELASTIC_PASSWORD", ELASTIC_PASSWORD)
          .withEnv("ES_JAVA_OPTS", "-Xms512m -Xmx512m")
          .withCommand(
              "sh",
              "-c",
              "bin/elasticsearch-plugin list | grep -q analysis-nori"
                  + " || bin/elasticsearch-plugin install --batch analysis-nori;"
                  + " exec /usr/local/bin/docker-entrypoint.sh eswrapper")
          .withExposedPorts(9200)
          .waitingFor(
              Wait.forLogMessage(".*\"message\":\"started.*", 1)
                  .withStartupTimeout(Duration.ofMinutes(5)));

  static Path ca;
  static String url;
  static SslBundles bundles;

  @BeforeAll
  static void start() throws Exception {
    ES.start();
    ca = Files.createTempFile("es-http-ca", ".crt");
    ES.copyFileFromContainer("/usr/share/elasticsearch/config/certs/http_ca.crt", ca.toString());
    url = "https://" + ES.getHost() + ":" + ES.getMappedPort(9200);
    SslBundle bundle =
        SslBundle.of(
            new PemSslStoreBundle(null, PemSslStoreDetails.forCertificate(Files.readString(ca))));
    bundles = new DefaultSslBundleRegistry("es-search", bundle);

    // 관리(elastic)로 색인·역할·계정 — 운영에서는 es-init 이 하는 일
    byte[] def =
        Files.readAllBytes(
            Path.of("../chunking-service/src/main/resources/elasticsearch/rag-chunks-v2.json"));
    admin("PUT", "/rag-operator-v2", new String(def, StandardCharsets.UTF_8));
    admin(
        "POST",
        "/_aliases",
        "{\"actions\":[{\"add\":{\"index\":\"rag-operator-v2\",\"alias\":\"rag-operator\"}}]}");
    admin(
        "PUT",
        "/_security/role/pmart_rag_read",
        "{\"indices\":[{\"names\":[\"rag-operator*\",\"rag-customer*\"],"
            + "\"privileges\":[\"read\",\"view_index_metadata\"]}]}");
    admin(
        "PUT",
        "/_security/user/pmart-embedding",
        "{\"password\":\"" + READER_PASSWORD + "\",\"roles\":[\"pmart_rag_read\"]}");
    // rag-query: 읽기 + 질문 형태소 분석(_analyze) — 읽기 권한에 분석이 들지 않는다(2026-11-30 이 시험에서 확인)
    admin(
        "PUT",
        "/_security/role/pmart_rag_query",
        "{\"indices\":[{\"names\":[\"rag-operator*\",\"rag-customer*\"],"
            + "\"privileges\":[\"read\",\"view_index_metadata\",\"indices:admin/analyze\"]}]}");
    admin(
        "PUT",
        "/_security/user/pmart-rag-query",
        "{\"password\":\"" + QUERY_PASSWORD + "\",\"roles\":[\"pmart_rag_query\"]}");
    admin(
        "PUT",
        "/rag-operator/_doc/s0?refresh=true",
        "{\"chunkId\":\"s0\",\"documentId\":\"operator/sec.md\",\"contentSha256\":\"sh\","
            + "\"commit\":\"c\",\"sectionPath\":\"보안 > 제1조\",\"ordinal\":0,"
            + "\"content\":\"인증 시험 본문\",\"status\":\"ACTIVE\"}");
  }

  @AfterAll
  static void stop() throws Exception {
    ES.stop();
    if (ca != null) {
      Files.deleteIfExists(ca);
    }
  }

  static HttpClient trusting() {
    return HttpClient.newBuilder()
        .sslContext(bundles.getBundle("es-search").createSslContext())
        .build();
  }

  static int call(String user, String password, String method, String path, String body)
      throws Exception {
    HttpRequest.Builder r =
        HttpRequest.newBuilder(URI.create(url + path))
            .header(
                "Authorization",
                "Basic "
                    + Base64.getEncoder()
                        .encodeToString((user + ":" + password).getBytes(StandardCharsets.UTF_8)))
            .header("Content-Type", "application/json")
            .method(method, HttpRequest.BodyPublishers.ofString(body == null ? "" : body));
    return trusting().send(r.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
  }

  static void admin(String method, String path, String body) throws Exception {
    int s = call("elastic", ELASTIC_PASSWORD, method, path, body);
    assertThat(s).as(method + " " + path).isBetween(200, 299);
  }

  static EsChunks chunks(ElasticsearchAccess access, SslBundles b) {
    return new EsChunks(
        new EmbeddingProperties(url, "fake", 1024, 8, null, null, null),
        JsonMapper.builder().build(),
        access,
        b);
  }

  @Test
  void readerAccountReadsActiveChunksOverTrustedHttps() {
    EsChunks es =
        chunks(new ElasticsearchAccess("pmart-embedding", READER_PASSWORD, "es-search"), bundles);
    assertThat(es.activeDocuments(Scope.OPERATOR))
        .get()
        .extracting(m -> m.keySet())
        .asString()
        .contains("operator/sec.md");
    assertThat(es.active(Scope.OPERATOR, "operator/sec.md")).hasSize(1);
  }

  @Test
  void wrongPasswordIsAnErrorNotAnEmptyIndex() {
    EsChunks es = chunks(new ElasticsearchAccess("pmart-embedding", "wrong", "es-search"), bundles);
    assertThatThrownBy(() -> es.activeDocuments(Scope.OPERATOR)).hasMessageContaining("401");
    assertThatThrownBy(() -> es.active(Scope.OPERATOR, "operator/sec.md"))
        .hasMessageContaining("401");
  }

  @Test
  void untrustedCertificateFailsToConnect() {
    // 묶음 없이(JDK 기본 신뢰) — ES 의 자체 CA 를 믿지 않으니 연결 단계에서 실패해야 한다
    EsChunks es = chunks(new ElasticsearchAccess("pmart-embedding", READER_PASSWORD, null), null);
    assertThatThrownBy(() -> es.activeDocuments(Scope.OPERATOR))
        .isInstanceOf(org.springframework.web.client.ResourceAccessException.class);
  }

  @Test
  void readerCannotWriteAndAnalyzeNeedsItsOwnPrivilege() throws Exception {
    assertThat(
            call(
                "pmart-embedding",
                READER_PASSWORD,
                "PUT",
                "/rag-operator/_doc/x1",
                "{\"chunkId\":\"x1\",\"status\":\"ACTIVE\"}"))
        .isEqualTo(403);
    // 질문 형태소 분석(_analyze, rag-query 가 쓴다) — 읽기 역할만으로는 403, rag-query 역할(분석 동작 추가)은 200
    String analyze = "{\"analyzer\":\"rag_nori\",\"text\":\"로그인 유지\"}";
    assertThat(call("pmart-embedding", READER_PASSWORD, "POST", "/rag-operator/_analyze", analyze))
        .isEqualTo(403);
    assertThat(call("pmart-rag-query", QUERY_PASSWORD, "POST", "/rag-operator/_analyze", analyze))
        .isEqualTo(200);
    assertThat(
            call(
                "pmart-rag-query",
                QUERY_PASSWORD,
                "PUT",
                "/rag-operator/_doc/x2",
                "{\"chunkId\":\"x2\",\"status\":\"ACTIVE\"}"))
        .isEqualTo(403);
    // 인증 없이는 401
    HttpRequest anon =
        HttpRequest.newBuilder(URI.create(url + "/rag-operator/_search")).GET().build();
    assertThat(trusting().send(anon, HttpResponse.BodyHandlers.discarding()).statusCode())
        .isEqualTo(401);
  }
}
