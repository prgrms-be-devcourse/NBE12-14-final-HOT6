package com.back.nbe1214finalhot6.domain.auth.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.back.nbe1214finalhot6.common.exception.BusinessException;
import com.back.nbe1214finalhot6.common.response.ErrorCode;
import com.back.nbe1214finalhot6.domain.auth.entity.PinResetCode;
import com.back.nbe1214finalhot6.domain.auth.entity.User;
import com.back.nbe1214finalhot6.domain.auth.entity.UserRole;
import com.back.nbe1214finalhot6.domain.auth.exception.AuthErrorCode;
import com.back.nbe1214finalhot6.domain.auth.repository.PinResetCodeRepository;
import com.back.nbe1214finalhot6.domain.auth.repository.UserRepository;
import com.back.nbe1214finalhot6.domain.wallet.repository.WalletRepository;
import com.back.nbe1214finalhot6.support.IntegrationTest;
import com.back.nbe1214finalhot6.support.MutableClock;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.Session;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import java.io.IOException;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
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
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.stubbing.Answer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;

/** 인증번호의 발송·확인·사용을 실제 DB 로 확인한다. 메일 서버만 가짜다. */
@IntegrationTest
@TestPropertySource(
    properties = {"spring.mail.username=sender@devpay.test", "spring.mail.password=test-password"})
@ExtendWith(OutputCaptureExtension.class)
class PinResetCodeServiceTest {

  private static final String EMAIL = "user@devpay.com";
  private static final Pattern CODE = Pattern.compile("인증번호: (\\d{6})");

  @Autowired PinResetCodeService codes;
  @MockitoSpyBean PinResetCodeRepository pinResetCodeRepository;
  @Autowired UserRepository userRepository;
  @Autowired WalletRepository walletRepository;
  @Autowired MutableClock clock;
  @Autowired TransactionTemplate transactionTemplate;
  @MockitoBean JavaMailSender mailSender;
  @MockitoSpyBean PasswordEncoder passwordEncoder;

  private Long userId;

  @BeforeEach
  void setUp() {
    cleanUp();
    userId = saveUser(EMAIL, "01022220001");
    // 가짜 발송기도 빈 메일 객체는 만들어 줘야 한다
    when(mailSender.createMimeMessage()).thenAnswer(call -> new MimeMessage((Session) null));
  }

  @AfterEach
  void cleanUp() {
    pinResetCodeRepository.deleteAll();
    walletRepository.deleteAll();
    userRepository.deleteAll();
  }

  @Test
  @DisplayName("보내면 6자리 번호가 메일로 가고, DB 에는 원문이 아닌 BCrypt 해시만 5분짜리로 저장된다")
  void send_mailsCodeAndStoresHashOnly() throws Exception {
    codes.send(userId, EMAIL);

    MimeMessage mail = sentMails().get(0);
    InternetAddress from = (InternetAddress) mail.getFrom()[0];
    assertThat(from.getPersonal()).isEqualTo("DevPay");
    assertThat(from.getAddress()).isEqualTo("sender@devpay.test");
    assertThat(mail.getRecipients(Message.RecipientType.TO))
        .containsExactly(new InternetAddress(EMAIL));
    assertThat(mail.getSubject()).contains("인증번호");
    assertThat(bodyOf(mail, "text/plain")).contains("5분");
    String code = codeIn(mail);
    // HTML 에도 같은 번호와 유효 시간이 들어가고, 채우지 않은 자리가 남지 않는다
    assertThat(bodyOf(mail, "text/html"))
        .contains(">" + code + "</p>")
        .contains("5분 안에 입력해 주세요")
        .contains("DevPay")
        .doesNotContain("{{");

    PinResetCode saved = savedCode();
    assertThat(saved.getCodeHash()).startsWith("$2").doesNotContain(code);
    assertThat(passwordEncoder.matches(code, saved.getCodeHash())).isTrue();
    assertThat(saved.getSentAt()).isEqualTo(LocalDateTime.now(clock));
    assertThat(saved.getExpiresAt()).isEqualTo(saved.getSentAt().plusMinutes(5));
    assertThat(saved.getAttemptCount()).isZero();
    assertThat(saved.getUsedAt()).isNull();
  }

  @Test
  @DisplayName("맞는 번호는 확인되고, 사용 처리하면 다시 쓸 수 없다")
  void checkAndConsume_onlyOnce() {
    String code = send(userId);

    PinResetCodeService.Matched matched = codes.check(userId, code);
    assertThat(savedCode().getUsedAt()).isNull(); // 확인만으로는 사용 처리되지 않는다
    consume(matched);

    assertThat(savedCode().getUsedAt()).isEqualTo(LocalDateTime.now(clock));
    assertInvalid(() -> codes.check(userId, code));
    assertInvalid(() -> consume(matched));
  }

  @Test
  @DisplayName("틀린 번호와 보낸 적 없는 회원은 AUTH-011 이다")
  void check_wrongOrMissing() {
    String code = send(userId);
    Long other = saveUser("other@devpay.com", "01022220002");

    assertInvalid(() -> codes.check(userId, wrongOf(code)));
    assertInvalid(() -> codes.check(other, code)); // 다른 회원의 번호로는 통과하지 못한다
  }

  @Test
  @DisplayName("5분이 되기 직전까지는 쓸 수 있고, 5분이 지나면 AUTH-011 이다")
  void check_expires() {
    String code = send(userId);

    clock.advance(Duration.ofMinutes(5).minusSeconds(1));
    PinResetCodeService.Matched matched = codes.check(userId, code);

    clock.advance(Duration.ofSeconds(1));
    assertInvalid(() -> codes.check(userId, code));
    assertInvalid(() -> consume(matched)); // 확인한 뒤에 만료돼도 쓸 수 없다
  }

  @Test
  @DisplayName("5번째까지는 맞으면 통과하고, 5번 틀리면 맞는 번호도 거절한다")
  void check_discardedAfterFiveFailures() {
    String code = send(userId);
    for (int i = 0; i < 4; i++) {
      assertInvalid(() -> codes.check(userId, wrongOf(code)));
    }
    assertThat(codes.check(userId, code)).isNotNull(); // 5번째

    clock.advance(Duration.ofMinutes(1));
    String next = send(userId);
    for (int i = 0; i < 5; i++) {
      assertInvalid(() -> codes.check(userId, wrongOf(next)));
    }

    assertInvalid(() -> codes.check(userId, next));
    assertThat(savedCode().getAttemptCount()).isEqualTo(5);
  }

  @Test
  @DisplayName("동시에 20번 틀려도 5번만 비교하고, 그 뒤에는 맞는 번호도 거절한다")
  void check_concurrentAttemptsStopAtFive() throws Exception {
    String code = send(userId);
    clearInvocations(passwordEncoder);

    List<Throwable> failures = runConcurrently(20, () -> codes.check(userId, wrongOf(code)));

    assertThat(failures).hasSize(20).allSatisfy(e -> assertErrorCode(e, INVALID));
    assertThat(
            mockingDetails(passwordEncoder).getInvocations().stream()
                .filter(call -> call.getMethod().getName().equals("matches"))
                .count())
        .isEqualTo(5);
    assertThat(savedCode().getAttemptCount()).isEqualTo(5);
    assertInvalid(() -> codes.check(userId, code));
  }

  @Test
  @DisplayName("1분 안에 다시 요청하면 AUTH-012 이고 메일이 가지 않으며 이전 번호가 그대로다")
  void send_tooSoon() {
    String code = send(userId);

    clock.advance(Duration.ofSeconds(59));
    assertError(() -> codes.send(userId, EMAIL), AuthErrorCode.PIN_RESET_CODE_TOO_SOON);

    assertThat(sentMails()).hasSize(1);
    assertThat(codes.check(userId, code)).isNotNull();
  }

  @Test
  @DisplayName("1분 뒤에 다시 보내면 이전 번호는 못 쓰고 확인 횟수도 처음부터다")
  void send_replacesPreviousCode() {
    String first = send(userId);
    PinResetCodeService.Matched old = codes.check(userId, first);
    clock.advance(Duration.ofMinutes(1));

    String second = send(userId);

    assertThat(pinResetCodeRepository.count()).isEqualTo(1);
    assertThat(savedCode().getAttemptCount()).isZero();
    assertInvalid(() -> consume(old)); // 확인해 둔 이전 번호도 쓸 수 없다
    if (!first.equals(second)) {
      assertInvalid(() -> codes.check(userId, first));
    }
    assertThat(codes.check(userId, second)).isNotNull();
  }

  @Test
  @DisplayName("다 틀렸거나 사용한 번호도 보낸 지 1분이 안 됐으면 다시 보내지 않는다")
  void send_intervalAppliesToDiscardedAndUsedCodes() {
    String code = send(userId);
    for (int i = 0; i < 5; i++) {
      assertInvalid(() -> codes.check(userId, wrongOf(code)));
    }
    assertError(() -> codes.send(userId, EMAIL), AuthErrorCode.PIN_RESET_CODE_TOO_SOON);

    clock.advance(Duration.ofMinutes(1));
    consume(codes.check(userId, send(userId)));
    assertError(() -> codes.send(userId, EMAIL), AuthErrorCode.PIN_RESET_CODE_TOO_SOON);
  }

  @Test
  @DisplayName("같은 회원의 요청 두 개가 겹쳐도 메일은 한 통만 간다")
  void send_concurrentRequestsMailOnce() throws Exception {
    pauseAfterRead(new CountDownLatch(2));

    List<Throwable> failures =
        runConcurrently(
            2,
            () -> {
              codes.send(userId, EMAIL);
              return null;
            });

    assertThat(failures)
        .singleElement()
        .satisfies(e -> assertErrorCode(e, AuthErrorCode.PIN_RESET_CODE_TOO_SOON));
    assertThat(sentMails()).hasSize(1);
  }

  @Test
  @DisplayName("같은 번호를 동시에 사용해도 하나만 통과한다")
  void consume_concurrentOnlyOne() throws Exception {
    PinResetCodeService.Matched matched = codes.check(userId, send(userId));

    List<Throwable> failures =
        runConcurrently(
            8,
            () -> {
              consume(matched);
              return null;
            });

    assertThat(failures).hasSize(7).allSatisfy(e -> assertErrorCode(e, INVALID));
  }

  @Test
  @DisplayName("발송에 실패하면 AUTH-013 이고 번호를 남기지 않아 바로 다시 요청할 수 있다")
  void send_mailFailureRemovesCode() {
    failMailWith(new MailSendException("550 " + EMAIL));

    assertError(() -> codes.send(userId, EMAIL), AuthErrorCode.PIN_RESET_MAIL_FAILED);
    assertThat(pinResetCodeRepository.count()).isZero();

    assertError(() -> codes.send(userId, EMAIL), AuthErrorCode.PIN_RESET_MAIL_FAILED);
    verify(mailSender, times(2)).send(any(MimeMessage.class));
  }

  @Test
  @DisplayName("발송 중 예상하지 못한 예외가 나도 번호를 남기지 않는다")
  void send_unexpectedFailureRemovesCode() {
    failMailWith(new IllegalStateException("boom"));

    assertThatThrownBy(() -> codes.send(userId, EMAIL)).isInstanceOf(IllegalStateException.class);

    assertThat(pinResetCodeRepository.count()).isZero();
  }

  @Test
  @DisplayName("인증번호와 받는 사람 주소는 발송에 실패해도 로그에 남지 않는다")
  void send_doesNotLogCodeOrAddress(CapturedOutput output) {
    failMailWith(new MailSendException("550 " + EMAIL));

    assertError(() -> codes.send(userId, EMAIL), AuthErrorCode.PIN_RESET_MAIL_FAILED);

    String code = codeIn(sentMails().get(0));
    assertThat(output.getAll())
        .contains("인증 메일 발송 실패: MailSendException")
        .doesNotContain("인증번호: ")
        .doesNotContain(EMAIL)
        .doesNotContainPattern("(?<![0-9])" + code + "(?![0-9])");
  }

  @Test
  @DisplayName("지우는 것은 보내지 못한 번호뿐이다. 그 사이 바뀐 번호는 남는다")
  void deleteUnsent_keepsNewerCode() {
    String code = send(userId);

    transactionTemplate.executeWithoutResult(
        status -> pinResetCodeRepository.deleteUnsent(userId, "other-hash"));

    assertThat(codes.check(userId, code)).isNotNull();
  }

  @Test
  @DisplayName("사용 처리는 호출한 쪽의 작업이 실패하면 함께 취소돼 같은 번호를 다시 쓸 수 있다")
  void consume_rollsBackWithCaller() {
    String code = send(userId);
    PinResetCodeService.Matched matched = codes.check(userId, code);

    assertThatThrownBy(
            () ->
                transactionTemplate.executeWithoutResult(
                    status -> {
                      codes.consume(matched);
                      throw new IllegalStateException("간편비밀번호 변경 실패");
                    }))
        .isInstanceOf(IllegalStateException.class);

    assertThat(savedCode().getUsedAt()).isNull();
    consume(codes.check(userId, code));
  }

  @Test
  @DisplayName("보내기와 확인은 트랜잭션 안에서, 사용 처리는 트랜잭션 밖에서 부를 수 없다")
  void transactionBoundaries() {
    assertThatThrownBy(
            () ->
                transactionTemplate.executeWithoutResult(status -> codes.send(userId, EMAIL)))
        .isInstanceOf(IllegalTransactionStateException.class);
    assertThatThrownBy(
            () ->
                transactionTemplate.executeWithoutResult(
                    status -> codes.check(userId, "000000")))
        .isInstanceOf(IllegalTransactionStateException.class);
    assertThatThrownBy(() -> codes.consume(new PinResetCodeService.Matched(1L, "hash")))
        .isInstanceOf(IllegalTransactionStateException.class);
    verify(mailSender, never()).send(any(MimeMessage.class));
  }

  private static final AuthErrorCode INVALID = AuthErrorCode.INVALID_PIN_RESET_CODE;

  // 저장된 번호를 읽은 직후에 다른 요청도 읽을 때까지(최대 1초) 멈춰 두 요청을 겹친다. 잠금이 있으면 두 번째 요청은 읽기 전에 기다린다.
  // 저장소는 프록시라 실제 동작은 spy 의 기본 응답에 맡긴다
  @SuppressWarnings("unchecked")
  private void pauseAfterRead(CountDownLatch bothRead) {
    Answer<Object> real =
        (Answer<Object>)
            mockingDetails(pinResetCodeRepository).getMockCreationSettings().getDefaultAnswer();
    doAnswer(
            invocation -> {
              Object result = real.answer(invocation);
              bothRead.countDown();
              bothRead.await(1, TimeUnit.SECONDS);
              return result;
            })
        .when(pinResetCodeRepository)
        .findByUserId(anyLong());
  }

  private Long saveUser(String email, String phone) {
    return userRepository
        .save(
            User.create(
                "홍길동",
                email,
                phone,
                passwordEncoder.encode("password1!"),
                passwordEncoder.encode("123456"),
                UserRole.USER))
        .getId();
  }

  // 새 번호를 보내고, 가짜 메일 서버가 받은 본문에서 번호를 꺼낸다
  private String send(Long id) {
    codes.send(id, EMAIL);
    List<MimeMessage> mails = sentMails();
    return codeIn(mails.get(mails.size() - 1));
  }

  private void failMailWith(RuntimeException failure) {
    doThrow(failure).when(mailSender).send(any(MimeMessage.class));
  }

  private List<MimeMessage> sentMails() {
    ArgumentCaptor<MimeMessage> captor = ArgumentCaptor.forClass(MimeMessage.class);
    verify(mailSender, atLeast(0)).send(captor.capture());
    return captor.getAllValues();
  }

  private static String codeIn(MimeMessage mail) {
    Matcher matcher = CODE.matcher(bodyOf(mail, "text/plain"));
    assertThat(matcher.find()).isTrue();
    return matcher.group(1);
  }

  // 메일에서 해당 형식의 본문을 꺼낸다
  private static String bodyOf(MimeMessage mail, String mimeType) {
    try {
      mail.saveChanges(); // 각 부분의 Content-Type 은 보내기 직전에 채워진다. 가짜 발송기라 여기서 채운다
      String body = findBody(mail, mimeType);
      assertThat(body).as(mimeType + " 본문").isNotNull();
      return body;
    } catch (MessagingException | IOException e) {
      throw new AssertionError("메일 본문을 읽을 수 없다", e);
    }
  }

  // 메일은 본문이 겹겹이 들어 있어 안쪽까지 찾는다
  private static String findBody(Part part, String mimeType)
      throws MessagingException, IOException {
    if (part.isMimeType(mimeType)) {
      return (String) part.getContent();
    }
    if (part.getContent() instanceof Multipart parts) {
      for (int i = 0; i < parts.getCount(); i++) {
        String found = findBody(parts.getBodyPart(i), mimeType);
        if (found != null) {
          return found;
        }
      }
    }
    return null;
  }

  private static String wrongOf(String code) {
    return code.equals("000000") ? "000001" : "000000";
  }

  private PinResetCode savedCode() {
    return pinResetCodeRepository.findByUserId(userId).orElseThrow();
  }

  private void consume(PinResetCodeService.Matched matched) {
    transactionTemplate.executeWithoutResult(status -> codes.consume(matched));
  }

  private static void assertInvalid(Runnable action) {
    assertError(action, INVALID);
  }

  private static void assertError(Runnable action, ErrorCode expected) {
    assertThatThrownBy(action::run).satisfies(e -> assertErrorCode(e, expected));
  }

  private static void assertErrorCode(Throwable e, ErrorCode expected) {
    assertThat(e)
        .isInstanceOfSatisfying(
            BusinessException.class,
            business -> assertThat(business.getErrorCode()).isEqualTo(expected));
  }

  // 같은 작업을 동시에 시작해 실패한 요청의 예외를 모은다
  private static List<Throwable> runConcurrently(int count, Callable<?> task) throws Exception {
    ExecutorService executor = Executors.newFixedThreadPool(count);
    CountDownLatch start = new CountDownLatch(1);
    try {
      List<Future<?>> futures = new ArrayList<>();
      for (int i = 0; i < count; i++) {
        futures.add(
            executor.submit(
                () -> {
                  start.await();
                  return task.call();
                }));
      }
      start.countDown();
      List<Throwable> failures = new ArrayList<>();
      for (Future<?> future : futures) {
        try {
          future.get(60, TimeUnit.SECONDS);
        } catch (ExecutionException e) {
          failures.add(e.getCause());
        }
      }
      return failures;
    } finally {
      executor.shutdownNow();
    }
  }
}
