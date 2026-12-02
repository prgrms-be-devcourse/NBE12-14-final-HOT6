package com.back.nbe1214finalhot6.domain.wallet.exception;

import com.back.nbe1214finalhot6.common.exception.BusinessException;
import java.sql.SQLException;
import java.util.Optional;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.transaction.TransactionTimedOutException;

/**
 * 지갑 흐름에서 시간 제한에 걸려 난 예외를 지갑 에러 코드로 바꾼다.
 *
 * <ul>
 *   <li>락 대기 상한 초과(PostgreSQL 55P03) → {@link WalletErrorCode#LOCK_TIMEOUT} (WAL-010)
 *   <li>트랜잭션 타임아웃(Spring·Hibernate), 쿼리 취소(57014) → {@link WalletErrorCode#PROCESSING_TIMEOUT} (WAL-011)
 * </ul>
 *
 * <p>Hibernate·Spring 이 예외를 여러 겹으로 감싸 올리므로 원인 사슬을 따라가며 찾는다. 교착(40P01) 등 다른 실패는 바꾸지 않는다.
 */
public final class WalletTimeouts {

  private static final String LOCK_NOT_AVAILABLE = "55P03"; // lock_timeout 초과
  private static final String QUERY_CANCELED = "57014"; // 쿼리 취소(문장 타임아웃 포함)
  private static final int MAX_DEPTH = 15;

  private WalletTimeouts() {}

  /** 시간 제한 때문에 난 예외면 해당 지갑 에러 코드를, 아니면 빈 값을 돌려준다. */
  public static Optional<WalletErrorCode> classify(Throwable error) {
    Throwable current = error;
    for (int depth = 0; current != null && depth < MAX_DEPTH; depth++) {
      if (current instanceof SQLException sql) {
        if (LOCK_NOT_AVAILABLE.equals(sql.getSQLState())) {
          return Optional.of(WalletErrorCode.LOCK_TIMEOUT);
        }
        if (QUERY_CANCELED.equals(sql.getSQLState())) {
          return Optional.of(WalletErrorCode.PROCESSING_TIMEOUT);
        }
      }
      if (current instanceof CannotAcquireLockException
          || current instanceof jakarta.persistence.LockTimeoutException) {
        return Optional.of(WalletErrorCode.LOCK_TIMEOUT);
      }
      if (current instanceof TransactionTimedOutException
          || isHibernateTimeout(current)
          || current instanceof QueryTimeoutException
          || current instanceof jakarta.persistence.QueryTimeoutException) {
        return Optional.of(WalletErrorCode.PROCESSING_TIMEOUT);
      }
      Throwable cause = current.getCause();
      current = cause == current ? null : cause;
    }
    return Optional.empty();
  }

  // 트랜잭션 타임아웃이 커밋 시점에 드러나면 Hibernate 가 "Transaction timeout expired" 로 던지고 Spring 이 JpaSystemException 으로 감싼다
  private static boolean isHibernateTimeout(Throwable error) {
    return error instanceof org.hibernate.TransactionException
        && error.getMessage() != null
        && error.getMessage().toLowerCase().contains("timeout");
  }

  /** 시간 제한 예외면 그에 맞는 BusinessException 을 만들어 돌려준다. */
  public static Optional<BusinessException> toBusiness(Throwable error) {
    return classify(error).map(BusinessException::new);
  }
}
