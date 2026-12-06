package com.back.nbe1214finalhot6.domain.auth.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.back.nbe1214finalhot6.common.exception.BusinessException;
import com.back.nbe1214finalhot6.domain.auth.exception.AuthErrorCode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mail.javamail.JavaMailSender;

class VerificationMailSenderTest {

  @Test
  @DisplayName("보내는 주소만 있고 앱 비밀번호가 없으면 AUTH-013 이다")
  void passwordMissing() {
    VerificationMailSender sender =
        new VerificationMailSender(mock(JavaMailSender.class), "sender@devpay.test", " ");

    assertThatThrownBy(sender::requireConfigured)
        .isInstanceOfSatisfying(
            BusinessException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(AuthErrorCode.PIN_RESET_MAIL_FAILED));
  }
}
