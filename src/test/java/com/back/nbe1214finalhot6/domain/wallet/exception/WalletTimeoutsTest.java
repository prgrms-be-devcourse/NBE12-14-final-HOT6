package com.back.nbe1214finalhot6.domain.wallet.exception;

import static org.assertj.core.api.Assertions.assertThat;

import com.back.nbe1214finalhot6.common.exception.BusinessException;
import java.sql.SQLException;
import org.hibernate.TransactionException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DeadlockLoserDataAccessException;
import org.springframework.orm.jpa.JpaSystemException;
import org.springframework.transaction.TransactionTimedOutException;

/** 시간 제한 예외를 지갑 에러 코드로 분류하는 규칙. 여러 겹으로 감싸 올라와도 원인을 찾아야 한다. */
class WalletTimeoutsTest {

  @Test
  @DisplayName("락 대기 상한 초과(55P03)는 WAL-010 으로 분류한다")
  void 락대기초과() {
    Throwable error =
        new RuntimeException("감싼 예외", new SQLException("lock timeout", "55P03"));

    assertThat(WalletTimeouts.classify(error)).contains(WalletErrorCode.LOCK_TIMEOUT);
    assertThat(WalletTimeouts.classify(new CannotAcquireLockException("락")))
        .contains(WalletErrorCode.LOCK_TIMEOUT);
  }

  @Test
  @DisplayName("트랜잭션 타임아웃과 쿼리 취소(57014)는 WAL-011 로 분류한다")
  void 처리시간초과() {
    assertThat(WalletTimeouts.classify(new TransactionTimedOutException("시간 초과")))
        .contains(WalletErrorCode.PROCESSING_TIMEOUT);
    assertThat(
            WalletTimeouts.classify(
                new RuntimeException(new RuntimeException(new SQLException("취소", "57014")))))
        .contains(WalletErrorCode.PROCESSING_TIMEOUT);
  }

  @Test
  @DisplayName("커밋 때 드러난 트랜잭션 타임아웃(Hibernate)도 JpaSystemException 에 감싸여 와도 WAL-011 로 분류한다")
  void 커밋시점_타임아웃() {
    Throwable error =
        new JpaSystemException(new RuntimeException(new TransactionException("Transaction timeout expired")));

    assertThat(WalletTimeouts.classify(error)).contains(WalletErrorCode.PROCESSING_TIMEOUT);
    // 타임아웃이 아닌 Hibernate 트랜잭션 예외는 바꾸지 않는다
    assertThat(WalletTimeouts.classify(new JpaSystemException(new TransactionException("커밋 실패"))))
        .isEmpty();
  }

  @Test
  @DisplayName("JPA·Spring 의 시간 초과 예외도 종류에 맞게 분류한다")
  void JPA_Spring_시간초과() {
    assertThat(WalletTimeouts.classify(new jakarta.persistence.LockTimeoutException("락")))
        .contains(WalletErrorCode.LOCK_TIMEOUT);
    assertThat(WalletTimeouts.classify(new org.springframework.dao.QueryTimeoutException("쿼리")))
        .contains(WalletErrorCode.PROCESSING_TIMEOUT);
    assertThat(WalletTimeouts.classify(new jakarta.persistence.QueryTimeoutException("쿼리")))
        .contains(WalletErrorCode.PROCESSING_TIMEOUT);
  }

  @Test
  @DisplayName("교착이나 시간 제한과 무관한 예외는 바꾸지 않는다")
  void 그밖의_예외() {
    assertThat(WalletTimeouts.classify(new DeadlockLoserDataAccessException("교착", null))).isEmpty();
    assertThat(WalletTimeouts.classify(new SQLException("deadlock", "40P01"))).isEmpty();
    assertThat(WalletTimeouts.classify(new IllegalStateException("그 밖"))).isEmpty();
  }

  @Test
  @DisplayName("BusinessException 으로 바꾸면 해당 에러 코드를 담는다")
  void 비즈니스예외() {
    BusinessException e =
        WalletTimeouts.toBusiness(new CannotAcquireLockException("락")).orElseThrow();

    assertThat(e.getErrorCode()).isEqualTo(WalletErrorCode.LOCK_TIMEOUT);
  }
}
