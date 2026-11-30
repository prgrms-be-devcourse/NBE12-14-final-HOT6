package com.back.nbe1214finalhot6.domain.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.back.nbe1214finalhot6.common.exception.BusinessException;
import com.back.nbe1214finalhot6.domain.auth.exception.AuthErrorCode;
import com.back.nbe1214finalhot6.domain.auth.repository.PinResetCodeRepository;
import com.back.nbe1214finalhot6.domain.auth.service.PinResetCodeService;
import com.back.nbe1214finalhot6.support.IntegrationTest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.test.web.servlet.MockMvc;

/** 메일 계정이 없는 기본 상태와, application.yaml 의 발송 설정을 확인한다. */
@IntegrationTest
@AutoConfigureMockMvc
class PinResetMailConfigTest {

  @Autowired PinResetCodeService codes;
  @Autowired PinResetCodeRepository pinResetCodeRepository;
  @Autowired JavaMailSenderImpl mailSender;
  @Autowired MockMvc mockMvc;

  @Test
  @DisplayName("메일 계정이 없으면 번호를 만들지 않고 AUTH-013 이다")
  void send_withoutAccount() {
    long before = pinResetCodeRepository.count();

    assertThatThrownBy(() -> codes.send(1L, "user@devpay.com"))
        .isInstanceOfSatisfying(
            BusinessException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(AuthErrorCode.PIN_RESET_MAIL_FAILED));

    assertThat(pinResetCodeRepository.count()).isEqualTo(before);
  }

  @Test
  @DisplayName("메일 계정이 없고 메일 서버에 닿지 않아도 헬스 체크는 정상이다")
  void health_ignoresMail() throws Exception {
    mockMvc
        .perform(get("/actuator/health"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("UP"));
  }

  @Test
  @DisplayName("발송에는 TLS 가 필수이고 연결·읽기·쓰기에 5초 제한이 있다")
  void smtpSettings() {
    assertThat(mailSender.getJavaMailProperties())
        .containsEntry("mail.smtp.auth", "true")
        .containsEntry("mail.smtp.starttls.enable", "true")
        .containsEntry("mail.smtp.starttls.required", "true")
        .containsEntry("mail.smtp.connectiontimeout", "5000")
        .containsEntry("mail.smtp.timeout", "5000")
        .containsEntry("mail.smtp.writetimeout", "5000");
    assertThat(mailSender.getPort()).isEqualTo(1); // 테스트에서는 실제 메일 서버에 연결하지 않는다
  }
}
