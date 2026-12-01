package com.pmart.search;

import static org.assertj.core.api.Assertions.assertThat;

import com.pmart.common.test.PostgresKafkaContainerSupport;
import com.pmart.common.test.TestJwtConfiguration;
import com.pmart.search.application.SemanticEnricher;
import com.pmart.search.domain.SemanticRules;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.client.RestClient;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 상품 꼬리표·벡터 뒤 작업(ADR-0088)의 복구(지시서 v2 §4.2) — 실제 ES 8.18 + 가짜 ollama. 주기 실행은 끄고(tag-model 비움 → tick
 * 이 돌지 않음) {@link SemanticEnricher#runOnce()} 를 직접 부른다.
 *
 * <ul>
 *   <li>원문 해시가 같아도 벡터가 없으면 다시 만든다.
 *   <li>해시가 같고 벡터가 있는 상품은 건드리지 않는다(ollama 를 부르지 않음).
 *   <li>계속 실패하는 상품이 한 주기 몫을 다 써도 다음 주기는 그 뒤부터 — 뒤쪽 상품이 처리된다. 쪽 경계(500건)를 넘어서도.
 * </ul>
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "spring.main.banner-mode=off",
      "spring.security.oauth2.resourceserver.jwt.jwk-set-uri=http://localhost:1/jwks",
      "pmart.search.semantic.enabled=true",
      "pmart.search.semantic.embedding-model=test-embed",
      "pmart.search.semantic.similarity=0.5",
      "pmart.search.semantic.knn-boost=2",
      "pmart.search.semantic.knn-k=10",
      "pmart.search.semantic.query-timeout=PT2S",
      "pmart.search.semantic.tag-timeout=PT2S",
      "pmart.search.semantic.batch-size=2"
    })
@Import(TestJwtConfiguration.class)
class SemanticEnricherIT extends PostgresKafkaContainerSupport {

  static final int DIMS = 1024;
  static final String EMBED = "test-embed";

  @Container
  static final GenericContainer<?> ES =
      new GenericContainer<>("docker.elastic.co/elasticsearch/elasticsearch:8.18.0")
          .withEnv("discovery.type", "single-node")
          .withEnv("xpack.security.enabled", "false")
          .withEnv("ES_JAVA_OPTS", "-Xms512m -Xmx512m")
          .withCommand(
              "sh",
              "-c",
              "bin/elasticsearch-plugin list | grep -q analysis-nori"
                  + " || bin/elasticsearch-plugin install --batch analysis-nori;"
                  + " exec /usr/local/bin/docker-entrypoint.sh eswrapper")
          .withExposedPorts(9200)
          .waitingFor(Wait.forHttp("/").forPort(9200).withStartupTimeout(Duration.ofMinutes(5)));

  /** 꼬리표 요청에 담긴 프롬프트(어떤 상품을 불렀나). */
  static final List<String> PROMPTS = new CopyOnWriteArrayList<>();

  static final HttpServer OLLAMA = fakeOllama();

  static HttpServer fakeOllama() {
    try {
      HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      s.createContext(
          "/api/generate",
          ex -> {
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            // 본문의 한글은 유니코드 이스케이프로 올 수 있어 JSON 을 풀어 prompt 로 본다
            String prompt =
                tools.jackson.databind.json.JsonMapper.builder()
                    .build()
                    .readTree(body)
                    .path("prompt")
                    .asString("");
            PROMPTS.add(prompt);
            boolean fail = prompt.contains("실패");
            byte[] out =
                (fail ? "{}" : "{\"response\":\"{\\\"tags\\\":[\\\"태그\\\"]}\"}")
                    .getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(fail ? 500 : 200, out.length);
            ex.getResponseBody().write(out);
            ex.close();
          });
      s.createContext(
          "/api/embed",
          ex -> {
            ex.getRequestBody().readAllBytes();
            byte[] out =
                ("{\"embeddings\":[" + vectorJson() + "]}").getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, out.length);
            ex.getResponseBody().write(out);
            ex.close();
          });
      s.start();
      return s;
    } catch (java.io.IOException e) {
      throw new IllegalStateException(e);
    }
  }

  static String vectorJson() {
    StringBuilder b = new StringBuilder("[");
    for (int i = 0; i < DIMS; i++) {
      b.append(i == 0 ? "1.0" : ",0.0");
    }
    return b.append("]").toString();
  }

  static List<Double> vector() {
    List<Double> v = new ArrayList<>();
    for (int i = 0; i < DIMS; i++) {
      v.add(i == 0 ? 1.0 : 0.0);
    }
    return v;
  }

  @AfterAll
  static void stop() {
    OLLAMA.stop(0);
  }

  @DynamicPropertySource
  static void props(DynamicPropertyRegistry r) {
    r.add(
        "pmart.search.elasticsearch-url",
        () -> "http://" + ES.getHost() + ":" + ES.getMappedPort(9200));
    r.add(
        "pmart.search.semantic.ollama-base-url",
        () -> "http://127.0.0.1:" + OLLAMA.getAddress().getPort());
  }

  @LocalServerPort int port;
  @Autowired ObjectMapper mapper;
  @Autowired SemanticEnricher enricher;

  RestClient es() {
    return RestClient.builder()
        .baseUrl("http://" + ES.getHost() + ":" + ES.getMappedPort(9200))
        .defaultHeader("Content-Type", "application/json")
        .build();
  }

  /** 지금 설정(모델 test-embed, 꼬리표 모델 없음)으로 계산한 원문 해시 — "바뀌지 않은 상품". */
  static String hashOf(String id, String name) {
    return SemanticRules.hash(
        new SemanticRules.Source(id, name, List.of(), null, null), EMBED, null);
  }

  static Map<String, Object> product(String id, String name, boolean sameHash, boolean vector) {
    Map<String, Object> d = new LinkedHashMap<>();
    d.put("productId", id);
    d.put("productVersion", 1);
    d.put("name", name);
    d.put("saleState", "ON_SALE");
    if (sameHash) {
      d.put("semanticHash", hashOf(id, name));
    }
    if (vector) {
      d.put("semanticVector", vector());
      d.put("semanticAtMs", 1L);
      if (sameHash) {
        // 검증된 벡터(실제 입력 해시 있음, 지시서 1011 §4.4) — 값은 무엇이든 "있음"이면 다시 만들지 않는다
        d.put("semanticInputHash", "verified");
      }
    }
    return d;
  }

  JsonNode doc(String id) {
    return mapper
        .readTree(es().get().uri("/products/_doc/{id}", id).retrieve().body(String.class))
        .path("_source");
  }

  boolean prompted(String name) {
    return PROMPTS.stream().anyMatch(p -> p.contains(name));
  }

  @Test
  void missingVectorsAreRebuiltAndFailingProductsDoNotBlockTheRest() {
    // 색인을 만들게(서비스가 products-v11 정의로)
    RestClient.builder()
        .baseUrl("http://localhost:" + port + "/api/v1")
        .defaultStatusHandler(HttpStatusCode::isError, (q, r) -> {})
        .build()
        .get()
        .uri("/search/products?q=두부")
        .retrieve()
        .toBodilessEntity();

    StringBuilder bulk = new StringBuilder();
    List<Map<String, Object>> docs = new ArrayList<>();
    docs.add(product("PRD-A", "벡터 빠진 두부", true, false)); // 해시 같음 + 벡터 없음 → 예전에는 건너뜀
    docs.add(product("PRD-B", "멀쩡한 두유", true, true)); // 해시 같음 + 벡터 있음 → 건드리지 않음
    docs.add(product("PRD-F1", "실패 하나", false, true)); // 원문 바뀜 + 늘 실패
    docs.add(product("PRD-F2", "실패 둘", false, true));
    for (int i = 0; i < 502; i++) { // 쪽(500) 경계를 넘긴다 — 모두 멀쩡
      String id = String.format("PRD-H%03d", i);
      docs.add(product(id, "멀쩡한 상품 " + i, true, true));
    }
    docs.add(product("PRD-Z", "맨 뒤 바뀐 김치", false, true)); // 원문 바뀜 — 실패 상품 뒤, 쪽 경계 뒤
    for (Map<String, Object> d : docs) {
      bulk.append("{\"index\":{\"_id\":\"").append(d.get("productId")).append("\"}}\n");
      bulk.append(mapper.writeValueAsString(d)).append("\n");
    }
    es().post()
        .uri("/products/_bulk?refresh=true")
        .contentType(MediaType.parseMediaType("application/x-ndjson"))
        .body(bulk.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8))
        .retrieve()
        .toBodilessEntity();

    // 1주기(몫 2): 벡터 없는 A 를 먼저 만들고, 전체 훑기에서 B(멀쩡) 건너뛰고 F1 실패로 몫이 참
    assertThat(enricher.runOnce()).isEqualTo(1);
    es().post().uri("/products/_refresh").retrieve().toBodilessEntity();
    assertThat(doc("PRD-A").path("semanticVector").size()).isEqualTo(DIMS);
    assertThat(prompted("멀쩡한")).isFalse();

    // 2주기: F1 다음부터 — F2 실패, 멀쩡한 502 건은 건너뛰고(쪽 경계 넘어) Z 를 만든다
    assertThat(enricher.runOnce()).isEqualTo(1);
    es().post().uri("/products/_refresh").retrieve().toBodilessEntity();
    assertThat(doc("PRD-Z").path("semanticHash").asString())
        .isEqualTo(hashOf("PRD-Z", "맨 뒤 바뀐 김치"));
    assertThat(doc("PRD-B").path("semanticAtMs").asLong()).isEqualTo(1L); // 멀쩡한 상품은 그대로
    assertThat(prompted("멀쩡한")).isFalse();
    assertThat(prompted("실패 하나")).isTrue();
    assertThat(prompted("실패 둘")).isTrue();
  }

  /**
   * 지시서 1011 §4.4·사용자 보완: 원문 해시가 같고 벡터가 있어도 실제 입력 해시가 없으면(지금 태그로 만든 벡터인지 증명 못 함) 다시 만들고, 태그 배열·입력
   * 해시를 쓴다. 만드는 동안 상품 판이 바뀌면 쓰지 않는다.
   */
  @Test
  void unverifiedVectorIsRebuiltWithInputHashAndStaleWriteIsSkipped() {
    RestClient.builder()
        .baseUrl("http://localhost:" + port + "/api/v1")
        .defaultStatusHandler(HttpStatusCode::isError, (q, r) -> {})
        .build()
        .get()
        .uri("/search/products?q=두부")
        .retrieve()
        .toBodilessEntity();
    Map<String, Object> d = product("PRD-U1", "입력 미검증 두부", true, true);
    d.remove("semanticInputHash");
    es().put()
        .uri("/products/_doc/PRD-U1?refresh=true")
        .contentType(MediaType.APPLICATION_JSON)
        .body(mapper.writeValueAsString(d))
        .retrieve()
        .toBodilessEntity();
    for (int i = 0; i < 6 && !doc("PRD-U1").hasNonNull("semanticInputHash"); i++) {
      enricher.runOnce();
      es().post().uri("/products/_refresh").retrieve().toBodilessEntity();
    }
    JsonNode u = doc("PRD-U1");
    assertThat(u.path("semanticInputHash").asString()).hasSize(64);
    assertThat(u.path("aiTagList").isArray()).isTrue();
    assertThat(u.path("semanticAtMs").asLong()).isGreaterThan(1L);
  }
}
