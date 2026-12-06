package com.back.nbe1214finalhot6.domain.payment.scheduler;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.back.nbe1214finalhot6.domain.payment.service.PaymentStaleCleanupService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class PaymentStaleCleanupSchedulerTest {

  @Test
  @DisplayName("예약 실행은 멈춘 결제 정리를 한 번 부른다")
  void 정리를_한_번_부른다() {
    PaymentStaleCleanupService cleanupService = mock(PaymentStaleCleanupService.class);

    new PaymentStaleCleanupScheduler(cleanupService).run();

    verify(cleanupService).cleanup();
  }
}
