package com.back.nbe1214finalhot6.domain.wallet.perf;

import com.back.nbe1214finalhot6.domain.auth.service.WithdrawalService;
import com.back.nbe1214finalhot6.domain.payment.dto.PaymentResponse;
import com.back.nbe1214finalhot6.domain.payment.entity.PaymentStatus;
import com.back.nbe1214finalhot6.domain.payment.service.PaymentFacade;
import com.back.nbe1214finalhot6.domain.wallet.entity.Account;
import com.back.nbe1214finalhot6.domain.wallet.exception.WalletErrorCode;
import com.back.nbe1214finalhot6.domain.wallet.exception.WalletTimeouts;
import com.back.nbe1214finalhot6.domain.wallet.perf.WalletPerfFixture.Member;
import com.back.nbe1214finalhot6.support.perf.ConcurrentRunner;
import com.back.nbe1214finalhot6.support.perf.ConcurrentRunner.Task;
import com.back.nbe1214finalhot6.support.perf.PerfFixture;
import java.time.Clock;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * W5-withdraw-load. 적립 예정이 여러 건 쌓인 회원 N명이 동시에 탈퇴한다 → 지갑은 회원마다 다르지만, 적립 예정을 취소할 때 연·월 캐시백 예산 행을 모두가 함께
 * 잠근다.
 *
 * <p>탈퇴 정산은 트랜잭션 안에서 적립 예정을 한 건씩 취소하므로 예산 행 락이 모든 탈퇴 요청을 한 줄로 세운다. 트랜잭션 3초·락 대기 2초 제한 아래에서 몇 명까지
 * 제때 끝나는지, 제한에 걸려 실패한 요청은 통째로 롤백돼 아무것도 안 바뀌는지, 성공한 요청만 예산이 정확히 되돌아가는지 본다.
 */
class WalletWithdrawLoadPerfTest extends WalletPerfBase {

  @Autowired WithdrawalService withdrawalService;
  @Autowired PaymentFacade paymentFacade;
  @Autowired Clock clock;

  @Test
  @DisplayName("W5 적립 예정 10건씩 가진 회원 N명이 동시에 탈퇴: 제때 끝나거나 WAL-010·011 로 롤백되고, 성공한 것만 예산이 되돌아간다")
  void W5_적립_10건() {
    run("W5-withdraw-load-p10", 10);
  }

  @Test
  @DisplayName("W5 적립 예정 50건씩 가진 회원 N명이 동시에 탈퇴: 제때 끝나거나 WAL-010·011 로 롤백되고, 성공한 것만 예산이 되돌아간다")
  void W5_적립_50건() {
    run("W5-withdraw-load-p50", 50);
  }

  private void run(String base, int pendingPerWallet) {
    YearMonth month = YearMonth.now(clock);
    long refund = AMOUNT * 2; // 결제로 쓰고 남은 데브머니 = 탈퇴 때 환불할 금액
    runAll(
        base,
        n -> {
          Long merchantId = fixture.merchant();
          List<Member> members = new ArrayList<>();
          // 회원마다 준비가 끝난 시점의 적립 예정 건수(결제마다 적립이 생기지 않을 수 있어, 기대값은 실제로 센 값으로 잡는다)
          Map<Long, Long> pendingBefore = new HashMap<>();
          for (int i = 0; i < n; i++) {
            Member member = wallets.member(AMOUNT * pendingPerWallet + refund);
            for (int k = 0; k < pendingPerWallet; k++) {
              PaymentResponse paid =
                  paymentFacade.pay(
                      PerfFixture.newKey(),
                      fixture.payRequest(member.walletId(), fixture.qr(merchantId, AMOUNT)));
              if (paid.status() != PaymentStatus.COMPLETED) {
                throw new IllegalStateException("준비용 결제가 완료되지 않았습니다: " + paid.status());
              }
            }
            members.add(member);
            pendingBefore.put(member.walletId(), wallets.earningCount(member.walletId(), "PENDING"));
          }
          // 준비가 끝난 시점의 예산 확보액. 탈퇴가 성공한 만큼만 줄어야 한다
          long monthlyBefore = wallets.monthlyReserved(month.getYear(), month.getMonthValue());
          long annualBefore = wallets.annualReserved(month.getYear());
          List<Task> tasks = new ArrayList<>();
          for (Member member : members) {
            String key = PerfFixture.newKey();
            tasks.add(
                Task.of(
                    "settle",
                    () -> {
                      try {
                        withdrawalService.settle(member.userId(), member.walletId(), refund, key);
                        return ConcurrentRunner.OK;
                      } catch (RuntimeException e) {
                        return timeoutOutcome(e);
                      }
                    }));
          }
          return round(
              base,
              n,
              tasks,
              r -> r.count(ConcurrentRunner.OK),
              r -> {
                long withdrawn = 0;
                long failedButIntact = 0;
                long inconsistent = 0;
                long canceledAmount = 0;
                for (Member member : members) {
                  boolean done = "WITHDRAWN".equals(wallets.walletStatus(member.walletId()));
                  long balance = wallets.walletBalance(member.walletId());
                  long ledger = wallets.ledgerSum(member.walletId(), false);
                  long account = wallets.accountBalance(member.userId());
                  long pending = wallets.earningCount(member.walletId(), "PENDING");
                  long canceled = wallets.earningCount(member.walletId(), "CANCELED");
                  canceledAmount += wallets.earningAmount(member.walletId(), "CANCELED");
                  boolean consistent;
                  if (done) {
                    withdrawn++;
                    // 성공: 지갑은 0원, 환불만큼 계좌가 늘고, 회원도 탈퇴, 적립 예정은 모두 취소
                    consistent =
                        balance == 0
                            && ledger == balance
                            && account == Account.INITIAL_BALANCE + refund
                            && "WITHDRAWN".equals(wallets.userStatus(member.userId()))
                            && pending == 0
                            && canceled == pendingBefore.get(member.walletId());
                  } else {
                    // 실패: 통째로 롤백돼 요청 전 그대로(환불·회원 상태·적립 예정 모두 그대로)
                    consistent =
                        balance == refund
                            && ledger == balance
                            && account == Account.INITIAL_BALANCE
                            && "ACTIVE".equals(wallets.userStatus(member.userId()))
                            && pending == pendingBefore.get(member.walletId())
                            && canceled == 0;
                    if (consistent) {
                      failedButIntact++;
                    }
                  }
                  if (!consistent) {
                    inconsistent++;
                  }
                }
                long lockTimeouts = r.count(WalletErrorCode.LOCK_TIMEOUT.getCode());
                long processingTimeouts = r.count(WalletErrorCode.PROCESSING_TIMEOUT.getCode());
                long succeeded = r.count(ConcurrentRunner.OK);
                long monthlyAfter = wallets.monthlyReserved(month.getYear(), month.getMonthValue());
                long annualAfter = wallets.annualReserved(month.getYear());
                boolean budgetOk =
                    monthlyAfter == monthlyBefore - canceledAmount
                        && annualAfter == annualBefore - canceledAmount;
                boolean allExplained = succeeded + lockTimeouts + processingTimeouts == tasks.size();
                boolean ok =
                    allExplained
                        && inconsistent == 0
                        && withdrawn == succeeded
                        && budgetOk;
                return checks(
                    ok,
                    "requests", tasks.size(), "succeeded", succeeded,
                    "lockTimeouts", lockTimeouts, "processingTimeouts", processingTimeouts,
                    "withdrawn", withdrawn, "failedButIntact", failedButIntact,
                    "inconsistentMembers", inconsistent,
                    "pendingPerWallet", pendingPerWallet,
                    "monthlyReservedBefore", monthlyBefore, "monthlyReservedAfter", monthlyAfter,
                    "annualReservedBefore", annualBefore, "annualReservedAfter", annualAfter,
                    "canceledAmount", canceledAmount, "budgetOk", budgetOk,
                    "outcomes", r.counts().toString());
              });
        },
        "pendingPerWallet", pendingPerWallet);
  }

  /** 시간 제한으로 난 실패는 에러 코드(WAL-010·011)를 결과 이름으로 돌려주고, 그 밖의 예외는 그대로 던진다. */
  private static String timeoutOutcome(RuntimeException e) {
    return WalletTimeouts.classify(e).map(WalletErrorCode::getCode).orElseThrow(() -> e);
  }
}
