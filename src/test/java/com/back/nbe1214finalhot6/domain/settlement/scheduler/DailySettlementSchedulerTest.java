package com.back.nbe1214finalhot6.domain.settlement.scheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

import com.back.nbe1214finalhot6.domain.settlement.dto.SettlementRunResult;
import com.back.nbe1214finalhot6.domain.settlement.service.DailySettlementService;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

// 시계는 2026-11-18 09:00 KST 라서 어제는 11/17 이다.
@ExtendWith(OutputCaptureExtension.class)
class DailySettlementSchedulerTest {

  private static final LocalDate YESTERDAY = LocalDate.of(2026, 11, 17);

  private final DailySettlementService settlementService = mock(DailySettlementService.class);
  private final Clock clock =
      Clock.fixed(Instant.parse("2026-11-18T00:00:00Z"), ZoneId.of("Asia/Seoul"));
  private final DailySettlementScheduler scheduler =
      new DailySettlementScheduler(settlementService, clock);

  @Test
  @DisplayName("어제 날짜까지 일 정산하고 모두 성공하면 완료로 기록한다")
  void 어제날짜까지_정산(CapturedOutput output) {
    given(settlementService.settleUntil(YESTERDAY))
        .willReturn(List.of(new SettlementRunResult(YESTERDAY, 2, 1, 0)));

    scheduler.settleYesterday();

    assertThat(output).contains("일 정산 완료 date=2026-11-17").doesNotContain("일 정산 일부 실패");
  }

  @Test
  @DisplayName("실패한 날짜가 있어도 예외 없이 끝나고 그 날짜만 실패로 기록한다")
  void 일부실패해도_예외없이_끝남(CapturedOutput output) {
    given(settlementService.settleUntil(YESTERDAY))
        .willReturn(
            List.of(
                new SettlementRunResult(LocalDate.of(2026, 11, 16), 0, 0, 1),
                new SettlementRunResult(YESTERDAY, 1, 0, 0)));

    scheduler.settleYesterday();

    assertThat(output)
        .contains("일 정산 일부 실패 date=2026-11-16")
        .contains("일 정산 완료 date=2026-11-17");
  }
}
