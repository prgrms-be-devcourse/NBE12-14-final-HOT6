package com.back.nbe1214finalhot6.domain.wallet.perf;

import com.back.nbe1214finalhot6.domain.wallet.entity.Account;
import com.back.nbe1214finalhot6.domain.wallet.entity.WalletTransactionType;
import com.back.nbe1214finalhot6.domain.wallet.perf.WalletPerfFixture.Member;
import com.back.nbe1214finalhot6.domain.wallet.service.ChargeService;
import com.back.nbe1214finalhot6.support.perf.ConcurrentRunner;
import com.back.nbe1214finalhot6.support.perf.ConcurrentRunner.Task;
import com.back.nbe1214finalhot6.support.perf.PerfFixture;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * W2-same-key. 같은 멱등키로 충전을 동시에 → 락 안에서 멱등키 확인, (지갑, 멱등키) 유니크 제약.
 *
 * <p>같은 키의 요청이 몇 개가 몰려도 충전은 1번만 반영돼야 하고, 모의계좌에서도 1번만 빠져야 한다.
 */
class WalletSameKeyPerfTest extends WalletPerfBase {

  private static final String W2 = "W2-same-key";

  @Autowired ChargeService chargeService;

  @Test
  @DisplayName("W2 같은 멱등키로 충전을 동시에: 충전은 1번만 반영되고 계좌에서도 1번만 빠진다")
  void W2_같은_키_충전() {
    runAll(
        W2,
        n -> {
          Member member = wallets.member(0);
          String key = PerfFixture.newKey();
          List<Task> tasks = new ArrayList<>();
          for (int i = 0; i < n; i++) {
            tasks.add(
                Task.of(
                    "charge",
                    () -> {
                      chargeService.charge(member.walletId(), AMOUNT, key);
                      return ConcurrentRunner.OK;
                    }));
          }
          return round(
              W2,
              n,
              tasks,
              r -> r.count(ConcurrentRunner.OK),
              r -> {
                long rows = wallets.chargeRows(member.walletId());
                long lines =
                    wallets.ledgerLines(member.walletId(), WalletTransactionType.CHARGE);
                long balance = wallets.walletBalance(member.walletId());
                long ledger = wallets.ledgerSum(member.walletId(), false);
                long account = wallets.accountBalance(member.userId());
                long accountLedger = wallets.accountLedgerSum(member.userId());
                boolean ok =
                    r.count(ConcurrentRunner.OK) == n
                        && rows == 1
                        && lines == 1
                        && balance == AMOUNT
                        && ledger == balance
                        && account == Account.INITIAL_BALANCE - AMOUNT
                        && accountLedger == account;
                return checks(
                    ok,
                    "requests", n, "succeeded", r.count(ConcurrentRunner.OK),
                    "chargeRows", rows, "chargeLines", lines,
                    "walletBalance", balance, "expectedWalletBalance", AMOUNT,
                    "accountBalance", account,
                    "expectedAccountBalance", Account.INITIAL_BALANCE - AMOUNT,
                    "outcomes", r.counts().toString());
              });
        });
  }

  @Test
  @DisplayName("W2 요청 1건이 잠그는 행 수: 같은 키로 온 두 번째 충전(진단 실행에서만 센다)")
  void W2_잠그는_행_수() {
    // 이미 반영된 키로 두 번째 요청(멱등 건너뛰기 경로)
    Member same = wallets.member(0);
    String key = PerfFixture.newKey();
    chargeService.charge(same.walletId(), AMOUNT, key);
    observer.recordLockedRows(
        W2,
        "같은 멱등키로 온 두 번째 충전 요청 1건(이미 반영돼 건너뛰는 경로)",
        () -> chargeService.charge(same.walletId(), AMOUNT, key));
  }
}
