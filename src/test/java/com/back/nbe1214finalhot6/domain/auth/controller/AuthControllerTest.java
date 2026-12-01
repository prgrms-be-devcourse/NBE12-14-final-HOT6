package com.back.nbe1214finalhot6.domain.auth.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.back.nbe1214finalhot6.common.config.SecurityConfig;
import com.back.nbe1214finalhot6.common.exception.BusinessException;
import com.back.nbe1214finalhot6.domain.auth.dto.SignupRequest;
import com.back.nbe1214finalhot6.domain.auth.dto.SignupResponse;
import com.back.nbe1214finalhot6.domain.auth.entity.UserRole;
import com.back.nbe1214finalhot6.domain.auth.exception.AuthErrorCode;
import com.back.nbe1214finalhot6.domain.auth.jwt.JwtProvider;
import com.back.nbe1214finalhot6.domain.auth.service.AuthService;
import com.back.nbe1214finalhot6.domain.auth.service.TokenSessionService;
import com.back.nbe1214finalhot6.domain.auth.service.VerifiedSignupService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

// 인증 없이 호출해서 보안 설정(열린 경로)도 함께 확인한다.
@WebMvcTest(AuthController.class)
@Import(SecurityConfig.class)
class AuthControllerTest {

  private static final String VALID_BODY =
      """
      {"name": "홍길동", "email": "user@example.com", "password": "Password1!",
       "phone": "01012345678", "pin": "123456"}
      """;

  @Autowired private MockMvc mockMvc;
  @MockitoBean private JwtProvider jwtProvider; // 보안 설정이 토큰 검사에 쓴다
  @MockitoBean private AuthService authService;
  @MockitoBean private VerifiedSignupService signupService;
  @MockitoBean private TokenSessionService tokenSessionService;
  @MockitoBean private RefreshTokenCookie refreshTokenCookie;

  // 정상 요청이 인증 없이도 201 과 공통 응답 형식으로 내려가고, 해시가 응답에 없는지 확인
  @Test
  @DisplayName("정상 요청이면 인증 없이도 201 과 가입 결과를 반환한다")
  void signup_created() throws Exception {
    given(signupService.signup(any()))
        .willReturn(new SignupResponse(1L, "홍길동", "user@example.com", UserRole.USER));

    mockMvc
        .perform(
            post("/api/users/signup").contentType(MediaType.APPLICATION_JSON).content(VALID_BODY))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.success").value(true))
        .andExpect(jsonPath("$.data.id").value(1))
        .andExpect(jsonPath("$.data.name").value("홍길동"))
        .andExpect(jsonPath("$.data.email").value("user@example.com"))
        .andExpect(jsonPath("$.data.role").value("USER"))
        .andExpect(jsonPath("$.data.passwordHash").doesNotExist())
        .andExpect(jsonPath("$.data.pinHash").doesNotExist());
  }

  // 회원가입 시 이미 가입된 이메일이 있으면 409 에러 반환
  @Test
  @DisplayName("이메일이 중복이면 409 와 AUTH-001 을 반환한다")
  void duplicated_email() throws Exception {
    given(signupService.signup(any()))
        .willThrow(new BusinessException(AuthErrorCode.DUPLICATE_EMAIL));

    mockMvc
        .perform(
            post("/api/users/signup").contentType(MediaType.APPLICATION_JSON).content(VALID_BODY))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.success").value(false))
        .andExpect(jsonPath("$.code").value("AUTH-001"))
        .andExpect(jsonPath("$.message").value("이미 사용 중인 이메일입니다"));
  }

  // 회원가입 시 이미 가입된 전화번호가 있으면 409 에러 반환
  @Test
  @DisplayName("전화번호가 중복이면 409 와 AUTH-002 을 반환한다")
  void duplicated_phone() throws Exception {
    given(signupService.signup(any()))
        .willThrow(new BusinessException(AuthErrorCode.DUPLICATE_PHONE));

    mockMvc
        .perform(
            post("/api/users/signup").contentType(MediaType.APPLICATION_JSON).content(VALID_BODY))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.success").value(false))
        .andExpect(jsonPath("$.code").value("AUTH-002"))
        .andExpect(jsonPath("$.message").value("이미 사용 중인 전화번호입니다"));
  }

  // 이메일의 앞뒤 공백과 대문자는 JSON 변환 시점에 정리되어 @Email 검증을 통과하고, 서비스에는 정규화된 값 전달
  @Test
  @DisplayName("이메일에 공백과 대문자가 있어도 정규화되어 서비스에 전달된다")
  void signup_normalizesEmail() throws Exception {
    given(signupService.signup(any()))
        .willReturn(new SignupResponse(1L, "홍길동", "user@example.com", UserRole.USER));

    mockMvc
        .perform(
            post("/api/users/signup")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                    {"name": "홍길동", "email": " User@Example.COM ", "password": "Password1!",
                     "phone": "01012345678", "pin": "123456"}
                    """))
        .andExpect(status().isCreated());

    ArgumentCaptor<SignupRequest> captor = ArgumentCaptor.forClass(SignupRequest.class);
    verify(signupService).signup(captor.capture());
    assertThat(captor.getValue().email()).isEqualTo("user@example.com");
  }

  // 입력 검증 실패 케이스. 모두 400 과 COM-001 로 거절되고 서비스 호출 없음

  @ParameterizedTest
  @ValueSource(strings = {"", "   "})
  @DisplayName("이름이 비어 있으면 400")
  void invalid_name(String name) throws Exception {
    expectBadRequest(
        body(name, "user@example.com", "Password1!", "01012345678", "123456"), "name");
  }

  @ParameterizedTest
  @ValueSource(strings = {"not-an-email", "user@", "@example.com", "   "})
  @DisplayName("이메일 형식이 틀리면 400")
  void invalid_email(String email) throws Exception {
    expectBadRequest(body("홍길동", email, "Password1!", "01012345678", "123456"), "email");
  }

  // 짧음, 특수문자 없음, 숫자 없음, 영문 없음, 공백 포함, 허용되지 않은 특수문자($)
  @ParameterizedTest
  @ValueSource(
      strings = {"Pw1!", "password1", "Password!", "12345678!", "Pass word1!", "Password1$"})
  @DisplayName("비밀번호 규칙을 어기면 400")
  void invalid_password(String password) throws Exception {
    expectBadRequest(
        body("홍길동", "user@example.com", password, "01012345678", "123456"), "password");
  }

  // 하이픈 포함, 02 로 시작, 너무 짧음, 너무 김, 숫자가 아님
  @ParameterizedTest
  @ValueSource(
      strings = {"010-1234-5678", "0212345678", "0101234", "010123456789", "abcdefghijk"})
  @DisplayName("전화번호 형식이 틀리면 400")
  void invalid_phone(String phone) throws Exception {
    expectBadRequest(
        body("홍길동", "user@example.com", "Password1!", phone, "123456"), "phone");
  }

  @ParameterizedTest
  @ValueSource(strings = {"12345", "1234567", "12345a", "   "})
  @DisplayName("PIN 이 6자리 숫자가 아니면 400")
  void invalid_pin(String pin) throws Exception {
    expectBadRequest(
        body("홍길동", "user@example.com", "Password1!", "01012345678", pin), "pin");
  }

  // 반각·전각 숫자와 로마 숫자 문자까지, 이름의 어느 위치에 있어도 거절
  @ParameterizedTest
  @ValueSource(strings = {"홍길동1", "1홍길동", "홍2동", "12345", "홍길동１", "헨리Ⅷ"})
  @DisplayName("이름에 숫자가 있으면 400")
  void invalid_nameWithNumber(String name) throws Exception {
    expectInvalidName(name);
  }

  // 연속한 공백, 전각 공백(U+3000), 줄 바꿈 없는 공백(U+00A0), 탭은 거절
  @ParameterizedTest
  @ValueSource(strings = {"John  Smith", "홍\u3000길동", "홍\u00a0길동", "홍\\t길동", "   "})
  @DisplayName("단어 사이 한 칸이 아닌 공백이나 공백뿐인 이름은 400")
  void invalid_nameWithWrongSpace(String name) throws Exception {
    expectInvalidName(name);
  }

  // 기호, 악센트 문자, 한글·영문이 아닌 문자, 전각 영문, 완성되지 않은 낱자
  @ParameterizedTest
  @ValueSource(
      strings = {
        "Anne-Marie", "O'Brien", "J.Smith", "홍길동!", "홍_길동", "José", "Zoë", "山田太郎", "Ｊohn", "ㅎㄱㄷ", "홍길ㄷ"
      })
  @DisplayName("이름에 한글과 영문이 아닌 문자가 있으면 400")
  void invalid_nameWithOtherCharacter(String name) throws Exception {
    expectInvalidName(name);
  }

  @ParameterizedTest
  @ValueSource(strings = {"홍Gildong", "Gildong홍", "홍 Gildong", "John 홍"})
  @DisplayName("한글과 영문을 섞은 이름은 400")
  void invalid_nameMixed(String name) throws Exception {
    expectInvalidName(name);
  }

  @ParameterizedTest
  @ValueSource(strings = {"홍 길동", "남궁 민수"})
  @DisplayName("한글 이름에 띄어쓰기가 있으면 400")
  void invalid_koreanNameWithSpace(String name) throws Exception {
    expectInvalidName(name);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"홍길동", "남궁민수", "뷁", "JohnSmith", "John Smith", "Martin Luther King", " 홍길동 "})
  @DisplayName("한글만 또는 영문(단어 사이 공백 포함)으로 된 이름은 검증을 통과한다")
  void valid_name(String name) throws Exception {
    mockMvc
        .perform(
            post("/api/users/signup")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(name, "user@example.com", "Password1!", "01012345678", "123456")))
        .andExpect(status().is2xxSuccessful());

    verify(signupService).signup(any());
  }

  private void expectInvalidName(String name) throws Exception {
    expectBadRequest(
        body(name, "user@example.com", "Password1!", "01012345678", "123456"), "name");
  }

  // 길이 제한(이름 100자, 이메일 100자, 비밀번호 15자)을 넘으면 거절되는지 확인
  @Test
  @DisplayName("길이 제한을 넘으면 400 (이름 101자, 이메일 101자, 비밀번호 16자)")
  void invalid_tooLong() throws Exception {
    expectBadRequest(
        body("가".repeat(101), "user@example.com", "Password1!", "01012345678", "123456"), "name");
    expectBadRequest(
        body("홍길동", "a".repeat(95) + "@b.com", "Password1!", "01012345678", "123456"), "email");
    expectBadRequest(
        body("홍길동", "user@example.com", "Password1!Passwo", "01012345678", "123456"),
        "password");
  }

  // 필드가 아예 빠져도(null) @NotBlank 로 걸러지는지 확인
  @Test
  @DisplayName("필수 필드가 빠지면 400")
  void invalid_missingField() throws Exception {
    expectBadRequest(
        """
        {"name": "홍길동", "email": "user@example.com", "password": "Password1!",
         "phone": "01012345678"}
        """,
        "pin");
  }

  // JSON 자체가 깨져 있으면 400 과 COM-001 로 거절되는지 확인
  @Test
  @DisplayName("JSON 형식이 깨져 있으면 400")
  void invalid_malformedJson() throws Exception {
    mockMvc
        .perform(post("/api/users/signup").contentType(MediaType.APPLICATION_JSON).content("{"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.success").value(false))
        .andExpect(jsonPath("$.code").value("COM-001"));

    verify(signupService, never()).signup(any());
  }

  private String body(String name, String email, String password, String phone, String pin) {
    return """
        {"name": "%s", "email": "%s", "password": "%s", "phone": "%s", "pin": "%s"}
        """
        .formatted(name, email, password, phone, pin);
  }

  // 검증 실패는 공통 응답 형식(COM-001)으로 내려가고, 메시지에 실패한 필드명 포함
  private void expectBadRequest(String body, String field) throws Exception {
    mockMvc
        .perform(post("/api/users/signup").contentType(MediaType.APPLICATION_JSON).content(body))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.success").value(false))
        .andExpect(jsonPath("$.code").value("COM-001"))
        .andExpect(jsonPath("$.message").value(containsString(field + ":")));

    verify(signupService, never()).signup(any());
  }
}
