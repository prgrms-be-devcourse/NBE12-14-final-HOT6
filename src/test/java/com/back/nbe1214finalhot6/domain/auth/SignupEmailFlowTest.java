package com.back.nbe1214finalhot6.domain.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.back.nbe1214finalhot6.common.exception.BusinessException;
import com.back.nbe1214finalhot6.domain.auth.exception.AuthErrorCode;
import com.back.nbe1214finalhot6.domain.auth.service.SignupEmailCodeService;
import com.back.nbe1214finalhot6.support.IntegrationTest;
import com.back.nbe1214finalhot6.support.MutableClock;
import com.jayway.jsonpath.JsonPath;
import jakarta.mail.MessagingException;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.Session;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/** 이메일 인증번호를 받아 확인해야 가입할 수 있는지, 인증번호와 인증 토큰의 제한이 지켜지는지 확인한다. */
@IntegrationTest
@AutoConfigureMockMvc
@TestPropertySource(
    properties = {"spring.mail.username=sender@devpay.test", "spring.mail.password=test-password"})
class SignupEmailFlowTest {

  private static final String EMAIL = "join@devpay.com";
  private static final String PHONE = "01088883001";
  private static final Pattern CODE = Pattern.compile("인증번호: (\\d{6})");

  @Autowired MockMvc mockMvc;
  @Autowired JdbcTemplate jdbcTemplate;
  @Autowired MutableClock clock;
  @Autowired SignupEmailCodeService emailCodes;
  @MockitoBean JavaMailSender mailSender;

  @BeforeEach
  void setUp() {
    cleanUp();
    when(mailSender.createMimeMessage()).thenAnswer(call -> new MimeMessage((Session) null));
  }

  @AfterEach
  void cleanUp() {
    for (String table :
        new String[] {"signup_email_code", "account_transaction", "wallet", "account", "users"}) {
      jdbcTemplate.update("delete from " + table);
    }
  }

  @Test
  @DisplayName("메일로 받은 인증번호를 확인하면 가입할 수 있고, 쓴 인증 기록은 지워진다")
  void signupWithVerifiedEmail() throws Exception {
    sendCode("users", "  " + EMAIL.toUpperCase() + " ").andExpect(status().isOk());

    MimeMessage mail = lastMail();
    assertThat(((InternetAddress) mail.getAllRecipients()[0]).getAddress()).isEqualTo(EMAIL);
    assertThat(mail.getSubject()).isEqualTo("[DevPay] 회원가입 인증번호");
    String code = lastCode();
    String token = verifiedToken(EMAIL, code);
    assertThat(column("code_hash")).startsWith("$2").doesNotContain(code);
    assertThat(column("token_hash")).hasSize(64).isNotEqualTo(token);

    signup("users", EMAIL, PHONE, token).andExpect(status().isCreated());

    assertThat(count("users")).isOne();
    assertThat(count("signup_email_code")).isZero();
  }

  @Test
  @DisplayName("인증 토큰이 없거나 틀리거나 다른 이메일의 것이면 AUTH-014 이고 아무것도 저장하지 않는다")
  void signupRequiresOwnToken() throws Exception {
    String token = verified("users", EMAIL);

    assertError(signup("users", EMAIL, PHONE, null), 400, "AUTH-014");
    assertError(signup("users", EMAIL, PHONE, "wrong-token"), 400, "AUTH-014");
    assertError(signup("users", "other@devpay.com", PHONE, token), 400, "AUTH-014");

    assertThat(count("users")).isZero();
    assertThat(count("wallet")).isZero();
  }

  @Test
  @DisplayName("가입이 실패하면 인증은 남아 고친 값으로 다시 가입하고, 성공한 토큰은 다시 쓸 수 없다")
  void tokenSurvivesFailureAndIsUsedOnce() throws Exception {
    signup("users", "first@devpay.com", PHONE, verified("users", "first@devpay.com"))
        .andExpect(status().isCreated());
    String token = verified("users", EMAIL);

    assertError(signup("users", EMAIL, PHONE, token), 409, "AUTH-002");
    signup("users", EMAIL, "01088883002", token).andExpect(status().isCreated());

    assertError(signup("owners", EMAIL, "01088883002", token), 400, "AUTH-014");
  }

  @Test
  @DisplayName("점주 가입도 인증이 필요하고, 이미 쓰는 이메일에는 그 종류의 인증번호를 보내지 않는다")
  void ownerSignupAndDuplicateEmail() throws Exception {
    assertError(signup("owners", EMAIL, PHONE, null), 400, "AUTH-014");
    signup("users", EMAIL, PHONE, verified("users", EMAIL)).andExpect(status().isCreated());
    int sent = sentMails().size();

    assertError(sendCode("users", EMAIL), 409, "AUTH-001");
    assertThat(sentMails()).hasSize(sent);

    // 이용자와 점주는 같은 이메일을 쓸 수 있다
    signup("owners", EMAIL, PHONE, verified("owners", EMAIL)).andExpect(status().isCreated());
    assertThat(count("users")).isEqualTo(2);
  }

  @Test
  @DisplayName("인증번호는 5분이 지나면 쓸 수 없다")
  void codeExpires() throws Exception {
    sendCode("users", EMAIL).andExpect(status().isOk());
    String code = lastCode();
    clock.advance(Duration.ofMinutes(5));

    assertError(verifyCode(EMAIL, code), 400, "AUTH-011");
  }

  @Test
  @DisplayName("인증번호를 5번 틀리면 맞는 번호도 거절하고, 한 번 확인한 번호는 다시 쓸 수 없다")
  void attemptsAndSingleUse() throws Exception {
    sendCode("users", EMAIL).andExpect(status().isOk());
    String code = lastCode();
    String wrong = code.equals("000000") ? "000001" : "000000";
    for (int attempt = 0; attempt < 5; attempt++) {
      assertError(verifyCode(EMAIL, wrong), 400, "AUTH-011");
    }
    assertError(verifyCode(EMAIL, code), 400, "AUTH-011");

    clock.advance(Duration.ofMinutes(1));
    sendCode("users", EMAIL).andExpect(status().isOk());
    String fresh = lastCode();
    verifyCode(EMAIL, fresh).andExpect(status().isOk());
    assertError(verifyCode(EMAIL, fresh), 400, "AUTH-011");
    assertError(verifyCode("nobody@devpay.com", fresh), 400, "AUTH-011");
  }

  @Test
  @DisplayName("1분 안에는 다시 보내지 않고, 다시 보내도 이미 받은 인증 토큰은 쓸 수 있다")
  void resendLimitKeepsIssuedToken() throws Exception {
    String token = verified("users", EMAIL);

    assertError(sendCode("users", EMAIL), 409, "AUTH-012");
    clock.advance(Duration.ofMinutes(1));
    sendCode("users", EMAIL).andExpect(status().isOk());

    signup("users", EMAIL, PHONE, token).andExpect(status().isCreated());
  }

  @Test
  @DisplayName("인증 토큰은 30분이 지나면 쓸 수 없다")
  void tokenExpires() throws Exception {
    String token = verified("users", EMAIL);
    clock.advance(Duration.ofMinutes(30));

    assertError(signup("users", EMAIL, PHONE, token), 400, "AUTH-014");
  }

  @Test
  @DisplayName("메일을 보내지 못하면 AUTH-013 이고, 기록을 남기지 않아 바로 다시 요청할 수 있다")
  void mailFailure() throws Exception {
    doThrow(new MailSendException("연결 실패")).when(mailSender).send(any(MimeMessage.class));
    assertError(sendCode("users", EMAIL), 503, "AUTH-013");
    assertThat(count("signup_email_code")).isZero();

    doNothing().when(mailSender).send(any(MimeMessage.class));
    sendCode("users", EMAIL).andExpect(status().isOk());
  }

  @Test
  @DisplayName("같은 이메일의 첫 요청이 동시에 와도 메일은 한 번만 간다")
  void concurrentFirstSend() throws Exception {
    ExecutorService executor = Executors.newFixedThreadPool(2);
    CountDownLatch start = new CountDownLatch(1);
    try {
      List<Future<Object>> futures = new ArrayList<>();
      for (int i = 0; i < 2; i++) {
        futures.add(
            executor.submit(
                () -> {
                  start.await();
                  try {
                    emailCodes.send(EMAIL);
                    return "sent";
                  } catch (BusinessException e) {
                    return e.getErrorCode();
                  }
                }));
      }
      start.countDown();
      List<Object> results = new ArrayList<>();
      for (Future<Object> future : futures) {
        results.add(future.get(30, TimeUnit.SECONDS));
      }

      assertThat(results)
          .containsExactlyInAnyOrder("sent", AuthErrorCode.PIN_RESET_CODE_TOO_SOON);
      assertThat(sentMails()).hasSize(1);
    } finally {
      executor.shutdownNow();
    }
  }

  @Test
  @DisplayName("만료된 인증 기록만 지우고, 아직 쓸 수 있는 인증 토큰은 남긴다")
  void purgeExpired() throws Exception {
    sendCode("users", "unused@devpay.com").andExpect(status().isOk());
    verified("users", EMAIL);

    clock.advance(Duration.ofMinutes(5));
    assertThat(emailCodes.purgeExpired()).isOne();
    assertThat(column("email")).isEqualTo(EMAIL);

    clock.advance(Duration.ofMinutes(25));
    assertThat(emailCodes.purgeExpired()).isOne();
    assertThat(count("signup_email_code")).isZero();
  }

  @Test
  @DisplayName("이메일이나 인증번호의 형식이 틀리면 400 이고 메일이 가지 않는다")
  void invalidInput() throws Exception {
    assertError(sendCode("users", "not-an-email"), 400, "COM-001");
    assertError(verifyCode(EMAIL, "12345"), 400, "COM-001");
    assertThat(sentMails()).isEmpty();
  }

  private ResultActions sendCode(String path, String email) throws Exception {
    return postJson("/api/" + path + "/signup/code", "{\"email\": \"%s\"}".formatted(email));
  }

  private ResultActions verifyCode(String email, String code) throws Exception {
    return postJson(
        "/api/signup/code/verify",
        "{\"email\": \"%s\", \"code\": \"%s\"}".formatted(email, code));
  }

  private ResultActions signup(String path, String email, String phone, String token)
      throws Exception {
    String tokenField = token == null ? "" : ", \"emailToken\": \"%s\"".formatted(token);
    return postJson(
        "/api/" + path + "/signup",
        """
        {"name": "홍길동", "email": "%s", "password": "Password1!", "phone": "%s", "pin": "123456"%s}
        """
            .formatted(email, phone, tokenField));
  }

  private ResultActions postJson(String path, String body) throws Exception {
    return mockMvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(body));
  }

  private String verifiedToken(String email, String code) throws Exception {
    String body =
        verifyCode(email, code)
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return JsonPath.read(body, "$.data.emailToken");
  }

  // 인증번호를 받아 확인한 인증 토큰
  private String verified(String path, String email) throws Exception {
    sendCode(path, email).andExpect(status().isOk());
    return verifiedToken(email, lastCode());
  }

  private static void assertError(ResultActions result, int status, String code) throws Exception {
    result.andExpect(status().is(status)).andExpect(jsonPath("$.code").value(code));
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

  private String lastCode() throws MessagingException, IOException {
    MimeMessage mail = lastMail();
    mail.saveChanges();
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

  private int count(String table) {
    return jdbcTemplate.queryForObject("select count(*) from " + table, Integer.class);
  }

  private String column(String name) {
    return jdbcTemplate.queryForObject("select " + name + " from signup_email_code", String.class);
  }
}
