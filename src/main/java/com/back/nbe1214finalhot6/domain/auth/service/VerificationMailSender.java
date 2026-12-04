package com.back.nbe1214finalhot6.domain.auth.service;

import com.back.nbe1214finalhot6.common.exception.BusinessException;
import com.back.nbe1214finalhot6.domain.auth.entity.PinResetCode;
import com.back.nbe1214finalhot6.domain.auth.entity.SignupEmailCode;
import com.back.nbe1214finalhot6.domain.auth.exception.AuthErrorCode;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.io.UnsupportedEncodingException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mail.MailException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;

/**
 * 인증번호 메일을 보낸다(SMTP). 계정(`MAIL_USERNAME`, `MAIL_PASSWORD`)이 없어도 서버는 시작하고, 보낼 때만 AUTH-013 이 된다.
 *
 * <p>메일은 HTML 과 글자 두 가지를 함께 보낸다. HTML 을 보여 주지 못하는 메일 앱에서는 글자 버전이 보인다.
 *
 * <p>로그에는 실패한 예외의 종류만 남긴다. 예외 메시지에는 받는 사람 주소가 들어갈 수 있고, 메일 본문에는 인증번호가 있다.
 */
@Slf4j
@Component
class VerificationMailSender {

  /** 인증번호를 보내는 이유. 제목, 안내 문장, 안내하는 유효 시간이 다르다. */
  @RequiredArgsConstructor
  enum Purpose {
    PIN_RESET(
        "[DevPay] 간편비밀번호 재설정 인증번호",
        "간편비밀번호를 다시 정하려면 아래 인증번호를 입력해 주세요.",
        "간편비밀번호를 다시 정하기 위한 인증번호입니다.",
        PinResetCode.VALIDITY),
    SIGNUP(
        "[DevPay] 회원가입 인증번호",
        "회원가입을 계속하려면 아래 인증번호를 입력해 주세요.",
        "회원가입을 위한 인증번호입니다.",
        SignupEmailCode.VALIDITY);

    private final String subject;
    private final String guide; // HTML 메일의 안내 문장
    private final String intro; // 글자 버전의 첫 문장
    private final Duration validity;
  }

  private static final String SENDER_NAME = "DevPay"; // 받은편지함에 보이는 보낸 사람 이름

  // HTML 메일 양식. 값이 들어갈 자리는 {{guide}}, {{code}}, {{minutes}} 다
  private static final String HTML_TEMPLATE_PATH = "mail/verification-code.html";

  // 글자 버전. HTML 양식의 문구를 바꾸면 여기도 맞춘다
  private static final String PLAIN_TEXT =
      """
      %s

      인증번호: %s

      %s분 안에 입력해 주세요. 직접 요청하지 않았다면 이 메일을 무시해 주세요.
      """;

  // 스프링이 application.yaml 의 spring.mail 설정(서버 주소, TLS, 제한 시간)으로 만들어 주는 발송기
  private final JavaMailSender mailSender;
  private final String username; // 보내는 Gmail 주소
  private final String password; // 앱 비밀번호. 설정됐는지만 확인하고 로그에 남기지 않는다
  private final String htmlTemplate;

  // 설정이 없으면 빈 문자열이 들어온다(`:` 뒤가 기본값)
  VerificationMailSender(
      JavaMailSender mailSender,
      @Value("${spring.mail.username:}") String username,
      @Value("${spring.mail.password:}") String password) {
    this.mailSender = mailSender;
    this.username = username;
    this.password = password;
    // 서버가 시작할 때 한 번 읽는다. 파일이 없으면 보낼 때가 아니라 시작할 때 알 수 있다
    this.htmlTemplate = readTemplate();
  }

  /** 메일 계정이 설정돼 있지 않으면 AUTH-013. 인증번호를 만들기 전에 먼저 확인한다. */
  void requireConfigured() {
    if (username.isBlank() || password.isBlank()) {
      log.warn("MAIL_USERNAME, MAIL_PASSWORD 가 없어 인증 메일을 보낼 수 없습니다");
      throw new BusinessException(AuthErrorCode.PIN_RESET_MAIL_FAILED);
    }
  }

  /** 받는 사람에게 인증번호를 보낸다. 실패하면 AUTH-013. */
  void send(String to, String code, Purpose purpose) {
    // 안내하는 유효 시간은 저장 규칙의 값을 그대로 써서 어긋나지 않게 한다
    String minutes = String.valueOf(purpose.validity.toMinutes());
    String text = PLAIN_TEXT.formatted(purpose.intro, code, minutes);
    // 넣는 값은 서버가 정한 문장과 숫자뿐이라 HTML 로 바꿔 쓰는 처리(escape)가 필요 없다
    String html =
        htmlTemplate
            .replace("{{guide}}", purpose.guide)
            .replace("{{code}}", code)
            .replace("{{minutes}}", minutes);
    try {
      MimeMessage message = mailSender.createMimeMessage();
      // true: 본문을 여러 개 담는 메일(multipart). 한글이 깨지지 않게 UTF-8 로 쓴다
      MimeMessageHelper helper = new MimeMessageHelper(message, true, "UTF-8");
      helper.setFrom(username, SENDER_NAME); // 주소는 로그인한 계정이어야 한다
      helper.setTo(to);
      helper.setSubject(purpose.subject);
      helper.setText(text, html); // 첫째가 글자 버전, 둘째가 HTML 버전
      mailSender.send(message); // 제한 시간(5초)을 넘기면 MailException 이 난다
    } catch (MailException | MessagingException | UnsupportedEncodingException e) {
      // 연결 실패, 인증 실패, 시간 초과, 메일을 만들지 못한 경우를 모두 같은 응답으로 바꾼다
      log.warn("인증 메일 발송 실패: {}", e.getClass().getSimpleName());
      throw new BusinessException(AuthErrorCode.PIN_RESET_MAIL_FAILED);
    }
  }

  private static String readTemplate() {
    try {
      return new ClassPathResource(HTML_TEMPLATE_PATH).getContentAsString(StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException("메일 양식을 읽을 수 없습니다: " + HTML_TEMPLATE_PATH, e);
    }
  }
}
