package com.back.nbe1214finalhot6.domain.auth.dto;

import static org.assertj.core.api.Assertions.assertThat;

import com.back.nbe1214finalhot6.domain.auth.service.PinResetCodeService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 객체가 로그에 찍혀도 간편비밀번호와 인증번호 해시가 남지 않는지 확인한다. */
class SecretToStringTest {

  @Test
  @DisplayName("간편비밀번호를 담은 요청은 문자열로 바꿔도 값이 보이지 않는다")
  void pinHidden() {
    assertThat(new PinVerifyRequest("135790").toString()).doesNotContain("135790");
    assertThat(new OwnerWithdrawalRequest("246801").toString()).doesNotContain("246801");
  }

  @Test
  @DisplayName("확인을 통과한 인증번호는 문자열로 바꿔도 해시가 보이지 않는다")
  void codeHashHidden() {
    assertThat(new PinResetCodeService.Matched(1L, "secret-hash").toString())
        .doesNotContain("secret-hash");
  }
}
