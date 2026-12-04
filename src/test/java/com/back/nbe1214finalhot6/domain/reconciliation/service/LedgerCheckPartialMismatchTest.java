package com.back.nbe1214finalhot6.domain.reconciliation.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

import com.back.nbe1214finalhot6.domain.cashback.entity.CashbackEarning;
import com.back.nbe1214finalhot6.domain.cashback.entity.EarningStatus;
import com.back.nbe1214finalhot6.domain.reconciliation.dto.ReconciliationOutcome;
import com.back.nbe1214finalhot6.domain.reconciliation.repository.AccountLedgerReader;
import com.back.nbe1214finalhot6.domain.reconciliation.repository.CashbackEarningReader;
import com.back.nbe1214finalhot6.domain.reconciliation.repository.ChargeReader;
import com.back.nbe1214finalhot6.domain.reconciliation.repository.RefundReader;
import com.back.nbe1214finalhot6.domain.reconciliation.repository.UserLedgerReader;
import com.back.nbe1214finalhot6.domain.wallet.entity.AccountTransaction;
import com.back.nbe1214finalhot6.domain.wallet.entity.AccountTransactionType;
import com.back.nbe1214finalhot6.domain.wallet.entity.Charge;
import com.back.nbe1214finalhot6.domain.wallet.entity.Refund;
import com.back.nbe1214finalhot6.domain.wallet.entity.WalletTransaction;
import com.back.nbe1214finalhot6.domain.wallet.entity.WalletTransactionType;
import java.time.LocalDate;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

// 원장 대사가 여러 조건을 모두 만족해야 일치로 보는지 확인한다. 실제 DB 로는 한 항목만 어긋난 기록을 만들기 어려워 저장소 응답을 정해 둔다.
class LedgerCheckPartialMismatchTest {

  private static final LocalDate DATE = LocalDate.of(2026, 11, 17);
  private static final Long REF_ID = 10L;
  private static final Long WALLET = 100L;
  private static final Long OTHER_WALLET = 200L;
  private static final long AMOUNT = 10_000L;

  private final UserLedgerReader walletLedgerReader = mock(UserLedgerReader.class);
  private final AccountLedgerReader accountLedgerReader = mock(AccountLedgerReader.class);

  @Test
  @DisplayName("충전액만큼 계좌에서 빠지고 같은 지갑에 들어왔으면 충전 대사는 일치한다")
  void 충전_정상() {
    ReconciliationOutcome outcome =
        checkCharge(walletEntry(WALLET, AMOUNT), accountEntry(-AMOUNT));

    assertThat(outcome.checkedCount()).isEqualTo(1);
    assertThat(outcome.mismatches()).isEmpty();
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("chargeMismatches")
  @DisplayName("충전 원장 중 한 항목만 어긋나도 충전 대사는 불일치로 잡는다")
  void 충전_한항목만_틀려도_불일치(
      String reason, WalletTransaction credit, AccountTransaction debit) {
    assertThat(checkCharge(credit, debit).mismatches()).containsExactly("chargeId=" + REF_ID);
  }

  static Stream<Arguments> chargeMismatches() {
    return Stream.of(
        Arguments.of("지갑 입금 기록이 없음", null, accountEntry(-AMOUNT)),
        Arguments.of("계좌 차감 기록이 없음", walletEntry(WALLET, AMOUNT), null),
        Arguments.of("다른 지갑에 입금됨", walletEntry(OTHER_WALLET, AMOUNT), accountEntry(-AMOUNT)),
        Arguments.of("지갑 입금액만 다름", walletEntry(WALLET, AMOUNT - 1), accountEntry(-AMOUNT)),
        Arguments.of("계좌 차감액만 다름", walletEntry(WALLET, AMOUNT), accountEntry(-(AMOUNT - 1))));
  }

  @Test
  @DisplayName("환불액만큼 같은 지갑에서 빠지고 계좌에 들어왔으면 환불 대사는 일치한다")
  void 환불_정상() {
    ReconciliationOutcome outcome =
        checkRefund(walletEntry(WALLET, -AMOUNT), accountEntry(AMOUNT));

    assertThat(outcome.checkedCount()).isEqualTo(1);
    assertThat(outcome.mismatches()).isEmpty();
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("refundMismatches")
  @DisplayName("환불 원장 중 한 항목만 어긋나도 환불 대사는 불일치로 잡는다")
  void 환불_한항목만_틀려도_불일치(
      String reason, WalletTransaction debit, AccountTransaction credit) {
    assertThat(checkRefund(debit, credit).mismatches()).containsExactly("refundId=" + REF_ID);
  }

  static Stream<Arguments> refundMismatches() {
    return Stream.of(
        Arguments.of("지갑 차감 기록이 없음", null, accountEntry(AMOUNT)),
        Arguments.of("계좌 입금 기록이 없음", walletEntry(WALLET, -AMOUNT), null),
        Arguments.of("다른 지갑에서 차감됨", walletEntry(OTHER_WALLET, -AMOUNT), accountEntry(AMOUNT)),
        Arguments.of("지갑 차감액만 다름", walletEntry(WALLET, -(AMOUNT - 1)), accountEntry(AMOUNT)),
        Arguments.of("계좌 입금액만 다름", walletEntry(WALLET, -AMOUNT), accountEntry(AMOUNT - 1)));
  }

  @Test
  @DisplayName("회수된 적립 건에 같은 지갑의 적립 입금과 회수 차감이 모두 있으면 적립 건 대사는 일치한다")
  void 적립_회수_정상() {
    ReconciliationOutcome outcome =
        checkEarning(
            earning(EarningStatus.CLAWED_BACK),
            walletEntry(WALLET, AMOUNT),
            walletEntry(WALLET, -AMOUNT));

    assertThat(outcome.checkedCount()).isEqualTo(1);
    assertThat(outcome.mismatches()).isEmpty();
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("earningMismatches")
  @DisplayName("적립 건의 상태와 원장 중 한 항목만 어긋나도 적립 건 대사는 불일치로 잡는다")
  void 적립_한항목만_틀려도_불일치(
      String reason, CashbackEarning earning, WalletTransaction earn, WalletTransaction clawBack) {
    assertThat(checkEarning(earning, earn, clawBack).mismatches())
        .containsExactly("earningId=" + REF_ID);
  }

  static Stream<Arguments> earningMismatches() {
    return Stream.of(
        Arguments.of("원장이 가리키는 적립 건이 없음", null, walletEntry(WALLET, AMOUNT), null),
        Arguments.of(
            "지급 완료인데 다른 지갑에 입금됨",
            earning(EarningStatus.PAID),
            walletEntry(OTHER_WALLET, AMOUNT),
            null),
        Arguments.of(
            "지급 완료인데 입금액만 다름", earning(EarningStatus.PAID), walletEntry(WALLET, AMOUNT - 1), null),
        Arguments.of(
            "지급 완료인데 회수 기록이 있음",
            earning(EarningStatus.PAID),
            walletEntry(WALLET, AMOUNT),
            walletEntry(WALLET, -AMOUNT)),
        Arguments.of(
            "회수인데 회수 기록이 없음",
            earning(EarningStatus.CLAWED_BACK),
            walletEntry(WALLET, AMOUNT),
            null),
        Arguments.of(
            "회수인데 회수 금액만 다름",
            earning(EarningStatus.CLAWED_BACK),
            walletEntry(WALLET, AMOUNT),
            walletEntry(WALLET, -(AMOUNT - 1))));
  }

  private ReconciliationOutcome checkCharge(WalletTransaction credit, AccountTransaction debit) {
    ChargeReader chargeReader = mock(ChargeReader.class);
    Charge charge = mock(Charge.class);
    given(charge.getId()).willReturn(REF_ID);
    given(charge.getWalletId()).willReturn(WALLET);
    given(charge.getAmount()).willReturn(AMOUNT);
    given(chargeReader.findByCreatedAtGreaterThanEqualAndCreatedAtLessThanOrderByIdAsc(any(), any()))
        .willReturn(List.of(charge));
    givenWalletLedger(WalletTransactionType.CHARGE, credit);
    givenAccountLedger(AccountTransactionType.CHARGE, debit);

    return new ChargeTransferCheck(chargeReader, walletLedgerReader, accountLedgerReader)
        .check(DATE);
  }

  private ReconciliationOutcome checkRefund(WalletTransaction debit, AccountTransaction credit) {
    RefundReader refundReader = mock(RefundReader.class);
    Refund refund = mock(Refund.class);
    given(refund.getId()).willReturn(REF_ID);
    given(refund.getWalletId()).willReturn(WALLET);
    given(refund.getAmount()).willReturn(AMOUNT);
    given(refundReader.findByCreatedAtGreaterThanEqualAndCreatedAtLessThanOrderByIdAsc(any(), any()))
        .willReturn(List.of(refund));
    givenWalletLedger(WalletTransactionType.REFUND, debit);
    givenAccountLedger(AccountTransactionType.REFUND, credit);

    return new RefundTransferCheck(refundReader, walletLedgerReader, accountLedgerReader)
        .check(DATE);
  }

  private ReconciliationOutcome checkEarning(
      CashbackEarning earning, WalletTransaction earn, WalletTransaction clawBack) {
    CashbackEarningReader earningReader = mock(CashbackEarningReader.class);
    given(earningReader.findIdsChangedBetween(any(), any())).willReturn(List.of(REF_ID));
    given(earningReader.findByIdIn(any()))
        .willReturn(earning == null ? List.of() : List.of(earning));
    given(
            walletLedgerReader.findByTypeInAndCreatedAtGreaterThanEqualAndCreatedAtLessThan(
                any(), any(), any()))
        .willReturn(List.of());
    givenWalletLedger(WalletTransactionType.CASHBACK_EARN, earn);
    givenWalletLedger(WalletTransactionType.CASHBACK_CLAWBACK, clawBack);

    return new CashbackEarningCheck(earningReader, walletLedgerReader).check(DATE);
  }

  private void givenWalletLedger(WalletTransactionType type, WalletTransaction entry) {
    given(walletLedgerReader.findByTypeAndRefKeyIn(eq(type), any()))
        .willReturn(entry == null ? List.of() : List.of(entry));
  }

  private void givenAccountLedger(AccountTransactionType type, AccountTransaction entry) {
    given(accountLedgerReader.findByTypeAndRefKeyIn(eq(type), any()))
        .willReturn(entry == null ? List.of() : List.of(entry));
  }

  private static WalletTransaction walletEntry(Long walletId, long amount) {
    WalletTransaction entry = mock(WalletTransaction.class);
    given(entry.getRefKey()).willReturn(REF_ID);
    given(entry.getWalletId()).willReturn(walletId);
    given(entry.getAmount()).willReturn(amount);
    return entry;
  }

  private static AccountTransaction accountEntry(long amount) {
    AccountTransaction entry = mock(AccountTransaction.class);
    given(entry.getRefKey()).willReturn(REF_ID);
    given(entry.getAmount()).willReturn(amount);
    return entry;
  }

  private static CashbackEarning earning(EarningStatus status) {
    CashbackEarning earning = mock(CashbackEarning.class);
    given(earning.getId()).willReturn(REF_ID);
    given(earning.getStatus()).willReturn(status);
    given(earning.getWalletId()).willReturn(WALLET);
    given(earning.getAmount()).willReturn(AMOUNT);
    return earning;
  }
}
