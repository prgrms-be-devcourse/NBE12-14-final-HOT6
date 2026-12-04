package com.back.nbe1214finalhot6.domain.payment.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;

import com.back.nbe1214finalhot6.common.exception.BusinessException;
import com.back.nbe1214finalhot6.domain.cashback.service.CashbackService;
import com.back.nbe1214finalhot6.domain.payment.PaymentTestFixture;
import com.back.nbe1214finalhot6.domain.payment.dto.PaymentRequest;
import com.back.nbe1214finalhot6.domain.payment.dto.PaymentResponse;
import com.back.nbe1214finalhot6.domain.payment.entity.PaymentStatus;
import com.back.nbe1214finalhot6.domain.payment.exception.PaymentErrorCode;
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
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 결제 취소의 시간 제한(락 대기 2초, 트랜잭션 3초) 통합 테스트. 둘 다 롤백돼 환급·적립 취소가 일어나지 않고, 같은 요청을 다시 보내면 된다.
 *
 * <p>클래스에 @Transactional 을 붙이지 않는다(취소의 커밋·롤백을 실제로 확인해야 하므로).
 */
@IntegrationTest
@Import(PaymentTestFixture.class)
class PaymentCancelTimeoutTest {

  @Autowired PaymentFacade paymentFacade;
  @Autowired PaymentCancelService cancelService;
  @Autowired PaymentTestFixture fixture;
  @Autowired JdbcTemplate jdbc;
  @Autowired PlatformTransactionManager transactionManager;

  @MockitoBean QrService qrService;
  @MockitoSpyBean CashbackService cashbackService;

  private Long merchantId;
  private Long walletId;
  private Long paymentId;

  /** 10,000원 결제를 완료해 둔다(결제 뒤 지갑 잔액 0). */
  private void completedPayment() {
    merchantId = fixture.saveMerchant();
    walletId = fixture.saveWallet(10_000L, 0L);
    String qrToken = fixture.stubQr(qrService, merchantId, 10_000L);
    PaymentResponse paid =
        paymentFacade.pay(UUID.randomUUID().toString(), new PaymentRequest(walletId, qrToken, 0L));
    assertThat(paid.status()).isEqualTo(PaymentStatus.COMPLETED);
    paymentId = paid.paymentId();
  }

  private long balance() {
    return jdbc.queryForObject("select balance from wallet where id = ?", Long.class, walletId);
  }

  private String paymentStatus() {
    return jdbc.queryForObject("select status from payment where id = ?", String.class, paymentId);
  }

  private long refundLines() {
    return jdbc.queryForObject(
        "select count(*) from wallet_transaction where wallet_id = ? and type = 'PAYMENT_CANCEL_DEVMONEY'",
        Long.class,
        walletId);
  }

  @Test
  @DisplayName("취소 중 지갑 락을 2초 넘게 기다리면 PAY-005, 아무것도 바뀌지 않고, 같은 요청을 다시 보내면 취소된다")
  void 락_대기_초과는_PAY_005() throws Exception {
    completedPayment();

    CountDownLatch locked = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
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
    assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();

    long startNanos = System.nanoTime();
    try {
      assertThatThrownBy(() -> cancelService.cancel(merchantId, paymentId))
          .isInstanceOfSatisfying(
              BusinessException.class,
              e -> assertThat(e.getErrorCode()).isEqualTo(PaymentErrorCode.LOCK_TIMEOUT));
    } finally {
      release.countDown();
      holder.join(10_000);
    }
    long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);

    assertThat(elapsedMs).isBetween(1_500L, 2_900L); // 락 대기 상한 근처(3초 트랜잭션 상한 전)
    assertThat(paymentStatus()).isEqualTo("COMPLETED");
    assertThat(balance()).isZero();
    assertThat(refundLines()).isZero();

    // 같은 요청을 그대로 다시 보내면 된다
    assertThat(cancelService.cancel(merchantId, paymentId).status())
        .isEqualTo(PaymentStatus.CANCELED);
    assertThat(balance()).isEqualTo(10_000L);
    assertThat(refundLines()).isEqualTo(1);
  }

  @Test
  @DisplayName("취소 처리가 3초를 넘으면 PAY-004, 아무것도 바뀌지 않는다")
  void 처리_시간_초과는_PAY_004() {
    completedPayment();
    // 적립 취소를 3.5초 걸리게 한다. 그 뒤 DB 작업에서 트랜잭션 타임아웃에 걸린다
    doAnswer(
            invocation -> {
              Thread.sleep(3_500);
              return invocation.callRealMethod();
            })
        .when(cashbackService)
        .cancel(any());

    assertThatThrownBy(() -> cancelService.cancel(merchantId, paymentId))
        .isInstanceOfSatisfying(
            BusinessException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(PaymentErrorCode.PAYMENT_TIMEOUT));

    assertThat(paymentStatus()).isEqualTo("COMPLETED");
    assertThat(balance()).isZero();
    assertThat(refundLines()).isZero();
  }
}
