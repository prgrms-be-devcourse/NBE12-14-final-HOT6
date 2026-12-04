package com.back.nbe1214finalhot6.domain.reconciliation.scheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

import com.back.nbe1214finalhot6.domain.reconciliation.entity.ReconciliationResult;
import com.back.nbe1214finalhot6.domain.reconciliation.entity.ReconciliationType;
import com.back.nbe1214finalhot6.domain.reconciliation.service.ReconciliationService;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

// 시계는 2026-11-18 09:00 KST 라서 어제는 11/17 이다.
@ExtendWith(OutputCaptureExtension.class)
class ReconciliationSchedulerTest {

  private static final LocalDate YESTERDAY = LocalDate.of(2026, 11, 17);
  private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 18, 0, 50);

  private final ReconciliationService reconciliationService = mock(ReconciliationService.class);
  private final Clock clock =
      Clock.fixed(Instant.parse("2026-11-18T00:00:00Z"), ZoneId.of("Asia/Seoul"));
  private final ReconciliationScheduler scheduler =
      new ReconciliationScheduler(reconciliationService, clock);

  @Test
  @DisplayName("어제 날짜로 대사하고 모두 일치하면 완료로 기록한다")
  void 어제날짜로_대사(CapturedOutput output) {
    given(reconciliationService.run(YESTERDAY))
        .willReturn(
            List.of(
                matched(ReconciliationType.DAILY_NET_SALES),
                matched(ReconciliationType.SETTLEMENT_CARRY)));

    scheduler.reconcileYesterday();

    assertThat(output).contains("대사 완료 date=2026-11-17, 종류 수=2").doesNotContain("대사 이상 감지");
  }

  @Test
  @DisplayName("불일치나 오류가 있으면 예외 없이 끝나고 그 종류 수를 이상으로 기록한다")
  void 이상결과가_있어도_예외없이_끝남(CapturedOutput output) {
    given(reconciliationService.run(YESTERDAY))
        .willReturn(
            List.of(
                matched(ReconciliationType.DAILY_NET_SALES),
                ReconciliationResult.of(
                    ReconciliationType.SETTLEMENT_CARRY, YESTERDAY, 3, List.of("7"), NOW),
                ReconciliationResult.error(
                    ReconciliationType.MONTHLY_PAYOUT, YESTERDAY, "조회 실패", NOW)));

    scheduler.reconcileYesterday();

    assertThat(output).contains("대사 이상 감지 date=2026-11-17, 이상 종류 수=2");
  }

  private ReconciliationResult matched(ReconciliationType type) {
    return ReconciliationResult.of(type, YESTERDAY, 1, List.of(), NOW);
  }
}
