package com.back.nbe1214finalhot6.domain.settlement.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.back.nbe1214finalhot6.domain.settlement.dto.MerchantSales;
import com.back.nbe1214finalhot6.domain.settlement.dto.MonthlySettlementRunResult;
import com.back.nbe1214finalhot6.domain.settlement.repository.DailySettlementRepository;
import com.back.nbe1214finalhot6.domain.settlement.repository.MonthlySettlementRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;

class MonthlySettlementCreationFailureTest {

  private static final YearMonth OCTOBER = YearMonth.of(2026, 10);
  private static final LocalDate OCTOBER_FIRST = LocalDate.of(2026, 10, 1);
  private static final Long MERCHANT = 1L;
  private static final Long OTHER_MERCHANT = 2L;

  private final DailySettlementRepository dailyRepository = mock(DailySettlementRepository.class);
  private final MonthlySettlementRepository monthlyRepository =
      mock(MonthlySettlementRepository.class);
  private final MonthlySettlementProcessor processor = mock(MonthlySettlementProcessor.class);
  private final Clock clock =
      Clock.fixed(Instant.parse("2026-11-18T00:00:00Z"), ZoneId.of("Asia/Seoul"));
  private final MonthlySettlementService service =
      new MonthlySettlementService(
          dailyRepository, monthlyRepository, processor, new SettlementBatchExecutor(1), clock);

  @Test
  @DisplayName("동시에 실행되어 이미 저장된 건이면 실패로 세지 않고 넘어간다")
  void 동시실행으로_이미있으면_실패로_세지않음() {
    givenSales(new MerchantSales(MERCHANT, 10_000L));
    given(processor.createIfAbsent(MERCHANT, OCTOBER_FIRST, 10_000L))
        .willThrow(new DataIntegrityViolationException("중복"));
    given(monthlyRepository.existsByMerchantIdAndSettlementMonth(MERCHANT, OCTOBER_FIRST))
        .willReturn(true);

    MonthlySettlementRunResult result = service.createMissing(OCTOBER);

    assertThat(result.created()).isZero();
    assertThat(result.failed()).isZero();
  }

  @Test
  @DisplayName("무결성 오류가 났는데 저장된 건이 없으면 실패로 센다")
  void 무결성오류인데_건이없으면_실패로_셈() {
    givenSales(new MerchantSales(MERCHANT, 10_000L));
    given(processor.createIfAbsent(MERCHANT, OCTOBER_FIRST, 10_000L))
        .willThrow(new DataIntegrityViolationException("제약 위반"));
    given(monthlyRepository.existsByMerchantIdAndSettlementMonth(MERCHANT, OCTOBER_FIRST))
        .willReturn(false);

    MonthlySettlementRunResult result = service.createMissing(OCTOBER);

    assertThat(result.created()).isZero();
    assertThat(result.failed()).isEqualTo(1);
  }

  @Test
  @DisplayName("한 가맹점의 건 생성이 실패해도 다른 가맹점의 건은 만든다")
  void 한곳_생성실패해도_다른곳은_생성() {
    givenSales(new MerchantSales(MERCHANT, 10_000L), new MerchantSales(OTHER_MERCHANT, 5_000L));
    given(processor.createIfAbsent(MERCHANT, OCTOBER_FIRST, 10_000L))
        .willThrow(new IllegalStateException("생성 실패"));
    given(processor.createIfAbsent(OTHER_MERCHANT, OCTOBER_FIRST, 5_000L)).willReturn(true);

    MonthlySettlementRunResult result = service.createMissing(OCTOBER);

    assertThat(result.created()).isEqualTo(1);
    assertThat(result.failed()).isEqualTo(1);
    verify(processor).createIfAbsent(OTHER_MERCHANT, OCTOBER_FIRST, 5_000L);
  }

  private void givenSales(MerchantSales... sales) {
    given(dailyRepository.sumConfirmedAmountBetween(OCTOBER_FIRST, LocalDate.of(2026, 11, 1)))
        .willReturn(List.of(sales));
  }
}
