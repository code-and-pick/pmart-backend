package com.pmart.hybridquery;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * hybrid-query-service(2026-12-01 이름 바꿈, 전: rag-query-service) — 새 RAG 질문 검색(ADR-0099). 책임은
 * services/rag-query-service/CLAUDE.md.
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class HybridQueryServiceApplication {
  public static void main(String[] args) {
    SpringApplication.run(HybridQueryServiceApplication.class, args);
  }
}
