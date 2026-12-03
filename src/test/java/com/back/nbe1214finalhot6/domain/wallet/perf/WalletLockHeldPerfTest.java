package com.back.nbe1214finalhot6.domain.wallet.perf;

import com.back.nbe1214finalhot6.domain.wallet.entity.Account;
import com.back.nbe1214finalhot6.domain.wallet.exception.WalletErrorCode;
import com.back.nbe1214finalhot6.domain.wallet.exception.WalletTimeouts;
import com.back.nbe1214finalhot6.domain.wallet.perf.WalletPerfFixture.Member;
import com.back.nbe1214finalhot6.domain.wallet.service.ChargeService;
import com.back.nbe1214finalhot6.domain.wallet.service.RefundService;
import com.back.nbe1214finalhot6.support.perf.ConcurrentRunner;
import com.back.nbe1214finalhot6.support.perf.ConcurrentRunner.Task;
import com.back.nbe1214finalhot6.support.perf.PerfFixture;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.transaction.CannotCreateTransactionException;

/**
 * W4-lock-held. 다른 트랜잭션이 지갑 행 락을 1·5·30초 쥐고 있을 때 충전·환불이 얼마나 기다리나.
 *
 * <p>락 대기 상한(2초)보다 오래 쥐면(5·30초) 2초 근처에 WAL-010 으로 실패하기 시작하고, 상한보다 짧게 쥐면(1초) 기다렸다가 모두 성공한다. 상한을 꺼 두면(개선 전
 * 동작) 락이 풀릴 때까지 기다린다. 어느 쪽이든 성공한 요청만 돈에 반영돼야 한다.
 */
class WalletLockHeldPerfTest extends WalletPerfBase {

  /** 락을 30초 쥐면 연결을 30초(HikariCP 기본값) 넘게 기다리는 요청이 생길 수 있어, 그 실패를 결과 이름으로 따로 센다. */
  private static final String POOL_TIMEOUT = "POOL_TIMEOUT";

  @Autowired ChargeService chargeService;
  @Autowired RefundService refundService;

  // 지갑 락 대기 상한(ms). 0 이하면 상한을 끈 개선 전 동작이다(-PperfWalletLockTimeoutMs=0 -PperfWalletTxTimeoutSeconds=-1 로 끈다)
  @Value("${wallet.lock-timeout-ms:2000}")
  long lockTimeoutMs;

  @Test
  @DisplayName("W4 지갑 락을 1초 쥐면(상한 2초보다 짧음): 기다렸다가 모두 성공한다")
  void W4_락을_1초_쥘_때() {
    lockHeld("W4-lock-held-1s", 1_000);
  }

  @Test
  @DisplayName(
      "W4 다른 트랜잭션이 지갑 락을 5초 쥐고 있으면: 락 대기 상한이 걸려 있으면 2초 근처에 WAL-010 으로 실패하고, 꺼 두면(0) 락이 풀릴 때까지 기다린다")
  void W4_락을_쥐고_있을_때() {
    lockHeld("W4-lock-held", 5_000);
  }

  @Test
  @DisplayName("W4 지갑 락을 30초 쥐면: 락 대기 상한이 걸려 있으면 2초 근처부터 WAL-010 으로 실패하고, 꺼 두면(0) 30초를 기다리거나 연결을 얻지 못한다")
  void W4_락을_30초_쥘_때() {
    lockHeld("W4-lock-held-30s", 30_000);
  }

  private void lockHeld(String scenario, long holdMs) {
    boolean limited = lockTimeoutMs > 0;
    // 상한보다 오래 쥘 때만 시간 초과가 나야 한다
    boolean expectTimeout = limited && holdMs > lockTimeoutMs;
    runAll(
        scenario,
        n -> {
          int charges = Math.max(1, n / 2);
          int refunds = Math.max(1, n - charges);
          long start = AMOUNT * refunds;
          Member member = wallets.member(start);
          // 락을 쥔 쪽은 측정 대상이 아니다. 별도 스레드가 지갑 행을 FOR UPDATE 로 잡고, 첫 요청이 시작되면 holdMs 뒤에 커밋한다
          CountDownLatch acquired = new CountDownLatch(1);
          CountDownLatch started = new CountDownLatch(1);
          CompletableFuture<Void> holder =
              holdWalletLock(member.walletId(), holdMs, acquired, started);
          List<Task> tasks = new ArrayList<>();
          for (int i = 0; i < charges; i++) {
            String key = PerfFixture.newKey();
            tasks.add(
                Task.of(
                    "charge",
                    () -> {
                      awaitLock(acquired, started);
                      try {
                        chargeService.charge(member.walletId(), AMOUNT, key);
                        return ConcurrentRunner.OK;
                      } catch (RuntimeException e) {
                        return timeoutOutcome(e);
                      }
                    }));
          }
          for (int i = 0; i < refunds; i++) {
            String key = PerfFixture.newKey();
            tasks.add(
                Task.of(
                    "refund",
                    () -> {
                      awaitLock(acquired, started);
                      try {
                        refundService.refund(member.walletId(), AMOUNT, key);
                        return ConcurrentRunner.OK;
                      } catch (RuntimeException e) {
                        return timeoutOutcome(e);
                      }
                    }));
          }
          return round(
              scenario,
              n,
              tasks,
              // 오류율 = 시간 제한으로 실패한 요청의 비율(꺼 두면 0)
              r -> r.count(ConcurrentRunner.OK),
              r -> {
                boolean holderDone = true;
                try {
                  holder.get(holdMs + 30_000, TimeUnit.MILLISECONDS);
                } catch (Exception e) {
                  holderDone = false;
                }
                long okCharges = r.counts("charge").getOrDefault(ConcurrentRunner.OK, 0L);
                long okRefunds = r.counts("refund").getOrDefault(ConcurrentRunner.OK, 0L);
                long lockTimeouts = r.count(WalletErrorCode.LOCK_TIMEOUT.getCode());
                long processingTimeouts = r.count(WalletErrorCode.PROCESSING_TIMEOUT.getCode());
                long poolTimeouts = r.count(POOL_TIMEOUT);
                long succeeded = okCharges + okRefunds;
                // 성공한 요청만 반영돼야 한다. 시간 제한으로 실패한 요청은 통째로 롤백돼 돈이 움직이지 않는다
                long expectedWallet = start + AMOUNT * (okCharges - okRefunds);
                long expectedAccount =
                    Account.INITIAL_BALANCE - AMOUNT * okCharges + AMOUNT * okRefunds;
                long balance = wallets.walletBalance(member.walletId());
                long ledger = wallets.ledgerSum(member.walletId(), false);
                long account = wallets.accountBalance(member.userId());
                long accountLedger = wallets.accountLedgerSum(member.userId());
                double fastestMs = r.latency().minMs();
                // WAL-010 으로 가장 빨리 끝난 요청: 락 대기 상한 근처여야 한다(상한을 건 경우)
                double firstLockTimeoutMs =
                    r.samples().stream()
                        .filter(x -> WalletErrorCode.LOCK_TIMEOUT.getCode().equals(x.outcome()))
                        .mapToDouble(x -> x.nanos() / 1_000_000.0)
                        .min()
                        .orElse(-1);
                boolean allExplained =
                    succeeded + lockTimeouts + processingTimeouts + poolTimeouts == tasks.size();
                boolean behavior =
                    expectTimeout
                        ? lockTimeouts >= 1
                            && firstLockTimeoutMs >= lockTimeoutMs * 0.9
                            && firstLockTimeoutMs <= lockTimeoutMs * 1.5
                        // 시간 초과가 나면 안 되는 경우(상한보다 짧게 쥐었거나 상한을 끔): 가장 빠른 요청도 락 보유 시간만큼 기다리고,
                        // 실패는 연결을 얻지 못한 것뿐이어야 한다
                        : lockTimeouts == 0
                            && processingTimeouts == 0
                            && succeeded + poolTimeouts == tasks.size()
                            && fastestMs >= holdMs * 0.9;
                boolean ok =
                    holderDone
                        && allExplained
                        && behavior
                        && balance == expectedWallet
                        && ledger == balance
                        && account == expectedAccount
                        && accountLedger == account;
                return checks(
                    ok,
                    "requests", tasks.size(), "succeeded", succeeded,
                    "lockTimeouts", lockTimeouts, "processingTimeouts", processingTimeouts,
                    "poolTimeouts", poolTimeouts,
                    "holdMs", holdMs, "lockTimeoutMs", lockTimeoutMs,
                    "fastestMs", fastestMs, "firstLockTimeoutMs", firstLockTimeoutMs,
                    "walletBalance", balance, "expectedWalletBalance", expectedWallet,
                    "walletLedgerSum", ledger,
                    "accountBalance", account, "expectedAccountBalance", expectedAccount,
                    "accountLedgerSum", accountLedger,
                    "outcomes", r.counts().toString());
              });
        },
        "holdMs", holdMs,
        "lockTimeoutMs", lockTimeoutMs);
  }

  /** 별도 스레드가 지갑 행을 잠그고, 첫 요청이 시작된 뒤 holdMs 동안 쥐었다가 커밋한다. */
  private CompletableFuture<Void> holdWalletLock(
      Long walletId, long holdMs, CountDownLatch acquired, CountDownLatch started) {
    CompletableFuture<Void> done = new CompletableFuture<>();
    Thread thread =
        new Thread(
            () -> {
              try (Connection connection = dataSource.getConnection()) {
                connection.setAutoCommit(false);
                try (PreparedStatement statement =
                    connection.prepareStatement("select id from wallet where id = ? for update")) {
                  statement.setLong(1, walletId);
                  statement.executeQuery().close();
                }
                acquired.countDown();
                started.await();
                Thread.sleep(holdMs);
                connection.commit();
                done.complete(null);
              } catch (Throwable e) {
                done.completeExceptionally(e);
              } finally {
                acquired.countDown();
              }
            },
            "w4-lock-holder");
    thread.setDaemon(true);
    thread.start();
    return done;
  }

  /** 시간 제한으로 난 실패는 에러 코드(WAL-010·011)나 연결 획득 실패를 결과 이름으로 돌려주고, 그 밖의 예외는 그대로 던진다. */
  private static String timeoutOutcome(RuntimeException e) {
    return WalletTimeouts.classify(e)
        .map(WalletErrorCode::getCode)
        .orElseGet(
            () -> {
              if (e instanceof CannotCreateTransactionException) {
                return POOL_TIMEOUT;
              }
              throw e;
            });
  }

  /** 락을 쥔 쪽이 지갑을 잠근 것을 확인한 뒤에 요청을 시작한다. 첫 요청이 쥔 시간의 시작점이다. */
  private static void awaitLock(CountDownLatch acquired, CountDownLatch started)
      throws InterruptedException {
    acquired.await(30, TimeUnit.SECONDS);
    started.countDown();
  }
}
