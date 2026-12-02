package com.back.nbe1214finalhot6.domain.wallet.perf;

import com.back.nbe1214finalhot6.domain.auth.service.WithdrawalService;
import com.back.nbe1214finalhot6.domain.payment.dto.PaymentResponse;
import com.back.nbe1214finalhot6.domain.payment.service.PaymentCancelService;
import com.back.nbe1214finalhot6.domain.payment.service.PaymentFacade;
import com.back.nbe1214finalhot6.domain.wallet.entity.Account;
import com.back.nbe1214finalhot6.domain.wallet.entity.WalletTransactionType;
import com.back.nbe1214finalhot6.domain.wallet.perf.WalletPerfFixture.Member;
import com.back.nbe1214finalhot6.support.perf.ConcurrentRunner;
import com.back.nbe1214finalhot6.support.perf.ConcurrentRunner.Task;
import com.back.nbe1214finalhot6.support.perf.PerfFixture;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * W3-withdraw-vs-cancel. 탈퇴 정산과 결제 취소 환급을 동시에 → 지갑 행 락, 탈퇴한 지갑의 환급 거절.
 *
 * <p>같은 지갑에 대해 한쪽만 이겨야 하고, 어느 쪽이 이겨도 돈이 생기거나 사라지지 않아야 한다.
 */
class WalletWithdrawVsCancelPerfTest extends WalletPerfBase {

  private static final String W3 = "W3-withdraw-vs-cancel";

  @Autowired PaymentFacade paymentFacade;
  @Autowired PaymentCancelService cancelService;
  @Autowired WithdrawalService withdrawalService;

  @Test
  @DisplayName("W3 탈퇴 정산과 결제 취소 환급을 동시에: 한쪽만 성공하고 돈이 생기거나 사라지지 않는다")
  void W3_탈퇴_정산과_취소_환급() {
    runAll(
        W3,
        n -> {
          // 결제 1건(AMOUNT)을 마친 회원: 지갑은 0원, 적립 예정 1건. 탈퇴 화면은 0원을 확인받은 상태다
          Member member = wallets.member(AMOUNT);
          Long merchantId = fixture.merchant();
          PaymentResponse paid =
              paymentFacade.pay(
                  PerfFixture.newKey(),
                  fixture.payRequest(member.walletId(), fixture.qr(merchantId, AMOUNT)));
          Long paymentId = paid.paymentId();
          String settleKey = PerfFixture.newKey();
          int cancels = Math.max(1, n / 2);
          int settles = Math.max(1, n - cancels);
          List<Task> tasks = new ArrayList<>();
          for (int i = 0; i < cancels; i++) {
            tasks.add(
                Task.of(
                    "cancel",
                    () -> cancelService.cancel(merchantId, paymentId).status().name()));
          }
          for (int i = 0; i < settles; i++) {
            tasks.add(
                Task.of(
                    "settle",
                    () -> {
                      withdrawalService.settle(member.userId(), member.walletId(), 0L, settleKey);
                      return ConcurrentRunner.OK;
                    }));
          }
          return round(
              W3,
              n,
              tasks,
              // 진 쪽의 업무 거절(이미 취소됨·이미 탈퇴함·금액 불일치)은 예상한 결과다. 그 밖의 예외만 오류로 센다
              r -> expectedOutcomes(r, ConcurrentRunner.OK, "CANCELED", "AUTH-004", "AUTH-008", "WAL-002"),
              r -> {
                boolean canceled = "CANCELED".equals(wallets.paymentStatus(paymentId));
                boolean withdrawn = "WITHDRAWN".equals(wallets.walletStatus(member.walletId()));
                long balance = wallets.walletBalance(member.walletId());
                long ledger = wallets.ledgerSum(member.walletId(), false);
                long cancelLines =
                    wallets.ledgerLines(
                        member.walletId(), WalletTransactionType.PAYMENT_CANCEL_DEVMONEY);
                long refundLines =
                    wallets.ledgerLines(member.walletId(), WalletTransactionType.REFUND);
                long account = wallets.accountBalance(member.userId());
                String userStatus = wallets.userStatus(member.userId());
                String earning = fixture.earningStatus(paymentId);
                boolean settleOk = r.counts("settle").getOrDefault(ConcurrentRunner.OK, 0L) > 0;
                boolean cancelOk = r.counts("cancel").getOrDefault("CANCELED", 0L) > 0;
                boolean common =
                    canceled != withdrawn && ledger == balance && account == Account.INITIAL_BALANCE;
                // 취소가 먼저면: 결제금이 지갑으로 돌아와 있고, 0원으로 확인받은 탈퇴는 금액이 달라져 거절된다
                boolean cancelWon =
                    canceled
                        && cancelOk
                        && !settleOk
                        && balance == AMOUNT
                        && cancelLines == 1
                        && "ACTIVE".equals(userStatus)
                        && "CANCELED".equals(earning);
                // 탈퇴가 먼저면: 지갑은 0원인 채 닫히고, 탈퇴한 지갑으로의 환급은 거절된다. 적립 예정은 소멸한다
                boolean settleWon =
                    withdrawn
                        && settleOk
                        && !cancelOk
                        && balance == 0
                        && cancelLines == 0
                        && refundLines == 0
                        && "WITHDRAWN".equals(userStatus)
                        && "COMPLETED".equals(wallets.paymentStatus(paymentId))
                        && "CANCELED".equals(earning);
                return checks(
                    common && (cancelWon || settleWon),
                    "winner", canceled ? "cancel" : withdrawn ? "settle" : "none",
                    "walletBalance", balance, "walletLedgerSum", ledger,
                    "cancelLines", cancelLines, "refundLines", refundLines,
                    "accountBalance", account, "userStatus", userStatus,
                    "earningStatus", earning,
                    "outcomes", r.counts().toString());
              });
        });
  }

  @Test
  @DisplayName("W3 요청 1건이 잠그는 행 수: 결제 취소 환급, 탈퇴 정산(진단 실행에서만 센다)")
  void W3_잠그는_행_수() {
    Long merchantId = fixture.merchant();
    // 결제 취소 환급과 탈퇴 정산을 서로 다른 회원으로 한 건씩
    Member canceler = wallets.member(AMOUNT);
    Long paymentId =
        paymentFacade
            .pay(
                PerfFixture.newKey(),
                fixture.payRequest(canceler.walletId(), fixture.qr(merchantId, AMOUNT)))
            .paymentId();
    Member leaver = wallets.member(0);
    observer.recordLockedRows(
        W3,
        "요청 1건씩 이 순서로 센 값: 결제 취소 환급, 탈퇴 정산(서로 다른 회원)",
        () -> {
          cancelService.cancel(merchantId, paymentId);
          withdrawalService.settle(leaver.userId(), leaver.walletId(), 0L, PerfFixture.newKey());
        });
  }
}
