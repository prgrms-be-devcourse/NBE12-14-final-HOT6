package com.back.nbe1214finalhot6.domain.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.back.nbe1214finalhot6.domain.auth.dto.LoginRequest;
import com.back.nbe1214finalhot6.domain.auth.dto.PinUnlockRequest;
import com.back.nbe1214finalhot6.domain.auth.dto.SignupRequest;
import com.back.nbe1214finalhot6.domain.auth.entity.User;
import com.back.nbe1214finalhot6.domain.auth.entity.UserRole;
import com.back.nbe1214finalhot6.domain.auth.jwt.JwtProvider;
import com.back.nbe1214finalhot6.domain.auth.repository.PinResetCodeRepository;
import com.back.nbe1214finalhot6.domain.auth.repository.UserRepository;
import com.back.nbe1214finalhot6.domain.auth.service.AuthService;
import com.back.nbe1214finalhot6.domain.auth.service.PinResetService;
import com.back.nbe1214finalhot6.domain.auth.service.RefreshTokenService;
import com.back.nbe1214finalhot6.support.IntegrationTest;
import com.back.nbe1214finalhot6.support.MutableClock;
import jakarta.mail.MessagingException;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.Session;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import jakarta.servlet.http.Cookie;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.stubbing.Answer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * 이메일 인증으로 간편비밀번호를 다시 정하고 잠금을 푸는 API 를 실제 보안 설정·DB 로 확인한다. 메일 서버만 가짜다.
 *
 * <p>확인 횟수와 실패 횟수는 별도 트랜잭션으로 저장되므로 테스트를 트랜잭션으로 감싸지 않고, 끝나면 만든 행을 지운다.
 */
@IntegrationTest
@AutoConfigureMockMvc
@TestPropertySource(
    properties = {"spring.mail.username=sender@devpay.test", "spring.mail.password=test-password"})
@ExtendWith(OutputCaptureExtension.class)
class PinUnlockFlowTest {

  private static final String EMAIL = "unlock@devpay.com";
  private static final String PHONE = "01088882001";
  private static final String PASSWORD = "Password1!";
  private static final String OLD_PIN = "135790";
  private static final String NEW_PIN = "246801";
  private static final Pattern CODE = Pattern.compile("인증번호: (\\d{6})");

  @Autowired MockMvc mockMvc;
  @Autowired AuthService authService;
  @Autowired PinResetService pinResetService;
  @Autowired RefreshTokenService refreshTokenService;
  @MockitoSpyBean JwtProvider jwtProvider;
  @Autowired UserRepository userRepository;
  @Autowired JdbcTemplate jdbcTemplate;
  @Autowired MutableClock clock;
  @MockitoSpyBean PinResetCodeRepository pinResetCodeRepository;
  @MockitoSpyBean PasswordEncoder passwordEncoder;
  @MockitoBean JavaMailSender mailSender;

  @BeforeEach
  void setUp() {
    cleanUp();
    when(mailSender.createMimeMessage()).thenAnswer(call -> new MimeMessage((Session) null));
  }

  @AfterEach
  void cleanUp() {
    for (String table :
        new String[] {
          "pin_reset_code", "refresh_token", "account_transaction", "wallet", "account", "users"
        }) {
      jdbcTemplate.update("delete from " + table);
    }
  }

  // 목적: 실제로 잠긴 이용자가 처음부터 끝까지 풀 수 있고, 새 번호만 통과하는지 확인한다.
  @Test
  @DisplayName("잠긴 이용자가 인증번호로 간편비밀번호를 다시 정하면 잠금이 풀리고 새 번호만 통과한다")
  void lockedUserResetsPin() throws Exception {
    String token = signUpUser(EMAIL, PHONE);
    for (int attempt = 0; attempt < 5; attempt++) {
      verifyPin(token, "000000");
    }
    verifyPin(token, OLD_PIN).andExpect(jsonPath("$.code").value("AUTH-006"));

    requestCode("users", EMAIL, PASSWORD).andExpect(status().isOk());
    InternetAddress to = (InternetAddress) lastMail().getAllRecipients()[0];
    assertThat(to.getAddress()).isEqualTo(EMAIL);
    unlock("users", EMAIL, lastCode(), NEW_PIN).andExpect(status().isOk());

    assertThat(failCount(UserRole.USER)).isZero();
    assertThat(lockedAt(UserRole.USER)).isNull();
    String fresh = loginAgain();
    verifyPin(fresh, NEW_PIN).andExpect(status().isOk());
    verifyPin(fresh, OLD_PIN).andExpect(jsonPath("$.code").value("AUTH-005"));
    assertThat(pinHash(UserRole.USER)).startsWith("$2").doesNotContain(NEW_PIN);
  }

  @Test
  @DisplayName("점주는 점주 경로로 풀고, 같은 이메일의 이용자 계정은 바뀌지 않는다")
  void ownerResetsOnlyOwnerAccount() throws Exception {
    signUpUser(EMAIL, PHONE);
    authService.signupOwner(new SignupRequest("점주", EMAIL, PASSWORD, PHONE, OLD_PIN));
    lockAll();
    String userHash = pinHash(UserRole.USER);

    requestCode("owners", EMAIL, PASSWORD).andExpect(status().isOk());
    String code = lastCode();
    // 점주에게 보낸 번호는 이용자 경로에서 쓸 수 없다
    unlock("users", EMAIL, code, NEW_PIN).andExpect(jsonPath("$.code").value("AUTH-011"));
    unlock("owners", EMAIL, code, NEW_PIN).andExpect(status().isOk());

    assertThat(lockedAt(UserRole.OWNER)).isNull();
    assertThat(passwordEncoder.matches(NEW_PIN, pinHash(UserRole.OWNER))).isTrue();
    assertThat(lockedAt(UserRole.USER)).isNotNull();
    assertThat(pinHash(UserRole.USER)).isEqualTo(userHash);
  }

  @Test
  @DisplayName("잠기지 않은 계정도 같은 방법으로 간편비밀번호를 다시 정한다")
  void unlockedAccountCanReset() throws Exception {
    signUpUser(EMAIL, PHONE);

    requestCode("users", "  " + EMAIL.toUpperCase() + " ", PASSWORD).andExpect(status().isOk());
    unlock("users", EMAIL, lastCode(), NEW_PIN).andExpect(status().isOk());

    verifyPin(loginAgain(), NEW_PIN).andExpect(status().isOk());
  }

  @Test
  @DisplayName("잠긴 계정의 토큰을 붙여 불러도 재설정 경로는 막히지 않는다")
  void lockedTokenDoesNotBlockResetPaths() throws Exception {
    String token = signUpUser(EMAIL, PHONE);
    lockAll();

    perform(token, post("/api/users/pin/unlock/code").content(credentials(EMAIL, PASSWORD)))
        .andExpect(status().isOk());
    perform(token, post("/api/users/pin/unlock").content(reset(EMAIL, lastCode(), NEW_PIN)))
        .andExpect(status().isOk());
    assertRevoked(perform(token, get("/api/users/me"))); // 열린 경로는 통과하지만 예전 토큰은 이제 쓸 수 없다
  }

  @ParameterizedTest(name = "{0}")
  @CsvSource({
    "비밀번호가 틀림, users, unlock@devpay.com, Wrong1234!",
    "없는 이메일, users, nobody@devpay.com, Password1!",
    "점주 경로에 이용자 계정, owners, unlock@devpay.com, Password1!",
    "운영자 계정, users, admin-unlock@devpay.com, Password1!",
    "탈퇴한 계정, users, gone-unlock@devpay.com, Password1!"
  })
  @DisplayName("본인 확인에 실패하면 로그인 실패와 같은 AUTH-003 이고 메일이 가지 않는다")
  void codeIsNotSentWithoutIdentity(String name, String path, String email, String password)
      throws Exception {
    signUpUser(EMAIL, PHONE);
    signUpUser("gone-unlock@devpay.com", "01088882002");
    jdbcTemplate.update(
        "update users set status = 'WITHDRAWN' where email = 'gone-unlock@devpay.com'");
    userRepository.save(
        User.create(
            "운영자",
            "admin-unlock@devpay.com",
            "01088882003",
            passwordEncoder.encode(PASSWORD),
            passwordEncoder.encode(OLD_PIN),
            UserRole.ADMIN));

    requestCode(path, email, password)
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("AUTH-003"));

    assertThat(sentMails()).isEmpty();
    assertThat(pinResetCodeRepository.count()).isZero();
  }

  @Test
  @DisplayName("틀리거나 만료·사용한 인증번호, 없는 계정은 AUTH-011 이고 간편비밀번호와 잠금이 그대로다")
  void invalidCodeChangesNothing() throws Exception {
    signUpUser(EMAIL, PHONE);
    lockAll();
    String oldHash = pinHash(UserRole.USER);
    requestCode("users", EMAIL, PASSWORD);
    String code = lastCode();

    assertInvalid(unlock("users", EMAIL, wrongOf(code), NEW_PIN));
    assertInvalid(unlock("users", "nobody@devpay.com", code, NEW_PIN));
    clock.advance(Duration.ofMinutes(5));
    assertInvalid(unlock("users", EMAIL, code, NEW_PIN));
    assertThat(pinHash(UserRole.USER)).isEqualTo(oldHash);
    assertThat(lockedAt(UserRole.USER)).isNotNull();

    requestCode("users", EMAIL, PASSWORD);
    String next = lastCode();
    unlock("users", EMAIL, next, NEW_PIN).andExpect(status().isOk());
    String newHash = pinHash(UserRole.USER);
    assertInvalid(unlock("users", EMAIL, next, "999999")); // 한 번 쓴 번호
    assertThat(pinHash(UserRole.USER)).isEqualTo(newHash);
  }

  @Test
  @DisplayName("5번 틀리면 맞는 인증번호도 AUTH-011 이다")
  void fiveWrongCodesDiscardTheCode() throws Exception {
    signUpUser(EMAIL, PHONE);
    requestCode("users", EMAIL, PASSWORD);
    String code = lastCode();
    for (int attempt = 0; attempt < 5; attempt++) {
      assertInvalid(unlock("users", EMAIL, wrongOf(code), NEW_PIN));
    }

    assertInvalid(unlock("users", EMAIL, code, NEW_PIN));
  }

  @Test
  @DisplayName("1분 안의 재요청은 AUTH-012, 발송 실패는 AUTH-013 이다")
  void resendLimitAndMailFailure() throws Exception {
    signUpUser(EMAIL, PHONE);
    requestCode("users", EMAIL, PASSWORD).andExpect(status().isOk());
    requestCode("users", EMAIL, PASSWORD)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("AUTH-012"));

    clock.advance(Duration.ofMinutes(1));
    doThrow(new MailSendException("down")).when(mailSender).send(any(MimeMessage.class));
    requestCode("users", EMAIL, PASSWORD)
        .andExpect(status().isServiceUnavailable())
        .andExpect(jsonPath("$.code").value("AUTH-013"));
  }

  @ParameterizedTest(name = "인증번호 {0}, 새 번호 {1}")
  @CsvSource({"12345, 246801", "abcdef, 246801", "123456, 12345", "123456, abcdef"})
  @DisplayName("형식이 다르면 COM-001 이고 확인 횟수를 쓰지 않으며 입력값을 돌려주지 않는다")
  void malformedRequestIsRejectedBeforeChecking(String code, String newPin) throws Exception {
    signUpUser(EMAIL, PHONE);
    requestCode("users", EMAIL, PASSWORD);

    String body =
        unlock("users", EMAIL, code, newPin)
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("COM-001"))
            .andReturn()
            .getResponse()
            .getContentAsString();

    assertThat(body).doesNotContain(code).doesNotContain(newPin);
    assertThat(attemptCount()).isZero();
  }

  // 목적: 다른 기기에 남은 로그인이 이어지지 않고, 같은 이메일의 다른 계정 로그인은 남는지 확인한다.
  @Test
  @DisplayName("다시 정하면 그 계정의 로그인은 모두 재발급되지 않고, 다른 계정의 로그인은 남는다")
  void resetEndsAllSessionsOfThatAccount() throws Exception {
    signUpUser(EMAIL, PHONE);
    authService.signupOwner(new SignupRequest("점주", EMAIL, PASSWORD, PHONE, OLD_PIN));
    String laptop = refreshTokenService.issue(idOf(UserRole.USER)).token();
    String phone = refreshTokenService.issue(idOf(UserRole.USER)).token();
    String owner = refreshTokenService.issue(idOf(UserRole.OWNER)).token();
    requestCode("users", EMAIL, PASSWORD);

    unlock("users", EMAIL, lastCode(), NEW_PIN).andExpect(status().isOk());

    refresh(laptop)
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("COM-006"));
    refresh(phone).andExpect(status().isUnauthorized());
    refresh(owner).andExpect(status().isOk());
    refresh(refreshTokenService.issue(idOf(UserRole.USER)).token()).andExpect(status().isOk());
  }

  @Test
  @DisplayName("재설정이 거절되면 기존 로그인은 그대로다")
  void rejectedResetKeepsSessions() throws Exception {
    signUpUser(EMAIL, PHONE);
    String session = refreshTokenService.issue(idOf(UserRole.USER)).token();
    requestCode("users", EMAIL, PASSWORD);

    assertInvalid(unlock("users", EMAIL, wrongOf(lastCode()), NEW_PIN));

    refresh(session).andExpect(status().isOk());
  }

  // 목적: 다른 기기가 이미 받아 둔 액세스 토큰이 만료를 기다리지 않고 바로 막히며, 다른 계정과 새 로그인은 영향이 없는지 확인한다.
  @Test
  @DisplayName("다시 정하면 그 전에 받은 액세스 토큰은 바로 COM-007 이고, 새 로그인과 다른 계정은 그대로다")
  void resetRejectsAccessTokensIssuedBefore() throws Exception {
    String laptop = signUpUser(EMAIL, PHONE);
    authService.signupOwner(new SignupRequest("점주", EMAIL, PASSWORD, PHONE, OLD_PIN));
    String owner = authService.loginOwner(new LoginRequest(EMAIL, PASSWORD)).accessToken();
    clock.advance(Duration.ofMinutes(3));
    String phone = authService.login(new LoginRequest(EMAIL, PASSWORD)).accessToken();
    requestCode("users", EMAIL, PASSWORD);

    unlock("users", EMAIL, lastCode(), NEW_PIN).andExpect(status().isOk());

    assertRevoked(perform(laptop, get("/api/users/me")));
    assertRevoked(perform(phone, get("/api/users/me"))); // 기준 시각과 같은 초에 받은 토큰
    assertRevoked(perform(phone, get("/api/wallet")));
    assertRevoked(verifyPin(phone, NEW_PIN));
    perform(owner, get("/api/users/me")).andExpect(status().isOk());
    perform(loginAgain(), get("/api/users/me")).andExpect(status().isOk());
  }

  @Test
  @DisplayName("재설정이 거절되면 이미 받은 액세스 토큰은 그대로 쓸 수 있다")
  void rejectedResetKeepsAccessToken() throws Exception {
    String token = signUpUser(EMAIL, PHONE);
    requestCode("users", EMAIL, PASSWORD);

    assertInvalid(unlock("users", EMAIL, wrongOf(lastCode()), NEW_PIN));

    perform(token, get("/api/users/me")).andExpect(status().isOk());
  }

  // 목적: 재발급이 리프레시 토큰을 바꾼 뒤 액세스 토큰을 만들기 전에 재설정이 끝나도, 그 액세스 토큰이 살아남지 않는지 확인한다.
  @Test
  @DisplayName("재발급 도중에 다시 정하면 그 재발급으로 받은 액세스 토큰도 거절된다")
  void tokenFromOverlappingRefreshIsRejected() throws Exception {
    signUpUser(EMAIL, PHONE);
    String session = refreshTokenService.issue(idOf(UserRole.USER)).token();
    requestCode("users", EMAIL, PASSWORD);
    String code = lastCode();
    resetBeforeAccessTokenIsCreated(code);

    String body =
        refresh(session)
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();

    Matcher token = Pattern.compile("\"accessToken\":\"([^\"]+)\"").matcher(body);
    assertThat(token.find()).isTrue();
    assertRevoked(perform(token.group(1), get("/api/users/me")));
  }

  @Test
  @DisplayName("확인한 뒤 탈퇴가 끝나면 바꾸지 않고, 인증번호 사용 처리도 취소된다")
  void withdrawalAfterCheckChangesNothing() throws Exception {
    signUpUser(EMAIL, PHONE);
    requestCode("users", EMAIL, PASSWORD);
    String code = lastCode();
    String oldHash = pinHash(UserRole.USER);
    // 새 번호를 암호화하는 순간(확인과 변경 사이)에 탈퇴가 끝난다
    doAnswer(
            call -> {
              jdbcTemplate.update("update users set status = 'WITHDRAWN'");
              return call.callRealMethod();
            })
        .when(passwordEncoder)
        .encode(NEW_PIN);

    assertInvalid(unlock("users", EMAIL, code, NEW_PIN));

    assertThat(pinHash(UserRole.USER)).isEqualTo(oldHash);
    assertThat(usedAt()).isNull();
  }

  @Test
  @DisplayName("같은 인증번호로 동시에 두 번 바꿔도 한 번만 성공한다")
  void concurrentResetsSucceedOnce() throws Exception {
    signUpUser(EMAIL, PHONE);
    requestCode("users", EMAIL, PASSWORD);
    String code = lastCode();
    CountDownLatch start = new CountDownLatch(1);
    ExecutorService executor = Executors.newFixedThreadPool(2);
    try {
      List<Future<?>> futures = new ArrayList<>();
      for (String pin : List.of("111111", "222222")) {
        futures.add(
            executor.submit(
                () -> {
                  start.await();
                  pinResetService.reset(new PinUnlockRequest(EMAIL, code, pin), UserRole.USER);
                  return null;
                }));
      }
      start.countDown();

      int succeeded = 0;
      for (Future<?> future : futures) {
        try {
          future.get(30, TimeUnit.SECONDS);
          succeeded++;
        } catch (ExecutionException e) {
          assertThat(e.getCause()).hasMessageContaining("인증번호가 올바르지 않거나");
        }
      }
      assertThat(succeeded).isEqualTo(1);
    } finally {
      executor.shutdownNow();
    }
  }

  // 목적: 재설정과 재발송이 겹쳐도 같은 순서로 잠가 서로 기다리며 멈추지(교착) 않는지 확인한다.
  @Test
  @DisplayName("재설정하는 도중에 인증번호를 다시 요청해도 둘 다 끝난다")
  void resetAndResendDoNotDeadlock() throws Exception {
    signUpUser(EMAIL, PHONE);
    requestCode("users", EMAIL, PASSWORD);
    String code = lastCode();
    clock.advance(Duration.ofMinutes(1)); // 다시 보낼 수 있고, 처음 번호도 아직 유효하다
    CountDownLatch consumed = new CountDownLatch(1);
    pauseAfterMarkUsed(consumed);

    ExecutorService executor = Executors.newFixedThreadPool(2);
    try {
      Future<?> reset =
          executor.submit(
              () ->
                  pinResetService.reset(new PinUnlockRequest(EMAIL, code, NEW_PIN), UserRole.USER));
      assertThat(consumed.await(10, TimeUnit.SECONDS)).isTrue();
      Future<?> resend =
          executor.submit(
              () -> pinResetService.sendCode(new LoginRequest(EMAIL, PASSWORD), UserRole.USER));

      reset.get(30, TimeUnit.SECONDS);
      resend.get(30, TimeUnit.SECONDS);
    } finally {
      executor.shutdownNow();
    }
    assertThat(passwordEncoder.matches(NEW_PIN, pinHash(UserRole.USER))).isTrue();
    assertThat(usedAt()).isNull(); // 뒤에 보낸 새 인증번호는 아직 쓰지 않았다
  }

  @Test
  @DisplayName("인증번호와 새 간편비밀번호는 로그에 남지 않는다")
  void codeAndPinAreNotLogged(CapturedOutput output) throws Exception {
    signUpUser(EMAIL, PHONE);
    requestCode("users", EMAIL, PASSWORD);
    String code = lastCode();
    unlock("users", EMAIL, wrongOf(code), NEW_PIN);
    unlock("users", EMAIL, code, NEW_PIN).andExpect(status().isOk());

    assertThat(output.getAll())
        .doesNotContainPattern("(?<![0-9])" + code + "(?![0-9])")
        .doesNotContainPattern("(?<![0-9])" + NEW_PIN + "(?![0-9])");
    assertThat(new PinUnlockRequest(EMAIL, code, NEW_PIN).toString())
        .doesNotContain(code)
        .doesNotContain(NEW_PIN)
        .doesNotContain(EMAIL);
  }

  // 사용 처리한 직후에 잠시 멈춰, 그 사이에 재발송이 같은 행들을 잠그려 하게 만든다. 저장소는 프록시라 실제 동작은 spy 의 기본 응답에 맡긴다
  @SuppressWarnings("unchecked")
  private void pauseAfterMarkUsed(CountDownLatch consumed) {
    Answer<Object> real =
        (Answer<Object>)
            mockingDetails(pinResetCodeRepository).getMockCreationSettings().getDefaultAnswer();
    doAnswer(
            invocation -> {
              Object result = real.answer(invocation);
              consumed.countDown();
              Thread.sleep(1500);
              return result;
            })
        .when(pinResetCodeRepository)
        .markUsed(anyLong(), anyString(), any());
  }

  // 재발급의 리프레시 토큰 교체가 끝나고 액세스 토큰을 만들기 직전에 재설정을 마치게 한다. 앞뒤로 시간을 흘려, 만들 때의 시각을 발급 시각으로
  // 쓰면 기준보다 뒤가 되도록 한다
  private void resetBeforeAccessTokenIsCreated(String code) {
    AtomicBoolean done = new AtomicBoolean();
    Answer<Object> resetFirst =
        call -> {
          if (done.compareAndSet(false, true)) {
            clock.advance(Duration.ofSeconds(2));
            pinResetService.reset(new PinUnlockRequest(EMAIL, code, NEW_PIN), UserRole.USER);
            clock.advance(Duration.ofSeconds(2));
          }
          return call.callRealMethod();
        };
    doAnswer(resetFirst).when(jwtProvider).createAccessToken(anyLong(), any(UserRole.class));
    doAnswer(resetFirst)
        .when(jwtProvider)
        .createAccessToken(anyLong(), any(UserRole.class), any(Instant.class));
  }

  // 기준 시각과 다른 초가 되게 한 뒤 다시 로그인한다
  private String loginAgain() {
    clock.advance(Duration.ofSeconds(1));
    return authService.login(new LoginRequest(EMAIL, PASSWORD)).accessToken();
  }

  private static void assertRevoked(ResultActions result) throws Exception {
    result.andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("COM-007"));
  }

  private String signUpUser(String email, String phone) {
    authService.signup(new SignupRequest("홍길동", email, PASSWORD, phone, OLD_PIN));
    return authService.login(new LoginRequest(email, PASSWORD)).accessToken();
  }

  private void lockAll() {
    jdbcTemplate.update(
        "update users set pin_fail_count = 5, pin_locked_at = ?",
        java.time.LocalDateTime.now(clock));
  }

  private ResultActions requestCode(String path, String email, String password) throws Exception {
    return perform(
        null, post("/api/" + path + "/pin/unlock/code").content(credentials(email, password)));
  }

  private ResultActions unlock(String path, String email, String code, String newPin)
      throws Exception {
    return perform(null, post("/api/" + path + "/pin/unlock").content(reset(email, code, newPin)));
  }

  private ResultActions refresh(String refreshToken) throws Exception {
    return perform(
        null, post("/api/auth/refresh").cookie(new Cookie("refresh_token", refreshToken)));
  }

  private Long idOf(UserRole role) {
    return column("id", Long.class, role);
  }

  private ResultActions verifyPin(String token, String pin) throws Exception {
    return perform(
        token, post("/api/users/pin/verify").content("{\"pin\": \"%s\"}".formatted(pin)));
  }

  private ResultActions perform(String token, MockHttpServletRequestBuilder request)
      throws Exception {
    if (token != null) {
      request.header("Authorization", "Bearer " + token);
    }
    return mockMvc.perform(request.contentType(MediaType.APPLICATION_JSON));
  }

  private static String credentials(String email, String password) {
    return "{\"email\": \"%s\", \"password\": \"%s\"}".formatted(email, password);
  }

  private static String reset(String email, String code, String newPin) {
    return "{\"email\": \"%s\", \"code\": \"%s\", \"newPin\": \"%s\"}"
        .formatted(email, code, newPin);
  }

  private static void assertInvalid(ResultActions result) throws Exception {
    result.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("AUTH-011"));
  }

  private List<MimeMessage> sentMails() {
    ArgumentCaptor<MimeMessage> captor = ArgumentCaptor.forClass(MimeMessage.class);
    verify(mailSender, atLeast(0)).send(captor.capture());
    return captor.getAllValues();
  }

  private MimeMessage lastMail() {
    List<MimeMessage> mails = sentMails();
    assertThat(mails).isNotEmpty();
    return mails.get(mails.size() - 1);
  }

  // 마지막으로 보낸 메일의 글자 본문에서 인증번호를 꺼낸다
  private String lastCode() throws MessagingException, IOException {
    MimeMessage mail = lastMail();
    mail.saveChanges(); // 각 부분의 Content-Type 은 보내기 직전에 채워진다
    Matcher matcher = CODE.matcher(plainText(mail));
    assertThat(matcher.find()).isTrue();
    return matcher.group(1);
  }

  private static String plainText(Part part) throws MessagingException, IOException {
    if (part.isMimeType("text/plain")) {
      return (String) part.getContent();
    }
    if (part.getContent() instanceof Multipart parts) {
      for (int i = 0; i < parts.getCount(); i++) {
        String found = plainText(parts.getBodyPart(i));
        if (!found.isEmpty()) {
          return found;
        }
      }
    }
    return "";
  }

  private static String wrongOf(String code) {
    return code.equals("000000") ? "000001" : "000000";
  }

  private String pinHash(UserRole role) {
    return column("pin_hash", String.class, role);
  }

  private int failCount(UserRole role) {
    return column("pin_fail_count", Integer.class, role);
  }

  private Object lockedAt(UserRole role) {
    return column("pin_locked_at", Object.class, role);
  }

  private <T> T column(String name, Class<T> type, UserRole role) {
    return jdbcTemplate.queryForObject(
        "select " + name + " from users where role = ?", type, role.name());
  }

  private int attemptCount() {
    return jdbcTemplate.queryForObject("select attempt_count from pin_reset_code", Integer.class);
  }

  private Object usedAt() {
    return jdbcTemplate.queryForObject("select used_at from pin_reset_code", Object.class);
  }
}
