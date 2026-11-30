package com.back.nbe1214finalhot6.domain.merchant.dto;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class MerchantRegisterRequestTest {

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = {" ", "   ", "\t"})
  @DisplayName("증빙 값이 없거나 비어 있거나 공백뿐이면 적립 대상이 아니다")
  void 증빙이_없으면_적립_제외(String revenueProof) {
    MerchantRegisterRequest request = new MerchantRegisterRequest("가게", "인천광역시 남동구 1", revenueProof);

    assertThat(request.resolveCashbackEligible()).isFalse();
  }

  @Test
  @DisplayName("증빙 값이 있으면 적립 대상이다")
  void 증빙이_있으면_적립_대상() {
    MerchantRegisterRequest request =
        new MerchantRegisterRequest("가게", "인천광역시 남동구 1", "revenue-proof.pdf");

    assertThat(request.resolveCashbackEligible()).isTrue();
  }
}
