package com.pmart.search.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 운영 대조 도구(deploy/lan/checks/product_audit.py)의 semantic_hash 가 이 서비스의 {@link SemanticRules#hash} 와
 * 같은지 (2026-12-01 지시서 §3-10). 한글·탭·줄바꿈·줄 바꿈 안 되는 공백·전각 공백·400 UTF-16 경계의 이모지(서로게이트 쌍)를 포함한다. 사례는
 * Python 이 만든 값(parity/semantic-hash-cases.json) — 어긋나면 대조 도구가 멀쩡한 벡터를 VECTOR_STALE 로 잘못 센다.
 */
class SemanticHashParityTest {

  @Test
  void pythonAuditHashMatchesJava() throws Exception {
    JsonNode root;
    try (InputStream in = getClass().getResourceAsStream("/parity/semantic-hash-cases.json")) {
      root = JsonMapper.builder().build().readTree(in);
    }
    List<String> bad = new ArrayList<>();
    for (JsonNode c : root.path("cases")) {
      List<String> path = new ArrayList<>();
      c.path("categoryPath").forEach(x -> path.add(x.asString()));
      String desc = c.path("description").isNull() ? null : c.path("description").asString();
      String java =
          SemanticRules.hash(
              new SemanticRules.Source("P", c.path("name").asString(), path, desc, null),
              c.path("embeddingModel").asString(),
              c.path("tagModel").asString());
      if (!java.equals(c.path("pythonHash").asString())) {
        bad.add(c.path("id").asString());
      }
    }
    assertThat(root.path("cases").size()).isGreaterThanOrEqualTo(9);
    assertThat(bad).as("Python 대조 도구와 해시가 다른 사례").isEmpty();
  }
}
