package com.back.nbe1214finalhot6.domain.payment.exception;

import com.back.nbe1214finalhot6.common.exception.BusinessException;
import java.sql.SQLException;
import java.util.Optional;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.transaction.TransactionTimedOutException;

/**
 * T2 에서 시간 제한에 걸려 난 예외를 결제 에러 코드로 바꾼다.
 *
 * <ul>
 *   <li>락 대기 상한 초과(PostgreSQL 55P03) → {@link PaymentErrorCode#LOCK_TIMEOUT} (PAY-005)
 *   <li>트랜잭션 타임아웃, 쿼리 취소(57014) → {@link PaymentErrorCode#PAYMENT_TIMEOUT} (PAY-004)
 * </ul>
 *
 * <p>Hibernate·Spring 이 예외를 여러 겹으로 감싸 올리므로 원인 사슬을 따라가며 찾는다. 교착(40P01) 등 다른 실패는 바꾸지 않는다.
 */
public final class PaymentTimeouts {

  private static final String LOCK_NOT_AVAILABLE = "55P03"; // lock_timeout 초과
  private static final String QUERY_CANCELED = "57014"; // 쿼리 취소(문장 타임아웃 포함)
  private static final int MAX_DEPTH = 15;

  private PaymentTimeouts() {}

  /** 시간 제한 때문에 난 예외면 해당 결제 에러 코드를, 아니면 빈 값을 돌려준다. */
  public static Optional<PaymentErrorCode> classify(Throwable error) {
    Throwable current = error;
    for (int depth = 0; current != null && depth < MAX_DEPTH; depth++) {
      if (current instanceof SQLException sql) {
        if (LOCK_NOT_AVAILABLE.equals(sql.getSQLState())) {
          return Optional.of(PaymentErrorCode.LOCK_TIMEOUT);
        }
        if (QUERY_CANCELED.equals(sql.getSQLState())) {
          return Optional.of(PaymentErrorCode.PAYMENT_TIMEOUT);
        }
      }
      if (current instanceof CannotAcquireLockException
          || current instanceof jakarta.persistence.LockTimeoutException) {
        return Optional.of(PaymentErrorCode.LOCK_TIMEOUT);
      }
      if (current instanceof TransactionTimedOutException
          || current instanceof QueryTimeoutException
          || current instanceof jakarta.persistence.QueryTimeoutException) {
        return Optional.of(PaymentErrorCode.PAYMENT_TIMEOUT);
      }
      Throwable cause = current.getCause();
      current = cause == current ? null : cause;
    }
    return Optional.empty();
  }

  /** 시간 제한 예외면 그에 맞는 BusinessException 을 만들어 돌려준다. */
  public static Optional<BusinessException> toBusiness(Throwable error) {
    return classify(error).map(BusinessException::new);
  }
}
