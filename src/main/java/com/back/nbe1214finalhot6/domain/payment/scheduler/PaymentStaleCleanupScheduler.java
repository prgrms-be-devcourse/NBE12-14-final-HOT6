package com.back.nbe1214finalhot6.domain.payment.scheduler;

import com.back.nbe1214finalhot6.domain.payment.service.PaymentStaleCleanupService;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 멈춘 PROCESSING 결제를 주기적으로 FAILED 로 정리한다. 기본은 30초마다({@code payment.stale-cleanup.cron}).
 *
 * <p>cron 을 {@code -} 로 두면 돌지 않는다. 테스트에서는 이렇게 꺼 두고 {@link PaymentStaleCleanupService#cleanup()} 을 직접 호출한다.
 */
@Component
@RequiredArgsConstructor
public class PaymentStaleCleanupScheduler {

  private final PaymentStaleCleanupService cleanupService;

  @Scheduled(cron = "${payment.stale-cleanup.cron:0/30 * * * * *}", zone = "Asia/Seoul")
  public void run() {
    cleanupService.cleanup();
  }
}
