package com.back.nbe1214finalhot6.domain.auth.exception;

import com.back.nbe1214finalhot6.common.response.ErrorCode;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

/** 인증·회원(AUTH) 에러 코드. */
@Getter
@RequiredArgsConstructor
public enum AuthErrorCode implements ErrorCode {
  // 회원가입
  DUPLICATE_EMAIL("AUTH-001", HttpStatus.CONFLICT, "이미 사용 중인 이메일입니다"),
  DUPLICATE_PHONE("AUTH-002", HttpStatus.CONFLICT, "이미 사용 중인 전화번호입니다"),

  // 로그인. 이메일 없음과 비밀번호 불일치는 구분하지 않고 같은 응답을 준다(회원 존재 여부 노출 방지)
  LOGIN_FAILED(
      "AUTH-003",
      HttpStatus.UNAUTHORIZED,
      "이메일 또는 비밀번호가 올바르지 않습니다. 입력한 내용을 다시 확인해 주세요. 가입 전이라면 회원가입을 먼저 진행해 주세요."),
  // 비밀번호까지 맞은 탈퇴 계정에만 쓴다. 비밀번호를 아는 본인에게만 닿는 응답이라 안내해도 안전하다
  WITHDRAWN_USER("AUTH-004", HttpStatus.UNAUTHORIZED, "탈퇴한 계정입니다."),

  // PIN. 401 은 프론트가 "토큰 만료"로 처리하므로 쓰지 않는다. 불일치 메시지에는 남은 횟수를 직접 넣는다.
  // 잠금은 10분 뒤 자동으로 풀리고, 그 전에는 이메일 인증으로 PIN 을 다시 정해 풀 수 있다
  PIN_MISMATCH("AUTH-005", HttpStatus.BAD_REQUEST, "PIN이 일치하지 않습니다"),
  PIN_LOCKED("AUTH-006", HttpStatus.CONFLICT, "PIN이 5회 틀려 잠겼습니다. 잠긴 지 10분이 지나면 다시 시도할 수 있습니다"),

  // 탈퇴. AUTH-007 은 이용자 탈퇴를 점주·운영자가 요청한 경우다. 금액이 달라졌으면 메시지에 현재 환불 금액을 직접 넣는다
  WITHDRAW_NOT_ALLOWED("AUTH-007", HttpStatus.CONFLICT, "점주와 운영자는 탈퇴할 수 없습니다"),
  WITHDRAW_AMOUNT_CHANGED("AUTH-008", HttpStatus.CONFLICT, "환불 금액이 바뀌었습니다. 다시 확인해 주세요"),
  REJOIN_TOO_EARLY(
      "AUTH-009", HttpStatus.CONFLICT, "탈퇴 후 1개월 동안은 같은 이메일·전화번호로 다시 가입할 수 없습니다"),
  // 점주 탈퇴. 영업 중이면 해지 신청부터 하라는 안내를 메시지에 직접 넣는다
  OWNER_MERCHANT_NOT_CLOSED("AUTH-010", HttpStatus.CONFLICT, "해지 정산이 끝난 뒤 탈퇴할 수 있습니다"),

  // 이메일 인증번호(간편비밀번호 재설정과 가입이 함께 쓴다). 틀림·만료·사용·폐기는 구분하지 않고 같은 응답을 준다
  INVALID_PIN_RESET_CODE(
      "AUTH-011", HttpStatus.BAD_REQUEST, "인증번호가 올바르지 않거나 만료됐습니다. 다시 확인해 주세요"),
  // 마지막으로 보낸 지 1분이 지나지 않은 요청
  PIN_RESET_CODE_TOO_SOON(
      "AUTH-012", HttpStatus.CONFLICT, "인증번호를 방금 보냈습니다. 1분 뒤에 다시 요청해 주세요"),
  // 메일 계정 설정이 없거나 발송에 실패한 경우. 서버 쪽 문제라 503 이다
  PIN_RESET_MAIL_FAILED(
      "AUTH-013", HttpStatus.SERVICE_UNAVAILABLE, "인증 메일을 보내지 못했습니다. 잠시 후 다시 시도해 주세요"),
  // 가입 요청의 인증 토큰이 없거나, 그 이메일의 것이 아니거나, 만료·사용한 경우
  EMAIL_NOT_VERIFIED("AUTH-014", HttpStatus.BAD_REQUEST, "이메일 인증이 필요합니다. 인증번호를 다시 받아 주세요");

  private final String code;
  private final HttpStatus status;
  private final String message;
}
