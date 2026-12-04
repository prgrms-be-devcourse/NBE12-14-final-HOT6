package com.back.nbe1214finalhot6.domain.reconciliation.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

import com.back.nbe1214finalhot6.domain.reconciliation.dto.ReconciliationOutcome;
import com.back.nbe1214finalhot6.domain.reconciliation.repository.AccountLedgerReader;
import com.back.nbe1214finalhot6.domain.reconciliation.repository.ClosedMerchantReader;
import com.back.nbe1214finalhot6.domain.reconciliation.repository.ClosureDeductionReader;
import com.back.nbe1214finalhot6.domain.reconciliation.repository.DailySettlementReader;
import com.back.nbe1214finalhot6.domain.reconciliation.repository.MonthlySettlementReader;
import com.back.nbe1214finalhot6.domain.settlement.dto.MerchantSales;
import com.back.nbe1214finalhot6.domain.settlement.entity.DailySettlement;
import com.back.nbe1214finalhot6.domain.settlement.entity.MonthlySettlement;
import com.back.nbe1214finalhot6.domain.settlement.repository.MerchantSalesRepository;
import com.back.nbe1214finalhot6.domain.wallet.entity.AccountTransaction;
import com.back.nbe1214finalhot6.domain.wallet.entity.AccountTransactionType;
import java.time.LocalDate;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

// 정산 대사가 한 항목만 어긋난 장부도 불일치로 잡는지 확인한다. 일 정산 엔티티는 생성할 때 등식을 맞추므로, 깨진 장부는 목으로 만든다.
class SettlementCheckPartialMismatchTest {

  private static final LocalDate DATE = LocalDate.of(2026, 11, 17);
  private static final Long MERCHANT = 1L;
  private static final String REF = "merchantId=" + MERCHANT;

  private final MerchantSalesRepository salesRepository = mock(MerchantSalesRepository.class);
  private final DailySettlementReader dailyReader = mock(DailySettlementReader.class);
  private final ClosedMerchantReader closedMerchantReader = mock(ClosedMerchantReader.class);

  @Test
  @DisplayName("장부의 결제·취소·순매출이 결제 원본과 같으면 순매출 대사는 일치한다")
  void 순매출_정상() {
    ReconciliationOutcome outcome = checkNetSales(10_000L, 3_000L, ledger(10_000, 3_000, 7_000));

    assertThat(outcome.checkedCount()).isEqualTo(1);
    assertThat(outcome.mismatches()).isEmpty();
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("netSalesMismatches")
  @DisplayName("장부와 결제 원본이 한 항목만 달라도 순매출 대사는 불일치로 잡는다")
  void 순매출_한항목만_틀려도_불일치(
      String reason, Long payment, Long cancel, DailySettlement row) {
    assertThat(checkNetSales(payment, cancel, row).mismatches()).containsExactly(REF);
  }

  static Stream<Arguments> netSalesMismatches() {
    return Stream.of(
        Arguments.of("결제만 있고 장부가 없음", 10_000L, null, null),
        Arguments.of("취소만 있고 장부가 없음", null, 3_000L, null),
        Arguments.of("취소 합계만 다름", 10_000L, 3_000L, ledger(10_000, 2_000, 8_000)),
        Arguments.of("순매출만 다름", 10_000L, 3_000L, ledger(10_000, 3_000, 8_000)));
  }

  @Test
  @DisplayName("이월이 어제와 이어져도 확정액과 이월이 순매출로 설명되지 않으면 이월 대사는 불일치로 잡는다")
  void 이월_등식이_깨진_장부() {
    // 순매출 7,000원에 전일 이월이 없는데 확정액은 5,000원이고 넘긴 부족분도 없다
    DailySettlement row = carryRow(5_000, 0, 7_000, 0);
    given(dailyReader.findBySettlementDate(DATE)).willReturn(List.of(row));
    given(dailyReader.findBySettlementDate(DATE.minusDays(1))).willReturn(List.of());
    given(closedMerchantReader.findClosedMerchantIds()).willReturn(List.of());

    assertThat(carryCheck().check(DATE).mismatches()).containsExactly(REF);
  }

  @Test
  @DisplayName("해지가 끝난 가맹점은 어제 부족분을 넘겼어도 오늘 장부를 요구하지 않는다")
  void 해지완료_가맹점은_이월장부_요구안함() {
    DailySettlement yesterday = carryRow(0, -3_000, -3_000, 0);
    given(dailyReader.findBySettlementDate(DATE)).willReturn(List.of());
    given(dailyReader.findBySettlementDate(DATE.minusDays(1))).willReturn(List.of(yesterday));
    given(closedMerchantReader.findClosedMerchantIds()).willReturn(List.of(MERCHANT));

    ReconciliationOutcome outcome = carryCheck().check(DATE);

    assertThat(outcome.checkedCount()).isZero();
    assertThat(outcome.mismatches()).isEmpty();
  }

  @Test
  @DisplayName("지급 완료 건의 원장 입금액이 지급액과 다르면 월 지급 대사는 불일치로 잡는다")
  void 월지급_원장금액만_다름() {
    MonthlySettlementReader monthlyReader = mock(MonthlySettlementReader.class);
    ClosureDeductionReader deductionReader = mock(ClosureDeductionReader.class);
    AccountLedgerReader ledgerReader = mock(AccountLedgerReader.class);
    LocalDate october = LocalDate.of(2026, 10, 1);

    DailySettlement daily = mock(DailySettlement.class);
    given(daily.getMerchantId()).willReturn(MERCHANT);
    given(daily.getConfirmedAmount()).willReturn(15_000L);
    MonthlySettlement monthly = mock(MonthlySettlement.class);
    given(monthly.getId()).willReturn(50L);
    given(monthly.getMerchantId()).willReturn(MERCHANT);
    given(monthly.getPayoutAmount()).willReturn(15_000L);
    given(monthly.isPaid()).willReturn(true);
    AccountTransaction payout = mock(AccountTransaction.class);
    given(payout.getRefKey()).willReturn(50L);
    given(payout.getAmount()).willReturn(14_000L);

    given(dailyReader.findBySettlementDateBetween(october, LocalDate.of(2026, 10, 31)))
        .willReturn(List.of(daily));
    given(deductionReader.findBySettlementMonth(october)).willReturn(List.of());
    given(monthlyReader.findBySettlementMonth(october)).willReturn(List.of(monthly));
    given(ledgerReader.findByTypeAndRefKeyIn(eq(AccountTransactionType.SETTLEMENT_PAYOUT), any()))
        .willReturn(List.of(payout));

    ReconciliationOutcome outcome =
        new MonthlyPayoutCheck(dailyReader, monthlyReader, deductionReader, ledgerReader)
            .check(DATE);

    assertThat(outcome.mismatches()).containsExactly(REF + ":LEDGER");
  }

  private ReconciliationOutcome checkNetSales(Long payment, Long cancel, DailySettlement row) {
    given(salesRepository.sumByCompletedAt(any(), any(), any()))
        .willReturn(payment == null ? List.of() : List.of(new MerchantSales(MERCHANT, payment)));
    given(salesRepository.sumByCanceledAt(any(), any(), any()))
        .willReturn(cancel == null ? List.of() : List.of(new MerchantSales(MERCHANT, cancel)));
    given(dailyReader.findBySettlementDate(DATE))
        .willReturn(row == null ? List.of() : List.of(row));

    return new DailyNetSalesCheck(salesRepository, dailyReader).check(DATE);
  }

  private SettlementCarryCheck carryCheck() {
    return new SettlementCarryCheck(dailyReader, closedMerchantReader);
  }

  private static DailySettlement ledger(long paymentTotal, long cancelTotal, long netSales) {
    DailySettlement row = mock(DailySettlement.class);
    given(row.getMerchantId()).willReturn(MERCHANT);
    given(row.getPaymentTotal()).willReturn(paymentTotal);
    given(row.getCancelTotal()).willReturn(cancelTotal);
    given(row.getNetSales()).willReturn(netSales);
    return row;
  }

  private static DailySettlement carryRow(
      long confirmedAmount, long carryOut, long netSales, long carryIn) {
    DailySettlement row = mock(DailySettlement.class);
    given(row.getMerchantId()).willReturn(MERCHANT);
    given(row.getConfirmedAmount()).willReturn(confirmedAmount);
    given(row.getCarryOut()).willReturn(carryOut);
    given(row.getNetSales()).willReturn(netSales);
    given(row.getCarryIn()).willReturn(carryIn);
    return row;
  }
}
