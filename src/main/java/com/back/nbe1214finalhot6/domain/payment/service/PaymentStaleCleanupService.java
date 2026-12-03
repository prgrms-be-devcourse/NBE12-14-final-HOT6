package com.back.nbe1214finalhot6.domain.payment.service;

import com.back.nbe1214finalhot6.domain.payment.entity.PaymentStatus;
import com.back.nbe1214finalhot6.domain.payment.repository.PaymentRepository;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

/**
 * 멈춘 PROCESSING 정리. 서버가 T1 직후 죽거나 T2·T3 가 모두 실패해 영원히 PROCESSING 으로 남은 결제를 FAILED(PAY-004)로 바꾼다.
 *
 * <p>T2 는 원자적이라 PROCESSING 으로 남았다면 돈이 움직이지 않았다(QR 도 WAITING 그대로). 그래서 FAILED 로 바꿔도 안전하고, 이용자는 같은
 * 멱등키로 FAILED 결과를 돌려받은 뒤 새 멱등키로 다시 결제하면 된다.
 *
 * <ul>
 *   <li>기준: 접수(requestedAt)가 {@code payment.stale-cleanup.threshold-seconds}(기본 60초)보다 오래된 건. T2 의 상한(3초)과
 *       커넥션 대기를 충분히 지난 뒤라 정상 처리 중인 건을 건드리지 않는다
 *   <li>한 번에 {@code payment.stale-cleanup.batch-size}(기본 100)건까지, 오래된 것부터. 더 있으면 다음 주기에 이어서 한다
 *   <li>한 건씩 별도 트랜잭션: 한 건이 락에 막혀 실패해도 나머지는 계속하고, 막힌 건은 다음 주기에 다시 본다
 * </ul>
 *
 * <p>호출은 {@link com.back.nbe1214finalhot6.domain.payment.scheduler.PaymentStaleCleanupScheduler} 가 주기적으로 한다. 서버가 여러 대여도
 * 행 락 + 상태 재확인 때문에 같은 건을 두 번 바꾸지 않는다.
 */
@Slf4j
@Service
public class PaymentStaleCleanupService {

  private final PaymentRepository paymentRepository;
  private final PaymentFailureService paymentFailureService;
  private final Clock clock;
  private final long thresholdSeconds;
  private final int batchSize;

  public PaymentStaleCleanupService(
      PaymentRepository paymentRepository,
      PaymentFailureService paymentFailureService,
      Clock clock,
      @Value("${payment.stale-cleanup.threshold-seconds:60}") long thresholdSeconds,
      @Value("${payment.stale-cleanup.batch-size:100}") int batchSize) {
    this.paymentRepository = paymentRepository;
    this.paymentFailureService = paymentFailureService;
    this.clock = clock;
    this.thresholdSeconds = thresholdSeconds;
    this.batchSize = batchSize;
  }

  /** 이번 주기에 FAILED 로 바꾼 건수를 돌려준다. */
  public int cleanup() {
    LocalDateTime cutoff = LocalDateTime.now(clock).minusSeconds(thresholdSeconds);
    List<Long> ids =
        paymentRepository.findIdsByStatusAndRequestedAtBefore(
            PaymentStatus.PROCESSING, cutoff, PageRequest.of(0, batchSize));

    int failed = 0;
    for (Long id : ids) {
      try {
        if (paymentFailureService.failStale(id, cutoff)) {
          failed++;
          log.warn("멈춘 PROCESSING 결제를 FAILED(PAY-004)로 정리 paymentId={}", id);
        }
      } catch (RuntimeException e) {
        // 락 대기 상한 초과 등. 이 건은 건너뛰고(PROCESSING 그대로) 다음 주기에 다시 본다
        log.warn("멈춘 PROCESSING 정리 건너뜀 paymentId={} reason={}", id, e.toString());
      }
    }
    if (!ids.isEmpty()) {
      log.info(
          "멈춘 PROCESSING 정리 대상 {}건 중 {}건 FAILED 처리 (기준 {}초 이상)", ids.size(), failed, thresholdSeconds);
    }
    return failed;
  }
}
