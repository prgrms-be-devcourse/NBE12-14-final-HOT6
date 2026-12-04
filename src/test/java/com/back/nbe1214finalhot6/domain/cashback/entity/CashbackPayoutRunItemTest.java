package com.back.nbe1214finalhot6.domain.cashback.entity;

import static org.assertj.core.api.Assertions.assertThat;

import com.back.nbe1214finalhot6.domain.cashback.dto.CashbackExclusionReason;
import java.time.LocalDateTime;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class CashbackPayoutRunItemTest {

  private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 1, 10, 0);

  private CashbackEarning earning() {
    CashbackEarning earning =
        CashbackEarning.excluded(10L, 20L, 1_000L, NOW, CashbackExclusionReason.NOT_ELIGIBLE, NOW);
    ReflectionTestUtils.setField(earning, "id", 30L);
    return earning;
  }

  // 목적: 실행 시점의 적립 값을 복사하고, 안내 문구가 없거나 짧으면 그대로 두는지 확인한다.
  @Test
  @DisplayName("적립 값을 복사하고 짧은 문구는 그대로 둔다")
  void of_copiesAndKeepsShortMessage() {
    CashbackPayoutRunItem none =
        CashbackPayoutRunItem.of(1L, earning(), PayoutItemResult.PAID, null, null);
    CashbackPayoutRunItem shortMessage =
        CashbackPayoutRunItem.of(1L, earning(), PayoutItemResult.FAILED, "WAL-001", "지갑 없음");

    assertThat(none.getEarningId()).isEqualTo(30L);
    assertThat(none.getPaymentId()).isEqualTo(10L);
    assertThat(none.getWalletId()).isEqualTo(20L);
    assertThat(none.getErrorMessage()).isNull();
    assertThat(shortMessage.getErrorMessage()).isEqualTo("지갑 없음");
  }

  // 목적: 200자를 넘는 실패 문구는 컬럼 길이에 맞게 잘라 저장하는지 확인한다.
  @Test
  @DisplayName("200자를 넘는 안내 문구는 200자로 자른다")
  void of_truncatesLongMessage() {
    CashbackPayoutRunItem item =
        CashbackPayoutRunItem.of(1L, earning(), PayoutItemResult.FAILED, "ERR", "가".repeat(250));

    assertThat(item.getErrorMessage()).hasSize(200);
  }
}
