package com.back.nbe1214finalhot6.domain.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.back.nbe1214finalhot6.domain.auth.entity.User;
import com.back.nbe1214finalhot6.domain.auth.entity.UserRole;
import com.back.nbe1214finalhot6.domain.auth.repository.UserRepository;
import com.back.nbe1214finalhot6.support.IntegrationTest;
import com.zaxxer.hikari.HikariDataSource;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 인증 메일을 보내는 동안 요청이 DB 연결을 잡고 있지 않은지 HTTP 요청으로 확인한다.
 *
 * <p>잡고 있으면 메일 서버가 느릴 때 연결 풀이 바닥나 지갑 조회까지 실패한다. 서비스를 직접 부르면 드러나지 않아 MockMvc 로 부른다.
 */
@IntegrationTest
@AutoConfigureMockMvc
@TestPropertySource(
    properties = {"spring.mail.username=sender@devpay.test", "spring.mail.password=test-password"})
class MailSendConnectionTest {

  private static final String EMAIL = "slow-mail@devpay.com";
  private static final String PASSWORD = "Password1!";

  @Autowired MockMvc mockMvc;
  @Autowired DataSource dataSource;
  @Autowired JdbcTemplate jdbcTemplate;
  @Autowired UserRepository userRepository;
  @Autowired PasswordEncoder passwordEncoder;
  @MockitoBean JavaMailSender mailSender;

  /** 메일을 보내는 순간에 사용 중이던 DB 연결 수 */
  private final List<Integer> activeWhileSending = new ArrayList<>();

  @BeforeEach
  void setUp() {
    cleanUp();
    when(mailSender.createMimeMessage()).thenAnswer(call -> new MimeMessage((Session) null));
    doAnswer(
            call -> {
              activeWhileSending.add(activeConnections());
              return null;
            })
        .when(mailSender)
        .send(any(MimeMessage.class));
  }

  @AfterEach
  void cleanUp() {
    for (String table : new String[] {"signup_email_code", "pin_reset_code", "users"}) {
      jdbcTemplate.update("delete from " + table);
    }
  }

  @Test
  @DisplayName("가입 인증번호 메일을 보내는 동안 DB 연결을 잡지 않는다")
  void signupCode() throws Exception {
    request("/api/users/signup/code", "{\"email\":\"%s\"}".formatted(EMAIL));

    assertThat(activeWhileSending).containsExactly(0);
  }

  @Test
  @DisplayName("간편비밀번호 잠금 해제 인증번호 메일을 보내는 동안 DB 연결을 잡지 않는다")
  void pinUnlockCode() throws Exception {
    userRepository.saveAndFlush(
        User.create(
            "홍길동", EMAIL, "01088884001", passwordEncoder.encode(PASSWORD), "pin", UserRole.USER));

    request(
        "/api/users/pin/unlock/code",
        "{\"email\":\"%s\",\"password\":\"%s\"}".formatted(EMAIL, PASSWORD));

    assertThat(activeWhileSending).containsExactly(0);
  }

  private void request(String path, String body) throws Exception {
    mockMvc
        .perform(post(path).contentType(MediaType.APPLICATION_JSON).content(body))
        .andExpect(status().isOk());
  }

  private int activeConnections() throws SQLException {
    return dataSource.unwrap(HikariDataSource.class).getHikariPoolMXBean().getActiveConnections();
  }
}
