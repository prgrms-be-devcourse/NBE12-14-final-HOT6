package com.back.nbe1214finalhot6.domain.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.back.nbe1214finalhot6.domain.auth.dto.SignupRequest;
import com.back.nbe1214finalhot6.domain.auth.service.AuthService;
import com.back.nbe1214finalhot6.domain.auth.service.WithdrawalService;
import com.back.nbe1214finalhot6.support.IntegrationTest;
import com.back.nbe1214finalhot6.support.MutableClock;
import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

/**
 * 로그인 쿠키 발급, 재발급, 로그아웃, 탈퇴 때의 폐기를 실제 보안 설정·서비스·DB 로 확인한다.
 *
 * <p>재발급은 자기 트랜잭션에서 처리되므로 테스트를 트랜잭션으로 감싸지 않고, 끝나면 만든 행을 지운다.
 */
@IntegrationTest
@AutoConfigureMockMvc
class RefreshApiFlowTest {

  private static final String EMAIL = "refreshapi@devpay.com";
  private static final String PHONE = "01099991001";
  private static final String PASSWORD = "Password1!";

  @Autowired MockMvc mockMvc;
  @Autowired AuthService authService;
  @Autowired WithdrawalService withdrawalService;
  @Autowired JdbcTemplate jdbcTemplate;
  @Autowired MutableClock clock;

  @BeforeEach
  @AfterEach
  void cleanUp() {
    for (String table :
        new String[] {
          "refresh_token",
          "wallet_transaction",
          "refund",
          "account_transaction",
          "wallet",
          "account",
          "withdrawn_user_archive",
          "users"
        }) {
      jdbcTemplate.update("delete from " + table);
    }
  }

  @ParameterizedTest
  @CsvSource({"/api/auth/login, USER", "/api/auth/owner/login, OWNER"})
  @DisplayName("로그인하면 HttpOnly·Secure·SameSite=Strict 쿠키가 오고 DB 에는 원문이 없다")
  void loginIssuesCookie(String path, String role) throws Exception {
    signup(role);

    MvcResult login = login(path, null);

    assertThat(login.getResponse().getHeader(HttpHeaders.SET_COOKIE))
        .startsWith("refresh_token=")
        .contains("Path=/api/auth", "Max-Age=1209600", "HttpOnly", "Secure", "SameSite=Strict");
    String raw = cookie(login).getValue();
    assertThat(login.getResponse().getContentAsString()).doesNotContain(raw, "refresh");
    assertThat(jdbcTemplate.queryForObject("select token_hash from refresh_token", String.class))
        .hasSize(64)
        .isNotEqualTo(raw);
  }

  @ParameterizedTest
  @CsvSource({"/api/auth/login, USER", "/api/auth/owner/login, OWNER"})
  @DisplayName("재발급하면 새 액세스 토큰과 새 쿠키를 받고, 새 액세스 토큰으로 요청할 수 있다")
  void refresh(String path, String role) throws Exception {
    signup(role);
    Cookie first = cookie(login(path, null));
    clock.advance(Duration.ofMinutes(31)); // 첫 액세스 토큰은 만료됐다

    MvcResult result = refresh(first).andExpect(status().isOk()).andReturn();

    String accessToken =
        JsonPath.read(result.getResponse().getContentAsString(), "$.data.accessToken");
    assertThat(cookie(result).getValue()).isNotEqualTo(first.getValue());
    mockMvc
        .perform(get("/api/users/me").header("Authorization", "Bearer " + accessToken))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.role").value(role));
  }

  @Test
  @DisplayName("이미 쓴 쿠키가 다시 오면 COM-006 이고 새 쿠키도 못 쓰게 된다")
  void reuseRevokesLogin() throws Exception {
    signup("USER");
    Cookie first = cookie(login("/api/auth/login", null));
    Cookie second = cookie(refresh(first).andExpect(status().isOk()).andReturn());

    assertRejected(refresh(first), "COM-006");
    assertRejected(refresh(second), "COM-006");
  }

  @Test
  @DisplayName("로그아웃하면 쿠키를 지우고 그 로그인은 재발급되지 않는다. 다른 기기는 그대로다")
  void logout() throws Exception {
    signup("USER");
    Cookie laptop = cookie(login("/api/auth/login", null));
    Cookie phone = cookie(login("/api/auth/login", null));

    MvcResult result =
        mockMvc
            .perform(post("/api/auth/logout").cookie(laptop))
            .andExpect(status().isOk())
            .andReturn();

    assertThat(result.getResponse().getHeader(HttpHeaders.SET_COOKIE))
        .startsWith("refresh_token=;")
        .contains("Max-Age=0", "Path=/api/auth");
    assertRejected(refresh(laptop), "COM-006");
    refresh(phone).andExpect(status().isOk());
    mockMvc.perform(post("/api/auth/logout")).andExpect(status().isOk());
  }

  @Test
  @DisplayName("같은 브라우저에서 다시 로그인하면 이전 로그인은 폐기된다")
  void loginAgainRevokesPrevious() throws Exception {
    signup("USER");
    Cookie old = cookie(login("/api/auth/login", null));

    Cookie renewed = cookie(login("/api/auth/login", old));

    assertRejected(refresh(old), "COM-006");
    refresh(renewed).andExpect(status().isOk());
  }

  @Test
  @DisplayName("쿠키 없이 재발급하면 COM-006, 14일이 지나면 COM-007 이다")
  void missingAndExpired() throws Exception {
    signup("USER");
    Cookie cookie = cookie(login("/api/auth/login", null));

    assertRejected(mockMvc.perform(post("/api/auth/refresh")), "COM-006");
    clock.advance(Duration.ofDays(14));
    assertRejected(refresh(cookie), "COM-007");
  }

  @Test
  @DisplayName("탈퇴하면 그 회원의 리프레시 토큰이 모두 폐기된다")
  void withdrawalRevokesAll() throws Exception {
    Long userId = signup("USER");
    Cookie laptop = cookie(login("/api/auth/login", null));
    Cookie phone = cookie(login("/api/auth/login", null));
    Long walletId = jdbcTemplate.queryForObject("select id from wallet", Long.class);

    withdrawalService.settle(userId, walletId, 0, UUID.randomUUID().toString());

    assertThat(
            jdbcTemplate.queryForObject(
                "select count(*) from refresh_token where revoked_at is null", Integer.class))
        .isZero();
    assertRejected(refresh(laptop), "COM-006");
    assertRejected(refresh(phone), "COM-006");
  }

  private Long signup(String role) {
    SignupRequest request = new SignupRequest("홍길동", EMAIL, PASSWORD, PHONE, "123456");
    return role.equals("OWNER")
        ? authService.signupOwner(request).id()
        : authService.signup(request).id();
  }

  private MvcResult login(String path, Cookie previous) throws Exception {
    var request =
        post(path)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"email\": \"%s\", \"password\": \"%s\"}".formatted(EMAIL, PASSWORD));
    if (previous != null) {
      request.cookie(previous);
    }
    return mockMvc.perform(request).andExpect(status().isOk()).andReturn();
  }

  private ResultActions refresh(Cookie cookie) throws Exception {
    return mockMvc.perform(post("/api/auth/refresh").cookie(cookie));
  }

  private Cookie cookie(MvcResult result) {
    return result.getResponse().getCookie("refresh_token");
  }

  private void assertRejected(ResultActions result, String code) throws Exception {
    result.andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value(code));
  }
}
