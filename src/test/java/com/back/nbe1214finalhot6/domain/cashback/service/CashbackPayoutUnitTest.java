package com.back.nbe1214finalhot6.domain.cashback.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.back.nbe1214finalhot6.common.exception.BusinessException;
import com.back.nbe1214finalhot6.common.response.CommonErrorCode;
import com.back.nbe1214finalhot6.domain.cashback.config.CashbackProperties;
import com.back.nbe1214finalhot6.domain.cashback.dto.CashbackExclusionReason;
import com.back.nbe1214finalhot6.domain.cashback.dto.PayoutRunResponse;
import com.back.nbe1214finalhot6.domain.cashback.entity.CashbackEarning;
import com.back.nbe1214finalhot6.domain.cashback.entity.EarningStatus;
import com.back.nbe1214finalhot6.domain.cashback.entity.PayoutItemResult;
import com.back.nbe1214finalhot6.domain.cashback.entity.PayoutTrigger;
import com.back.nbe1214finalhot6.domain.cashback.exception.CashbackErrorCode;
import com.back.nbe1214finalhot6.domain.cashback.repository.CashbackEarningRepository;
import com.back.nbe1214finalhot6.domain.wallet.service.WalletService;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.test.util.ReflectionTestUtils;

/** 지급 배치와 건별 처리기의 분기. 저장소와 지갑은 가짜로 두고 처리 결과만 확인한다. */
class CashbackPayoutUnitTest {

  private static final ZoneId ZONE = ZoneId.of("Asia/Seoul");
  private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-03T03:00:00Z"), ZONE);
  private static final LocalDateTime NOW = LocalDateTime.now(CLOCK);

  private final CashbackEarningRepository earningRepository = mock(CashbackEarningRepository.class);
  private final WalletService walletService = mock(WalletService.class);
  private final CashbackBudgetService budgetService = mock(CashbackBudgetService.class);
  private final CashbackPayoutProcessor processor =
      new CashbackPayoutProcessor(earningRepository, walletService, budgetService, CLOCK);

  private CashbackEarning pending(LocalDateTime payableAt) {
    CashbackEarning earning =
        CashbackEarning.pending(
            1L, 2L, 10_000L, NOW.minusDays(5), new BigDecimal("0.03"), 3L, 300L, payableAt,
            LocalDate.of(2026, 11, 1), NOW.minusDays(5));
    ReflectionTestUtils.setField(earning, "id", 100L);
    return earning;
  }

  // 목적: 없는 건, 지급 예정이 아닌 건, 지급 시각이 없는 건, 시각이 아직 안 된 건은 입금 없이 넘어가는지 확인한다.
  @Test
  @DisplayName("지급할 수 없는 건은 입금하지 않고 넘어간다")
  void pay_notPayable_skipped() {
    CashbackEarning excluded =
        CashbackEarning.excluded(1L, 2L, 0L, NOW, CashbackExclusionReason.NOT_ELIGIBLE, NOW);
    CashbackEarning noPayableAt = pending(null);
    CashbackEarning notYet = pending(NOW.plusMinutes(1));
    given(earningRepository.findById(1L)).willReturn(Optional.empty());
    given(earningRepository.findById(2L)).willReturn(Optional.of(excluded));
    given(earningRepository.findById(3L)).willReturn(Optional.of(noPayableAt));
    given(earningRepository.findById(4L)).willReturn(Optional.of(notYet));

    assertThat(excluded.getStatus()).isEqualTo(EarningStatus.EXCLUDED);
    for (long id = 1; id <= 4; id++) {
      assertThat(processor.pay(id)).isEqualTo(PayoutOutcome.SKIPPED);
    }
    verify(walletService, never()).credit(anyLong(), anyLong(), any(), anyLong());
  }

  // 목적: 성공은 지급으로, 예외는 실패로 세고, 비즈니스 예외는 오류 코드와 문구를, 그 밖의 예외는 일반 오류를 기록에 남기는지 확인한다.
  @Test
  @DisplayName("지급 실패는 오류 종류에 따라 코드와 문구를 기록한다")
  void run_recordsFailureKinds() {
    CashbackProperties properties =
        new Binder(new MapConfigurationPropertySource(Map.of()))
            .bindOrCreate("cashback", CashbackProperties.class);
    CashbackPayoutStatusService statusService = mock(CashbackPayoutStatusService.class);
    CashbackPayoutProcessor fake = mock(CashbackPayoutProcessor.class);
    given(earningRepository.findPayableIds(any(), anyLong(), any(), any()))
        .willReturn(List.of(1L, 2L, 3L, 4L))
        .willReturn(List.of());
    given(fake.pay(1L)).willReturn(PayoutOutcome.PAID);
    given(fake.pay(2L)).willReturn(PayoutOutcome.SKIPPED);
    given(fake.pay(3L)).willThrow(new BusinessException(CashbackErrorCode.TRANSFER_EXCEEDS_REMAINING));
    given(fake.pay(4L)).willThrow(new IllegalStateException("내부 오류 내용"));

    PayoutRunResponse result =
        new CashbackPayoutService(earningRepository, fake, properties, statusService, CLOCK)
            .runAndRecord(PayoutTrigger.MANUAL);

    assertThat(result).isEqualTo(new PayoutRunResponse(1, 1, 2));
    @SuppressWarnings("unchecked")
    ArgumentCaptor<List<PayoutItemLog>> items = ArgumentCaptor.forClass(List.class);
    verify(statusService).record(any(), eq(PayoutTrigger.MANUAL), eq(result), items.capture());
    assertThat(items.getValue())
        .extracting(PayoutItemLog::earningId, PayoutItemLog::result)
        .containsExactly(
            tuple(1L, PayoutItemResult.PAID),
            tuple(2L, PayoutItemResult.SKIPPED),
            tuple(3L, PayoutItemResult.FAILED),
            tuple(4L, PayoutItemResult.FAILED));
    PayoutItemLog business = items.getValue().get(2);
    assertThat(business.errorCode()).isEqualTo(CashbackErrorCode.TRANSFER_EXCEEDS_REMAINING.getCode());
    PayoutItemLog unexpected = items.getValue().get(3);
    assertThat(unexpected.errorCode()).isEqualTo(CommonErrorCode.INTERNAL_SERVER_ERROR.getCode());
    assertThat(unexpected.errorMessage()).doesNotContain("내부 오류 내용");
  }

  // 목적: 실행 기록을 저장하다 실패해도 이미 끝난 지급 결과는 그대로 돌려주는지 확인한다.
  @Test
  @DisplayName("실행 기록 저장이 실패해도 지급 결과는 돌려준다")
  void runAndRecord_recordFailureIgnored() {
    CashbackProperties properties =
        new Binder(new MapConfigurationPropertySource(Map.of()))
            .bindOrCreate("cashback", CashbackProperties.class);
    CashbackPayoutStatusService statusService = mock(CashbackPayoutStatusService.class);
    given(earningRepository.findPayableIds(any(), anyLong(), any(), any())).willReturn(List.of());
    doThrow(new IllegalStateException("저장 실패"))
        .when(statusService)
        .record(any(), any(), any(), any());

    PayoutRunResponse result =
        new CashbackPayoutService(
                earningRepository, mock(CashbackPayoutProcessor.class), properties, statusService, CLOCK)
            .runAndRecord(PayoutTrigger.SCHEDULED);

    assertThat(result).isEqualTo(new PayoutRunResponse(0, 0, 0));
    verify(statusService).record(any(), any(), any(), any());
  }

}
