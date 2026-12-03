package com.back.nbe1214finalhot6.domain.wallet.perf;

import com.back.nbe1214finalhot6.domain.payment.dto.PaymentRequest;
import com.back.nbe1214finalhot6.domain.payment.service.PaymentFacade;
import com.back.nbe1214finalhot6.domain.wallet.entity.Account;
import com.back.nbe1214finalhot6.domain.wallet.perf.WalletPerfFixture.Member;
import com.back.nbe1214finalhot6.domain.wallet.service.ChargeService;
import com.back.nbe1214finalhot6.domain.wallet.service.RefundService;
import com.back.nbe1214finalhot6.support.perf.ConcurrentRunner;
import com.back.nbe1214finalhot6.support.perf.ConcurrentRunner.Task;
import com.back.nbe1214finalhot6.support.perf.PerfFixture;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * W1-mixed. 같은 지갑에 충전·환불·결제를 섞어 동시에 → 지갑 행 락(충전·환불은 이어서 모의계좌 락).
 *
 * <p>충전·환불·결제 모두 지갑 행을 잠그므로 한 줄로 서서 처리된다. 어떤 순서로 처리돼도 잔액·원장·계좌가 맞아야 한다.
 */
class WalletMixedPerfTest extends WalletPerfBase {

  private static final String W1 = "W1-mixed";

  @Autowired ChargeService chargeService;
  @Autowired RefundService refundService;
  @Autowired PaymentFacade paymentFacade;

  @Test
  @DisplayName("W1 같은 지갑에 충전·환불·결제를 섞어 동시에: 잔액·원장·계좌가 모두 맞는다")
  void W1_섞어서_동시() {
    runAll(
        W1,
        n -> {
          int charges = Math.max(1, n / 3);
          int refunds = Math.max(1, n / 3);
          int pays = Math.max(1, n - charges - refunds);
          // 어떤 순서로 처리돼도 모든 차감이 성공하도록 차감 합계만큼 미리 넣어 둔다(잔액 부족이 결과를 가리지 않게)
          long start = AMOUNT * (refunds + pays);
          Member member = wallets.member(start);
          Long merchantId = fixture.merchant();
          List<Task> tasks = new ArrayList<>();
          for (int i = 0; i < charges; i++) {
            String key = PerfFixture.newKey();
            tasks.add(
                Task.of(
                    "charge",
                    () -> {
                      chargeService.charge(member.walletId(), AMOUNT, key);
                      return ConcurrentRunner.OK;
                    }));
          }
          for (int i = 0; i < refunds; i++) {
            String key = PerfFixture.newKey();
            tasks.add(
                Task.of(
                    "refund",
                    () -> {
                      refundService.refund(member.walletId(), AMOUNT, key);
                      return ConcurrentRunner.OK;
                    }));
          }
          for (int i = 0; i < pays; i++) {
            PaymentRequest request =
                fixture.payRequest(member.walletId(), fixture.qr(merchantId, AMOUNT));
            String key = PerfFixture.newKey();
            tasks.add(Task.of("pay", () -> paymentFacade.pay(key, request).status().name()));
          }
          return round(
              W1,
              n,
              tasks,
              r -> r.count(ConcurrentRunner.OK) + r.count("COMPLETED"),
              r -> {
                long expectedWallet = start + AMOUNT * (charges - refunds - pays);
                long expectedAccount =
                    Account.INITIAL_BALANCE - AMOUNT * charges + AMOUNT * refunds;
                long succeeded = r.count(ConcurrentRunner.OK) + r.count("COMPLETED");
                long balance = wallets.walletBalance(member.walletId());
                long ledger = wallets.ledgerSum(member.walletId(), false);
                long cashback = wallets.walletCashbackBalance(member.walletId());
                long cashbackLedger = wallets.ledgerSum(member.walletId(), true);
                long account = wallets.accountBalance(member.userId());
                long accountLedger = wallets.accountLedgerSum(member.userId());
                boolean ok =
                    succeeded == tasks.size()
                        && balance == expectedWallet
                        && ledger == balance
                        && cashback == cashbackLedger
                        && account == expectedAccount
                        && accountLedger == account;
                return checks(
                    ok,
                    "requests", tasks.size(), "succeeded", succeeded,
                    "walletBalance", balance, "expectedWalletBalance", expectedWallet,
                    "walletLedgerSum", ledger,
                    "accountBalance", account, "expectedAccountBalance", expectedAccount,
                    "accountLedgerSum", accountLedger,
                    "outcomes", r.counts().toString());
              });
        });
  }

  @Test
  @DisplayName("W1 요청 1건이 잠그는 행 수: 충전·환불·결제(진단 실행에서만 센다)")
  void W1_잠그는_행_수() {
    Long merchantId = fixture.merchant();
    // 충전·환불·결제를 한 건씩. 월 한도 같은 "처음이면 새로 만드는 행"은 결제를 한 번 미리 해 둔 상태에서 센다
    Member mixed = wallets.member(AMOUNT * 2);
    paymentFacade.pay(
        PerfFixture.newKey(),
        fixture.payRequest(mixed.walletId(), fixture.qr(merchantId, AMOUNT)));
    observer.recordLockedRows(
        W1,
        "요청 1건씩 이 순서로 센 값: 충전, 환불, 결제(결제가 트랜잭션을 나누면 여러 묶음으로 나온다)",
        () -> {
          chargeService.charge(mixed.walletId(), AMOUNT, PerfFixture.newKey());
          refundService.refund(mixed.walletId(), AMOUNT, PerfFixture.newKey());
          paymentFacade.pay(
              PerfFixture.newKey(),
              fixture.payRequest(mixed.walletId(), fixture.qr(merchantId, AMOUNT)));
        });
  }
}
