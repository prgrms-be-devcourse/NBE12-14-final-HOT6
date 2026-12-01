package com.back.nbe1214finalhot6.domain.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.back.nbe1214finalhot6.domain.auth.dto.LoginRequest;
import com.back.nbe1214finalhot6.domain.auth.dto.SignupRequest;
import com.back.nbe1214finalhot6.domain.auth.repository.SignupEmailCodeRepository;
import com.back.nbe1214finalhot6.domain.auth.service.AuthService;
import com.back.nbe1214finalhot6.domain.auth.service.SignupTokens;
import com.back.nbe1214finalhot6.support.IntegrationTest;
import com.back.nbe1214finalhot6.support.MutableClock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * 간편 비밀번호가 잠긴 계정은 서버의 모든 기능이 AUTH-006 으로 막히는지 실제 보안 설정·DB 로 확인한다.
 *
 * <p>실패 횟수는 별도 트랜잭션으로 저장되므로 테스트를 트랜잭션으로 감싸지 않고, 끝나면 만든 행을 지운다.
 */
@IntegrationTest
@AutoConfigureMockMvc
class PinLockBlockTest {

  private static final String EMAIL = "pinlock@devpay.com";
  private static final String PHONE = "01088881001";
  private static final String PASSWORD = "Password1!";

  @Autowired MockMvc mockMvc;
  @Autowired SignupEmailCodeRepository signupEmailCodes;
  @Autowired AuthService authService;
  @Autowired JdbcTemplate jdbcTemplate;
  @Autowired MutableClock clock;

  @AfterEach
  void cleanUp() {
    for (String table : new String[] {"account_transaction", "wallet", "account", "users"}) {
      jdbcTemplate.update("delete from " + table);
    }
  }

  // 목적: 실제로 5번 틀려 잠긴 뒤에는 조회까지 포함해 막히고, 아무것도 바뀌지 않으며, 10분이 지나면 다시 되는지 확인한다.
  @Test
  @DisplayName("5번 틀려 잠기면 조회·충전·탈퇴가 모두 AUTH-006 이고, 10분이 지나면 다시 쓸 수 있다")
  void lockedUserIsBlockedForTenMinutes() throws Exception {
    String token = signUpUser(EMAIL, PHONE);
    for (int attempt = 0; attempt < 5; attempt++) {
      as(token, post("/api/users/pin/verify").content("{\"pin\": \"000000\"}"));
    }

    assertLocked(as(token, get("/api/users/me")));
    assertLocked(as(token, get("/api/wallet")));
    assertLocked(as(token, get("/api/wallet/transactions")));
    assertLocked(
        as(
            token,
            post("/api/wallet/charges")
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .content("{\"amount\": 10000}")));
    assertLocked(as(token, post("/api/users/withdraw")));
    assertLocked(as(token, post("/api/users/pin/verify").content("{\"pin\": \"123456\"}")));
    assertThat(jdbcTemplate.queryForObject("select balance from wallet", Long.class)).isZero();

    clock.advance(Duration.ofMinutes(10).minusSeconds(1));
    assertLocked(as(token, get("/api/wallet")));
    clock.advance(Duration.ofSeconds(1));
    as(token, get("/api/wallet")).andExpect(status().isOk());
  }

  @ParameterizedTest
  @ValueSource(strings = {"/api/users/me", "/api/merchants/me", "/api/qr/limit"})
  @DisplayName("잠긴 점주도 점주 화면의 요청이 AUTH-006 이다")
  void lockedOwnerIsBlocked(String path) throws Exception {
    authService.signupOwner(new SignupRequest("점주", EMAIL, PASSWORD, PHONE, "123456"));
    String token = authService.loginOwner(new LoginRequest(EMAIL, PASSWORD)).accessToken();
    lock(EMAIL);

    assertLocked(as(token, get(path)));
  }

  // 목적: 잠금은 로그인한 요청에만 적용되고, 열린 경로(로그인·가입)와 다른 회원에게는 영향이 없는지 확인한다.
  @Test
  @DisplayName("잠긴 계정도 로그인은 되고, 가입과 다른 회원의 요청은 막히지 않는다")
  void openPathsAndOtherUsersAreNotBlocked() throws Exception {
    String lockedToken = signUpUser(EMAIL, PHONE);
    String otherToken = signUpUser("other-lock@devpay.com", "01088881002");
    lock(EMAIL);

    as(
            lockedToken,
            post("/api/auth/login")
                .content("{\"email\": \"%s\", \"password\": \"%s\"}".formatted(EMAIL, PASSWORD)))
        .andExpect(status().isOk());
    as(
            lockedToken,
            post("/api/users/signup")
                .content(
                    """
                    {"name": "새회원", "email": "new-lock@devpay.com", "password": "%s",
                     "phone": "01088881003", "pin": "123456", "emailToken": "%s"}
                    """
                        .formatted(
                            PASSWORD,
                            SignupTokens.issue(signupEmailCodes, clock, "new-lock@devpay.com"))))
        .andExpect(status().isCreated());
    as(otherToken, get("/api/wallet")).andExpect(status().isOk());
  }

  private String signUpUser(String email, String phone) {
    authService.signup(new SignupRequest("홍길동", email, PASSWORD, phone, "123456"));
    return authService.login(new LoginRequest(email, PASSWORD)).accessToken();
  }

  private void lock(String email) {
    jdbcTemplate.update(
        "update users set pin_locked_at = ? where email = ?",
        LocalDateTime.now(clock),
        email);
  }

  private ResultActions as(String token, MockHttpServletRequestBuilder request) throws Exception {
    return mockMvc.perform(
        request.header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON));
  }

  private void assertLocked(ResultActions result) throws Exception {
    result.andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("AUTH-006"));
  }
}
