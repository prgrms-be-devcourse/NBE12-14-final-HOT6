package com.back.nbe1214finalhot6.domain.wallet.exception;

import com.back.nbe1214finalhot6.common.response.ErrorCode;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

/** 지갑(WAL) 에러 코드. */
@Getter
@RequiredArgsConstructor
public enum WalletErrorCode implements ErrorCode {
  // 지갑 상태
  WALLET_NOT_FOUND("WAL-001", HttpStatus.NOT_FOUND, "지갑을 찾을 수 없습니다"),
  WALLET_WITHDRAWN("WAL-002", HttpStatus.CONFLICT, "탈퇴한 회원의 지갑입니다"),

  // 금액
  INVALID_AMOUNT("WAL-003", HttpStatus.BAD_REQUEST, "금액은 0보다 커야 합니다"),
  INSUFFICIENT_BALANCE("WAL-004", HttpStatus.CONFLICT, "데브머니 잔액이 부족합니다"),
  INSUFFICIENT_CASHBACK("WAL-005", HttpStatus.CONFLICT, "사용할 수 있는 캐시백이 부족합니다"),

  // 충전 한도
  HOLDING_LIMIT_EXCEEDED("WAL-006", HttpStatus.CONFLICT, "보유 한도를 초과하여 충전할 수 없습니다"),
  MONTHLY_CHARGE_LIMIT_EXCEEDED("WAL-007", HttpStatus.CONFLICT, "월 충전 한도를 초과하여 충전할 수 없습니다"),

  // 모의계좌
  ACCOUNT_NOT_FOUND("WAL-008", HttpStatus.NOT_FOUND, "모의계좌를 찾을 수 없습니다"),
  INSUFFICIENT_ACCOUNT_BALANCE("WAL-009", HttpStatus.CONFLICT, "모의계좌 잔액이 부족합니다"),

  // 시간 제한(충전·환불·탈퇴 정산). 두 경우 모두 트랜잭션이 통째로 롤백돼 돈은 움직이지 않는다
  LOCK_TIMEOUT("WAL-010", HttpStatus.SERVICE_UNAVAILABLE, "다른 요청을 처리하는 중입니다. 잠시 후 다시 시도해 주세요"),
  PROCESSING_TIMEOUT(
      "WAL-011", HttpStatus.REQUEST_TIMEOUT, "처리 시간이 길어져 요청을 취소했습니다. 잠시 후 다시 시도해 주세요");

  private final String code;
  private final HttpStatus status;
  private final String message;
}
