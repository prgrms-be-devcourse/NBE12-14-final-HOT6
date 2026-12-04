package com.back.nbe1214finalhot6.domain.cashback.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** 적립 상태 스트림의 연결 정리와 실패 경로. 스프링 없이 서비스를 직접 만든다. */
class CashbackStatusStreamUnitTest {

  private final CashbackBudgetService budgetService = mock(CashbackBudgetService.class);
  private final Clock clock =
      Clock.fixed(Instant.parse("2026-11-18T00:00:00Z"), ZoneId.of("Asia/Seoul"));
  private final CashbackStatusStreamService service =
      new CashbackStatusStreamService(budgetService, clock);

  /** 스프링이 붙이는 콜백을 붙잡아 직접 부를 수 있게 한 연결. */
  private static class CapturingEmitter extends SseEmitter {
    Runnable completion;
    java.util.function.Consumer<Throwable> error;

    @Override
    public synchronized void onCompletion(Runnable callback) {
      this.completion = callback;
    }

    @Override
    public synchronized void onError(java.util.function.Consumer<Throwable> callback) {
      this.error = callback;
    }
  }

  @AfterEach
  void tearDown() {
    service.close();
  }

  // 목적: 연결이 끝나거나 오류가 나면 목록에서 빠지는지 확인한다.
  @Test
  @DisplayName("연결이 끝나거나 오류가 나면 구독자에서 빠진다")
  void completionAndError_removeEmitter() {
    CapturingEmitter completed = new CapturingEmitter();
    CapturingEmitter failed = new CapturingEmitter();
    service.register(completed);
    service.register(failed);
    assertThat(service.subscriberCount()).isEqualTo(2);

    completed.completion.run();
    failed.error.accept(new IllegalStateException("boom"));

    assertThat(service.subscriberCount()).isZero();
  }

  // 목적: 서버를 끈 뒤 들어온 전송 요청은 예외 없이 버려지는지 확인한다.
  @Test
  @DisplayName("전송 스레드가 닫힌 뒤의 전송 요청은 조용히 버린다")
  void submitAfterClose_isIgnored() {
    service.close();

    service.heartbeat();

    assertThat(service.subscriberCount()).isZero();
  }

  // 목적: 상태를 읽지 못하면 전송을 건너뛰고 연결은 유지하는지 확인한다.
  @Test
  @DisplayName("상태를 읽지 못해도 연결은 유지하고 다음 전송을 기다린다")
  void statusReadFailure_keepsEmitter() {
    given(budgetService.isPaused(anyInt(), anyInt())).willThrow(new IllegalStateException("db down"));
    service.register(new SseEmitter());

    verify(budgetService, timeout(5000)).isPaused(2026, 11);
    assertThat(service.subscriberCount()).isEqualTo(1);
  }
}
