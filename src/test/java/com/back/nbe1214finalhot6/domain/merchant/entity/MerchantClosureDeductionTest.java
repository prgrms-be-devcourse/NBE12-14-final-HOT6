package com.back.nbe1214finalhot6.domain.merchant.entity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.back.nbe1214finalhot6.common.exception.BusinessException;
import com.back.nbe1214finalhot6.common.response.CommonErrorCode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class MerchantClosureDeductionTest {

  private static final LocalDate NOVEMBER = LocalDate.of(2026, 11, 1);
  private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 18, 0, 40);

  @Test
  @DisplayName("월초 날짜와 양수 금액이면 차감 기록을 만든다")
  void 정상_생성() {
    MerchantClosureDeduction deduction = MerchantClosureDeduction.create(1L, NOVEMBER, 5_000L, NOW);

    assertThat(deduction.getSettlementMonth()).isEqualTo(NOVEMBER);
    assertThat(deduction.getAmount()).isEqualTo(5_000L);
  }

  @ParameterizedTest(name = "금액 {0}원")
  @ValueSource(longs = {0L, -1L})
  @DisplayName("차감액이 0원 이하이면 만들 수 없다")
  void 영원이하_거절(long amount) {
    assertRejected(NOVEMBER, amount);
  }

  @Test
  @DisplayName("차감한 달이 1일이 아니면 만들 수 없다")
  void 월초가_아니면_거절() {
    assertRejected(LocalDate.of(2026, 11, 2), 5_000L);
  }

  private void assertRejected(LocalDate settlementMonth, long amount) {
    assertThatThrownBy(() -> MerchantClosureDeduction.create(1L, settlementMonth, amount, NOW))
        .isInstanceOfSatisfying(
            BusinessException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(CommonErrorCode.INVALID_REQUEST));
  }
}
