package com.back.nbe1214finalhot6.domain.wallet.exception;

import com.back.nbe1214finalhot6.common.response.ApiResponse;
import com.back.nbe1214finalhot6.common.response.CommonErrorCode;
import com.back.nbe1214finalhot6.common.response.ErrorCode;
import com.back.nbe1214finalhot6.domain.auth.controller.WithdrawalController;
import com.back.nbe1214finalhot6.domain.wallet.controller.WalletController;
import jakarta.persistence.PersistenceException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * 지갑 흐름(충전·환불·탈퇴 정산)에서 시간 제한에 걸린 실패를 WAL-010·WAL-011 로 응답한다.
 *
 * <p>시간 제한 예외는 트랜잭션 안에서 나서 서비스가 바꿀 수 없으므로 컨트롤러 단계에서 바꾼다. 이 두 컨트롤러에만 적용돼 다른 도메인의 예외 응답은 그대로다. 시간
 * 제한이 아닌 데이터 접근 실패는 전역 처리기와 같이 COM-010 으로 응답한다.
 */
@Slf4j
@Order(Ordered.HIGHEST_PRECEDENCE)
@RestControllerAdvice(assignableTypes = {WalletController.class, WithdrawalController.class})
public class WalletTimeoutExceptionHandler {

  @ExceptionHandler({DataAccessException.class, TransactionException.class, PersistenceException.class})
  public ResponseEntity<ApiResponse<Void>> handle(RuntimeException e) {
    ErrorCode errorCode =
        WalletTimeouts.classify(e)
            .map(ErrorCode.class::cast)
            .orElse(CommonErrorCode.INTERNAL_SERVER_ERROR);
    if (errorCode == CommonErrorCode.INTERNAL_SERVER_ERROR) {
      log.error("처리되지 않은 예외 발생", e);
    } else {
      log.warn("지갑 시간 제한 초과 code={}", errorCode.getCode());
    }
    return ResponseEntity.status(errorCode.getStatus()).body(ApiResponse.fail(errorCode));
  }
}
