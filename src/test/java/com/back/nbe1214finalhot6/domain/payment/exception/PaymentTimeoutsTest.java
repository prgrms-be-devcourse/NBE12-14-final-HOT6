package com.back.nbe1214finalhot6.domain.payment.exception;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import com.back.nbe1214finalhot6.common.exception.BusinessException;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.orm.jpa.JpaSystemException;
import org.springframework.transaction.TransactionTimedOutException;

/** T2 의 시간 제한 예외를 PAY-004/PAY-005 로 가려내는 규칙. 여러 겹으로 감싼 예외에서도 원인을 찾아야 한다. */
class PaymentTimeoutsTest {

  @Test
  @DisplayName("PostgreSQL 55P03(락 대기 상한 초과)은 여러 겹으로 감싸도 PAY-005 다")
  void 락_대기_초과() {
    Throwable error =
        new JpaSystemException(
            new jakarta.persistence.PersistenceException(
                "wrapped", new SQLException("could not obtain lock", "55P03")));

    assertThat(PaymentTimeouts.classify(error)).contains(PaymentErrorCode.LOCK_TIMEOUT);
  }

  @Test
  @DisplayName("Spring 의 락 획득 실패 예외는 PAY-005 다")
  void 락_획득_실패() {
    assertThat(PaymentTimeouts.classify(new CannotAcquireLockException("lock")))
        .contains(PaymentErrorCode.LOCK_TIMEOUT);
  }

  @Test
  @DisplayName("트랜잭션 타임아웃, 쿼리 타임아웃, 57014(쿼리 취소)는 PAY-004 다")
  void 처리_시간_초과() {
    assertThat(PaymentTimeouts.classify(new TransactionTimedOutException("deadline")))
        .contains(PaymentErrorCode.PAYMENT_TIMEOUT);
    assertThat(PaymentTimeouts.classify(new QueryTimeoutException("query")))
        .contains(PaymentErrorCode.PAYMENT_TIMEOUT);
    assertThat(
            PaymentTimeouts.classify(
                new RuntimeException("wrapped", new SQLException("canceled", "57014"))))
        .contains(PaymentErrorCode.PAYMENT_TIMEOUT);
  }

  @Test
  @DisplayName("교착(40P01)이나 알 수 없는 예외는 바꾸지 않는다")
  void 그_밖의_예외() {
    assertThat(PaymentTimeouts.classify(new SQLException("deadlock", "40P01"))).isEmpty();
    assertThat(PaymentTimeouts.classify(new IllegalStateException("boom"))).isEmpty();
    assertThat(PaymentTimeouts.classify(null)).isEmpty();
  }

  @Test
  @DisplayName("원인이 자기 자신을 가리켜도 무한히 돌지 않는다")
  void 순환_원인() {
    Throwable selfCause =
        new RuntimeException("loop") {
          @Override
          public synchronized Throwable getCause() {
            return this;
          }
        };

    assertThat(PaymentTimeouts.classify(selfCause)).isEmpty();
  }

  @Test
  @DisplayName("JPA 표준의 락·쿼리 타임아웃 예외도 같은 코드로 바꾼다")
  void JPA_표준_예외() {
    assertThat(PaymentTimeouts.classify(new jakarta.persistence.LockTimeoutException("lock")))
        .contains(PaymentErrorCode.LOCK_TIMEOUT);
    assertThat(PaymentTimeouts.classify(new jakarta.persistence.QueryTimeoutException("query")))
        .contains(PaymentErrorCode.PAYMENT_TIMEOUT);
  }

  @Test
  @DisplayName("두 예외가 서로를 원인으로 가리켜도 깊이 제한에서 멈춘다")
  void 서로_가리키는_원인() {
    Throwable first = new RuntimeException("first");
    first.initCause(new RuntimeException("second", first));

    assertTimeoutPreemptively(
        Duration.ofSeconds(2), () -> assertThat(PaymentTimeouts.classify(first)).isEmpty());
  }

  @Test
  @DisplayName("toBusiness 는 해당 에러 코드의 BusinessException 을 만든다")
  void 비즈니스_예외_변환() {
    Optional<BusinessException> e =
        PaymentTimeouts.toBusiness(new RuntimeException(new SQLException("lock", "55P03")));

    assertThat(e).isPresent();
    assertThat(e.get().getErrorCode()).isEqualTo(PaymentErrorCode.LOCK_TIMEOUT);
    assertThat(PaymentTimeouts.toBusiness(new IllegalStateException())).isEmpty();
  }
}
