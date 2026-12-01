package com.back.nbe1214finalhot6.domain.merchant.scheduler;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.back.nbe1214finalhot6.domain.merchant.dto.ClosureSettlementRunResult;
import com.back.nbe1214finalhot6.domain.merchant.service.MerchantClosureSettlementService;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class MerchantClosureSchedulerTest {

  private final MerchantClosureSettlementService settlementService =
      mock(MerchantClosureSettlementService.class);
  private final MerchantClosureScheduler scheduler = new MerchantClosureScheduler(settlementService);

  @Test
  @DisplayName("실행하면 해지 정산을 한 번 돌린다")
  void 해지_정산을_한_번_실행() {
    when(settlementService.run())
        .thenReturn(new ClosureSettlementRunResult(1, 0, 2, 0, 0, List.of()));

    scheduler.settleClosures();

    verify(settlementService).run();
  }

  @Test
  @DisplayName("보류, 일 정산 미완료, 실패가 있어도 예외 없이 끝난다")
  void 일부_미처리여도_예외_없이_끝난다() {
    when(settlementService.run())
        .thenReturn(new ClosureSettlementRunResult(0, 1, 0, 1, 1, List.of(5L)));

    assertThatCode(scheduler::settleClosures).doesNotThrowAnyException();
    verify(settlementService).run();
  }
}
