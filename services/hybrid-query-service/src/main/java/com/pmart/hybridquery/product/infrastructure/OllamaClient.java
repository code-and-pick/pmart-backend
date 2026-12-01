// 상품 검색 ES First(ADR-0104 초안, 2026-11-30): search-service infrastructure/OllamaClient 를 옮겨 온 사본 —
// 패키지만 바꿈. 전환 뒤 search-service 쪽은 정리한다.
package com.pmart.hybridquery.product.infrastructure;

import com.pmart.hybridquery.product.application.SemanticProperties;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * RAG 묶음 ollama 호출(ADR-0088) — 임베딩 {@code POST /api/embed}·꼬리표 생성 {@code POST /api/generate}(JSON,
 * 생각 끔). 공용 RestClient.Builder 를 쓰지 않는다(사용자 토큰이 밖으로 나가지 않게). 상품 글·검색어는 로그에 남기지 않는다.
 */
@Component
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(
    name = "pmart.rag-query.products.enabled",
    havingValue = "true")
public class OllamaClient {

  private final SemanticProperties props;
  private final ObjectMapper mapper;

  public OllamaClient(SemanticProperties props, ObjectMapper mapper) {
    this.props = props;
    this.mapper = mapper;
  }

  private RestClient client(Duration timeout) {
    var factory =
        new JdkClientHttpRequestFactory(
            HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(1))
                .build());
    factory.setReadTimeout(timeout);
    return RestClient.builder()
        .requestFactory(factory)
        .baseUrl(props.ollamaBaseUrl().replaceAll("/+$", ""))
        .build();
  }

  /** 글 여러 개 → 벡터. 실패는 예외(호출자가 키워드만으로·다음 주기로). */
  public List<float[]> embed(List<String> inputs, Duration timeout) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("model", props.embeddingModel());
    body.put("input", inputs);
    // 같은 임베딩 모델을 쓰는 다른 서비스(RAG)와 같은 실행 설정으로 — 다르면 ollama 가 모델을 다시 불러와 검색어 임베딩 상한(1.5초)을 넘는다
    Map<String, Object> options = new LinkedHashMap<>();
    if (props.embeddingNumGpu() != null) {
      options.put("num_gpu", props.embeddingNumGpu());
    }
    if (props.embeddingNumCtx() != null) {
      options.put("num_ctx", props.embeddingNumCtx());
    }
    if (!options.isEmpty()) {
      body.put("options", options);
    }
    if (props.keepAlive() != null) {
      body.put("keep_alive", props.keepAlive());
    }
    String raw =
        client(timeout)
            .post()
            .uri("/api/embed")
            .contentType(MediaType.APPLICATION_JSON)
            .body(mapper.writeValueAsString(body))
            .retrieve()
            .body(String.class);
    JsonNode e = mapper.readTree(raw == null ? "{}" : raw).path("embeddings");
    if (!e.isArray() || e.size() != inputs.size()) {
      throw new IllegalStateException("ollama 임베딩 응답 개수가 요청과 다름");
    }
    List<float[]> out = new ArrayList<>();
    for (JsonNode v : e) {
      float[] f = new float[v.size()];
      for (int i = 0; i < f.length; i++) {
        f[i] = (float) v.get(i).asDouble();
      }
      out.add(f);
    }
    return out;
  }

  /** 프롬프트 → 모델 응답 글({"tags": [...]} 모양 강제, 온도 0, 생각 끔). 실패는 예외. */
  public @Nullable String generateJson(String prompt, Duration timeout) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("model", props.tagModel());
    body.put("prompt", prompt);
    body.put("stream", false);
    // 응답 모양을 tags 배열 하나로 묶는다(2026-11-26 LAN — "json" 만 주면 입력 칸을 되풀이하거나 같은 말을 반복하다
    // ollama 가 500 "token repeat limit reached" 로 끊었다, 504 중 58건). 반복 벌점·길이 상한도 같은 이유.
    body.put(
        "format",
        Map.of(
            "type",
            "object",
            "properties",
            Map.of(
                "tags", Map.of("type", "array", "items", Map.of("type", "string"), "maxItems", 12)),
            "required",
            java.util.List.of("tags")));
    body.put("think", false);
    body.put("options", Map.of("temperature", 0, "repeat_penalty", 1.1, "num_predict", 200));
    if (props.keepAlive() != null) {
      body.put("keep_alive", props.keepAlive());
    }
    String raw =
        client(timeout)
            .post()
            .uri("/api/generate")
            .contentType(MediaType.APPLICATION_JSON)
            .body(mapper.writeValueAsString(body))
            .retrieve()
            .body(String.class);
    JsonNode r = mapper.readTree(raw == null ? "{}" : raw).path("response");
    return r.isString() ? r.asString() : null;
  }
}
