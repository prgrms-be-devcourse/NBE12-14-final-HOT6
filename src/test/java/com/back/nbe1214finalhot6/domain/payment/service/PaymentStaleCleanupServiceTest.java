package com.back.nbe1214finalhot6.domain.payment.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

import com.back.nbe1214finalhot6.common.exception.BusinessException;
import com.back.nbe1214finalhot6.common.response.CommonErrorCode;
import com.back.nbe1214finalhot6.domain.payment.PaymentTestFixture;
import com.back.nbe1214finalhot6.domain.payment.dto.PaymentRequest;
import com.back.nbe1214finalhot6.domain.payment.dto.PaymentResponse;
import com.back.nbe1214finalhot6.domain.payment.entity.PaymentStatus;
import com.back.nbe1214finalhot6.domain.payment.exception.PaymentErrorCode;
import com.back.nbe1214finalhot6.domain.payment.repository.PaymentRepository;
import com.back.nbe1214finalhot6.domain.qr.service.QrService;
import com.back.nbe1214finalhot6.support.IntegrationTest;
import com.back.nbe1214finalhot6.support.MutableClock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 멈춘 PROCESSING 정리 검증. 기준 60초(기본값), 한 번에 2건(이 테스트에서만 batch-size 를 2 로 줄인다).
 *
 * <p>"멈춘 PROCESSING" 은 T1 만 실행하고(claim) 시계를 옮겨 만든다. 클래스에 @Transactional 을 붙이지 않는다(정리 서비스가 한 건씩 커밋하는 것을 실제로
 * 확인해야 하므로).
 */
@IntegrationTest
@Import(PaymentTestFixture.class)
@TestPropertySource(properties = "payment.stale-cleanup.batch-size=2")
class PaymentStaleCleanupServiceTest {

  @Autowired PaymentStaleCleanupService cleanupService;
  @Autowired PaymentIdempotencyService paymentIdempotencyService; // T1
  @Autowired PaymentTxService paymentTxService; // T2
  @Autowired PaymentFacade paymentFacade;
  @Autowired PaymentFailureService paymentFailureService; // 정리 직전의 재확인(failStale)
  @Autowired PaymentRepository paymentRepository;
  @Autowired PaymentTestFixture fixture;
  @Autowired MutableClock clock;
  @Autowired JdbcTemplate jdbc;
  @Autowired PlatformTransactionManager transactionManager;

  @MockitoBean QrService qrService;

  private PaymentRequest request;

  private void prepare() {
    Long merchantId = fixture.saveMerchant();
    Long walletId = fixture.saveWallet(10_000L, 0L);
    String qrToken = fixture.stubQr(qrService, merchantId, 10_000L);
    request = new PaymentRequest(walletId, qrToken, 0L);
  }

  /** T1 만 실행해 PROCESSING 으로 남긴 결제 id. */
  private Long stuck(String key) {
    return paymentIdempotencyService.claim(key, request).paymentId();
  }

  private String status(Long paymentId) {
    return jdbc.queryForObject("select status from payment where id = ?", String.class, paymentId);
  }

  private String failureCode(Long paymentId) {
    return jdbc.queryForObject(
        "select failure_code from payment where id = ?", String.class, paymentId);
  }

  private long balance() {
    return jdbc.queryForObject(
        "select balance from wallet where id = ?", Long.class, request.walletId());
  }

  @Test
  @DisplayName("60초 넘게 PROCESSING 인 결제는 FAILED(PAY-004)로 정리되고, 돈은 그대로다")
  void 오래된_PROCESSING은_FAILED로_정리된다() {
    prepare();
    Long id = stuck(UUID.randomUUID().toString());

    clock.advance(Duration.ofSeconds(61));
    int cleaned = cleanupService.cleanup();

    assertThat(cleaned).isEqualTo(1);
    assertThat(status(id)).isEqualTo("FAILED");
    assertThat(failureCode(id)).isEqualTo(PaymentErrorCode.PAYMENT_TIMEOUT.getCode());
    assertThat(balance()).isEqualTo(10_000L); // T2 가 한 번도 돌지 않았으니 돈은 움직이지 않았다
  }

  @Test
  @DisplayName("기준(60초)이 안 된 PROCESSING 은 건드리지 않는다")
  void 기준이_안_된_PROCESSING은_그대로다() {
    prepare();
    Long id = stuck(UUID.randomUUID().toString());

    clock.advance(Duration.ofSeconds(59));

    assertThat(cleanupService.cleanup()).isZero();
    assertThat(status(id)).isEqualTo("PROCESSING");
  }

  @Test
  @DisplayName("이미 완료된 결제는 오래돼도 건드리지 않는다")
  void 완료된_결제는_그대로다() {
    prepare();
    Long id = stuck(UUID.randomUUID().toString());
    paymentTxService.tx(id); // T2 까지 끝내 COMPLETED

    clock.advance(Duration.ofHours(1));

    assertThat(cleanupService.cleanup()).isZero();
    assertThat(status(id)).isEqualTo("COMPLETED");
    assertThat(balance()).isZero();
  }

  @Test
  @DisplayName("한 번에 batch-size(2)건만, 오래된 것부터 정리하고 나머지는 다음 주기에 한다")
  void 한_번에_batch_size_만큼_오래된_것부터() {
    prepare();
    Long first = stuck(UUID.randomUUID().toString());
    clock.advance(Duration.ofSeconds(1));
    Long second = stuck(UUID.randomUUID().toString());
    clock.advance(Duration.ofSeconds(1));
    Long third = stuck(UUID.randomUUID().toString());

    clock.advance(Duration.ofMinutes(5));

    assertThat(cleanupService.cleanup()).isEqualTo(2);
    assertThat(status(first)).isEqualTo("FAILED");
    assertThat(status(second)).isEqualTo("FAILED");
    assertThat(status(third)).isEqualTo("PROCESSING");

    assertThat(cleanupService.cleanup()).isEqualTo(1); // 다음 주기
    assertThat(status(third)).isEqualTo("FAILED");
    assertThat(cleanupService.cleanup()).isZero(); // 더 할 일이 없다
  }

  @Test
  @DisplayName("정리된 뒤 늦게 도착한 T2 는 결제하지 않는다(COM-004)")
  void 정리된_뒤_늦은_T2는_결제하지_않는다() {
    prepare();
    Long id = stuck(UUID.randomUUID().toString());
    clock.advance(Duration.ofSeconds(61));
    cleanupService.cleanup();

    assertThatThrownBy(() -> paymentTxService.tx(id))
        .isInstanceOfSatisfying(
            BusinessException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(CommonErrorCode.IDEMPOTENCY_IN_PROGRESS));

    assertThat(status(id)).isEqualTo("FAILED");
    assertThat(balance()).isEqualTo(10_000L);
  }

  @Test
  @DisplayName("정리된 뒤 같은 멱등키로 다시 보내면 저장된 FAILED(PAY-004)를 돌려주고, 새 멱등키로는 결제된다")
  void 정리된_뒤_같은_키는_FAILED_새_키는_결제() {
    prepare();
    String key = UUID.randomUUID().toString();
    stuck(key);
    clock.advance(Duration.ofSeconds(61));
    cleanupService.cleanup();

    PaymentResponse again = paymentFacade.pay(key, request);
    assertThat(again.status()).isEqualTo(PaymentStatus.FAILED);
    assertThat(again.failureCode()).isEqualTo(PaymentErrorCode.PAYMENT_TIMEOUT.getCode());
    assertThat(balance()).isEqualTo(10_000L);

    PaymentResponse retried = paymentFacade.pay(UUID.randomUUID().toString(), request);
    assertThat(retried.status()).isEqualTo(PaymentStatus.COMPLETED);
    assertThat(balance()).isZero();
  }

  @Test
  @DisplayName("다른 트랜잭션이 결제 행을 쥐고 있으면 이번엔 건너뛰고(PROCESSING 유지), 풀리면 다음 주기에 정리한다")
  void 행을_쥐고_있으면_건너뛰고_다음_주기에_정리한다() throws Exception {
    prepare();
    Long id = stuck(UUID.randomUUID().toString());
    clock.advance(Duration.ofSeconds(61));

    CountDownLatch locked = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    Thread holder =
        new Thread(
            () ->
                new TransactionTemplate(transactionManager)
                    .executeWithoutResult(
                        status -> {
                          jdbc.queryForObject(
                              "select id from payment where id = ? for update", Long.class, id);
                          locked.countDown();
                          try {
                            release.await(30, TimeUnit.SECONDS);
                          } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                          }
                        }));
    holder.start();
    assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();

    long startNanos = System.nanoTime();
    int whileHeld;
    try {
      whileHeld = cleanupService.cleanup();
    } finally {
      release.countDown();
      holder.join(10_000);
    }
    long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);

    assertThat(whileHeld).isZero(); // 락 대기 상한(2초)에서 끊고 건너뛴다
    assertThat(elapsedMs).isBetween(1_500L, 4_000L); // 정리 작업이 쥔 락을 끝없이 기다리지 않는다
    assertThat(status(id)).isEqualTo("PROCESSING");

    assertThat(cleanupService.cleanup()).isEqualTo(1); // 락이 풀린 다음 주기
    assertThat(status(id)).isEqualTo("FAILED");
  }

  @Test
  @DisplayName("정리 대상으로 뽑힌 뒤 T2 가 먼저 끝났으면 FAILED 로 바꾸지 않는다")
  void 그_사이_완료된_결제는_건너뛴다() {
    prepare();
    Long id = stuck(UUID.randomUUID().toString());
    clock.advance(Duration.ofSeconds(61));
    LocalDateTime cutoff = LocalDateTime.now(clock).minusSeconds(60); // 대상을 뽑을 때의 기준 시각
    paymentTxService.tx(id); // 뽑은 직후 T2 가 끝남

    assertThat(paymentFailureService.failStale(id, cutoff)).isFalse();
    assertThat(status(id)).isEqualTo("COMPLETED");
    assertThat(balance()).isZero();
  }

  @Test
  @DisplayName("접수 시각이 기준 시각과 같으면 아직 대상이 아니다")
  void 기준_시각과_같은_결제는_건너뛴다() {
    prepare();
    Long id = stuck(UUID.randomUUID().toString());
    LocalDateTime requestedAt = paymentRepository.findById(id).orElseThrow().getRequestedAt();

    assertThat(paymentFailureService.failStale(id, requestedAt)).isFalse();
    assertThat(status(id)).isEqualTo("PROCESSING");

    paymentTxService.tx(id); // 다른 테스트의 정리 대상 수에 섞이지 않게 끝내 둔다
  }

  @Test
  @DisplayName("없는 결제 id 는 아무것도 바꾸지 않는다")
  void 없는_결제는_건너뛴다() {
    assertThat(paymentFailureService.failStale(Long.MAX_VALUE, LocalDateTime.now(clock))).isFalse();
  }

  @Test
  @DisplayName("정리 건수에는 실제로 FAILED 로 바꾼 결제만 센다")
  void 바꾸지_않은_건은_세지_않는다() {
    // given : 두 건이 뽑혔지만 한 건은 그 사이 다른 곳이 처리했다
    PaymentRepository repository = mock(PaymentRepository.class);
    PaymentFailureService failureService = mock(PaymentFailureService.class);
    given(repository.findIdsByStatusAndRequestedAtBefore(eq(PaymentStatus.PROCESSING), any(), any()))
        .willReturn(List.of(1L, 2L));
    given(failureService.failStale(eq(1L), any())).willReturn(false);
    given(failureService.failStale(eq(2L), any())).willReturn(true);

    int cleaned =
        new PaymentStaleCleanupService(repository, failureService, clock, 60, 100).cleanup();

    assertThat(cleaned).isEqualTo(1);
  }
}
