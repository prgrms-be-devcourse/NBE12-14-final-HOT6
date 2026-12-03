package com.back.nbe1214finalhot6.domain.payment.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;

import com.back.nbe1214finalhot6.common.exception.BusinessException;
import com.back.nbe1214finalhot6.domain.payment.PaymentTestFixture;
import com.back.nbe1214finalhot6.domain.payment.dto.PaymentRequest;
import com.back.nbe1214finalhot6.domain.payment.entity.Payment;
import com.back.nbe1214finalhot6.domain.payment.entity.PaymentStatus;
import com.back.nbe1214finalhot6.domain.payment.exception.PaymentErrorCode;
import com.back.nbe1214finalhot6.domain.payment.repository.PaymentRepository;
import com.back.nbe1214finalhot6.domain.qr.service.QrService;
import com.back.nbe1214finalhot6.support.IntegrationTest;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * T2 시간 제한(락 대기 2초, 트랜잭션 3초) 통합 테스트. 실제 PostgreSQL 에서 지갑 락을 다른 트랜잭션이 쥐게 하거나 T2 를 느리게 만든다.
 *
 * <p>둘 다 결제는 롤백되어 돈이 움직이지 않고, FAILED + 해당 코드로 기록돼야 한다. 클래스에 @Transactional 을 붙이지 않는다(T2 의 커밋·롤백을
 * 실제로 확인해야 하므로).
 */
@IntegrationTest
@Import(PaymentTestFixture.class)
class PaymentTimeoutTest {

  @Autowired PaymentFacade paymentFacade;
  @Autowired PaymentRepository paymentRepository;
  @Autowired PaymentTestFixture fixture;
  @Autowired JdbcTemplate jdbc;
  @Autowired PlatformTransactionManager transactionManager;

  @MockitoBean QrService qrService;

  private PaymentRequest preparedRequest() {
    Long merchantId = fixture.saveMerchant();
    Long walletId = fixture.saveWallet(10_000L, 0L);
    String qrToken = fixture.stubQr(qrService, merchantId, 10_000L);
    return new PaymentRequest(walletId, qrToken, 0L);
  }

  private long balance(Long walletId) {
    return jdbc.queryForObject("select balance from wallet where id = ?", Long.class, walletId);
  }

  private long paymentLedgerLines(Long walletId) {
    return jdbc.queryForObject(
        "select count(*) from wallet_transaction where wallet_id = ? and type = 'PAYMENT_DEVMONEY'",
        Long.class,
        walletId);
  }

  /** 지갑 행 락을 release 신호가 올 때까지 쥐는 다른 트랜잭션. 락을 잡은 뒤에 돌아온다. */
  private Thread holdWalletLock(Long walletId, CountDownLatch release) throws InterruptedException {
    CountDownLatch locked = new CountDownLatch(1);
    Thread holder =
        new Thread(
            () ->
                new TransactionTemplate(transactionManager)
                    .executeWithoutResult(
                        status -> {
                          jdbc.queryForObject(
                              "select id from wallet where id = ? for update", Long.class, walletId);
                          locked.countDown();
                          try {
                            release.await(30, TimeUnit.SECONDS);
                          } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                          }
                        }));
    holder.start();
    assertThat(locked.await(10, TimeUnit.SECONDS)).as("락 보유 트랜잭션 시작").isTrue();
    return holder;
  }

  @Test
  @DisplayName("지갑 락을 다른 트랜잭션이 쥐면 2초 뒤 PAY-005 로 끝나고, 결제는 FAILED, 돈은 그대로다")
  void 락_대기_초과는_PAY_005() throws Exception {
    PaymentRequest request = preparedRequest();
    String key = UUID.randomUUID().toString();
    CountDownLatch release = new CountDownLatch(1);
    Thread holder = holdWalletLock(request.walletId(), release);

    long startNanos = System.nanoTime();
    try {
      assertThatThrownBy(() -> paymentFacade.pay(key, request))
          .isInstanceOfSatisfying(
              BusinessException.class,
              e -> assertThat(e.getErrorCode()).isEqualTo(PaymentErrorCode.LOCK_TIMEOUT));
    } finally {
      release.countDown();
      holder.join(10_000);
    }
    long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);

    // 락 대기 상한(2초) 근처에서 끊긴다. 3초 트랜잭션 타임아웃(PAY-004)까지 가지 않는다
    assertThat(elapsedMs).isBetween(1_500L, 2_900L);
    Payment payment =
        paymentRepository.findByWalletIdAndIdempotencyKey(request.walletId(), key).orElseThrow();
    assertThat(payment.getStatus()).isEqualTo(PaymentStatus.FAILED);
    assertThat(payment.getFailureCode()).isEqualTo(PaymentErrorCode.LOCK_TIMEOUT.getCode());
    assertThat(balance(request.walletId())).isEqualTo(10_000L);
    assertThat(paymentLedgerLines(request.walletId())).isZero();
  }

  @Test
  @DisplayName("T2 가 3초를 넘기면 PAY-004 로 끝나고, 결제는 FAILED, 돈은 그대로다")
  void 처리_시간_초과는_PAY_004() {
    PaymentRequest request = preparedRequest();
    String key = UUID.randomUUID().toString();
    // QR 사용 처리를 3.5초 걸리게 해 T2 를 느리게 만든다(다음 DB 작업에서 트랜잭션 타임아웃에 걸린다)
    doAnswer(
            invocation -> {
              Thread.sleep(3_500);
              return null;
            })
        .when(qrService)
        .markUsed(any(), any());

    assertThatThrownBy(() -> paymentFacade.pay(key, request))
        .isInstanceOfSatisfying(
            BusinessException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(PaymentErrorCode.PAYMENT_TIMEOUT));

    Payment payment =
        paymentRepository.findByWalletIdAndIdempotencyKey(request.walletId(), key).orElseThrow();
    assertThat(payment.getStatus()).isEqualTo(PaymentStatus.FAILED);
    assertThat(payment.getFailureCode()).isEqualTo(PaymentErrorCode.PAYMENT_TIMEOUT.getCode());
    assertThat(balance(request.walletId())).isEqualTo(10_000L);
    assertThat(paymentLedgerLines(request.walletId())).isZero();
  }

  @Test
  @DisplayName("락 대기 상한은 그 트랜잭션에만 걸리고, 끝난 뒤 다른 연결에는 남지 않는다")
  void 락_대기_상한이_남지_않는다() {
    PaymentRequest request = preparedRequest();

    paymentFacade.pay(UUID.randomUUID().toString(), request); // 정상 결제(T2 가 상한을 걸었다 푼다)

    // 풀(크기 2)에서 꺼낸 연결의 lock_timeout 은 기본값(0 = 무제한)이어야 한다
    for (int i = 0; i < 4; i++) {
      assertThat(jdbc.queryForObject("show lock_timeout", String.class)).isEqualTo("0");
    }
  }
}
