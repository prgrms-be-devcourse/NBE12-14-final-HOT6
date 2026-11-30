package com.back.nbe1214finalhot6.domain.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.back.nbe1214finalhot6.common.exception.BusinessException;
import com.back.nbe1214finalhot6.domain.auth.exception.AuthErrorCode;
import com.back.nbe1214finalhot6.domain.auth.repository.PinResetCodeRepository;
import com.back.nbe1214finalhot6.domain.auth.service.PinResetCodeService;
import com.back.nbe1214finalhot6.support.IntegrationTest;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.time.Duration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * 메일 서버가 응답하지 않을 때. 연결은 받지만 아무 말도 하지 않는 서버를 띄우고 진짜 발송 코드를 쓴다.
 */
@IntegrationTest
class PinResetMailFailureTest {

  // 연결 대기열에만 받아 두고 인사말을 보내지 않는다
  private static final ServerSocket SILENT_SERVER = open();

  @Autowired PinResetCodeService codes;
  @Autowired PinResetCodeRepository pinResetCodeRepository;

  @DynamicPropertySource
  static void mailProperties(DynamicPropertyRegistry registry) {
    registry.add("spring.mail.host", () -> InetAddress.getLoopbackAddress().getHostAddress());
    registry.add("spring.mail.port", SILENT_SERVER::getLocalPort);
    registry.add("spring.mail.username", () -> "sender@devpay.test");
    registry.add("spring.mail.password", () -> "test-password");
    // 운영 설정은 5초다. 테스트는 기다리는 시간만 줄인다
    registry.add("spring.mail.properties.mail.smtp.timeout", () -> "500");
    registry.add("spring.mail.properties.mail.smtp.starttls.required", () -> "false");
  }

  @AfterEach
  void cleanUp() {
    pinResetCodeRepository.deleteAll();
  }

  @AfterAll
  static void close() throws IOException {
    SILENT_SERVER.close();
  }

  @Test
  @DisplayName("메일 서버가 응답하지 않으면 제한 시간 뒤에 AUTH-013 이 되고 번호를 남기지 않는다")
  void send_timesOut() {
    long started = System.nanoTime();

    assertThatThrownBy(() -> codes.send(1L, "user@devpay.com"))
        .isInstanceOfSatisfying(
            BusinessException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(AuthErrorCode.PIN_RESET_MAIL_FAILED));

    assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(10));
    assertThat(pinResetCodeRepository.count()).isZero();
  }

  private static ServerSocket open() {
    try {
      return new ServerSocket(0, 10, InetAddress.getLoopbackAddress());
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }
}
