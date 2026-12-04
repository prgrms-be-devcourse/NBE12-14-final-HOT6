package com.back.nbe1214finalhot6.domain.auth;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.back.nbe1214finalhot6.support.IntegrationTest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

/** 필수 필드를 아예 빼고 보낸 요청이 서버 오류가 아니라 입력 오류로 거절되는지 확인한다. */
@IntegrationTest
@AutoConfigureMockMvc
class MissingFieldRequestTest {

  @Autowired MockMvc mockMvc;

  @ParameterizedTest(name = "{0} {1}")
  @CsvSource(
      delimiter = '|',
      textBlock =
          """
          /api/users/signup       | {"email":"a@devpay.com","password":"Password1!","phone":"01012345678","pin":"123456"}
          /api/users/signup/code  | {}
          /api/signup/code/verify | {"code":"123456"}
          /api/users/pin/unlock   | {"code":"123456","newPin":"654321"}
          """)
  @DisplayName("필수 필드가 빠진 요청은 400 COM-001 이다")
  void missingField(String path, String body) throws Exception {
    mockMvc
        .perform(post(path).contentType(MediaType.APPLICATION_JSON).content(body))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("COM-001"));
  }
}
