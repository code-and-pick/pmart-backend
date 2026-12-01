package com.pmart.hybridquery.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import com.pmart.hybridquery.application.RagQueryProperties;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import tools.jackson.databind.json.JsonMapper;

/** 답 생성 동시 처리 상한(2026-12-01 사용자 "올라마 추천대로 해줘") — 자리가 없으면 기다리지 않고 근거만(빈 답). */
class OllamaAnswerLimitTest {

  @Test
  void secondCallDoesNotWaitWhenSlotIsTaken() throws Exception {
    CountDownLatch inside = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/api/chat",
        ex -> {
          inside.countDown();
          try {
            release.await(10, TimeUnit.SECONDS);
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
          }
          byte[] b =
              "{\"message\":{\"content\":\"{\\\"grounded\\\":false}\"}}"
                  .getBytes(StandardCharsets.UTF_8);
          ex.sendResponseHeaders(200, b.length);
          ex.getResponseBody().write(b);
          ex.close();
        });
    server.setExecutor(java.util.concurrent.Executors.newCachedThreadPool());
    server.start();
    try {
      var gen =
          new RagQueryProperties.Generation(
              true,
              "http://127.0.0.1:" + server.getAddress().getPort(),
              "m",
              0.2,
              0,
              null,
              Duration.ofSeconds(10),
              false,
              false,
              1);
      var props =
          new RagQueryProperties(
              "http://x",
              "http://x",
              0,
              10,
              0.7,
              0.1,
              3,
              0.5,
              60,
              Duration.ofSeconds(5),
              gen,
              null);
      OllamaAnswer answer =
          new OllamaAnswer(
              props,
              JsonMapper.builder().build(),
              new StaticListableBeanFactory()
                  .getBeanProvider(io.micrometer.core.instrument.MeterRegistry.class));
      CompletableFuture<?> first =
          CompletableFuture.supplyAsync(() -> answer.answer("질문", List.of("근거"), false));
      assertThat(inside.await(5, TimeUnit.SECONDS)).isTrue(); // 첫 호출이 자리를 잡고 기다리는 중
      long t0 = System.nanoTime();
      assertThat(answer.answer("질문", List.of("근거"), false)).isEmpty();
      assertThat(Duration.ofNanos(System.nanoTime() - t0)).isLessThan(Duration.ofSeconds(1));
      release.countDown();
      first.get(10, TimeUnit.SECONDS);
      // 자리가 돌아오면 다시 부를 수 있다(서버까지 간다 — 이번엔 바로 답)
      inside.await();
      assertThat(answer.answer("질문", List.of("근거"), false))
          .isEmpty(); // grounded=false 라 빈 답이지만 호출은 간다
    } finally {
      server.stop(0);
    }
  }
}
