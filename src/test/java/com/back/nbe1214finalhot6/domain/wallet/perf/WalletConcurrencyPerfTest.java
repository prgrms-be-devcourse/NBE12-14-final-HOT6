package com.back.nbe1214finalhot6.domain.wallet.perf;

import static org.assertj.core.api.Assertions.assertThat;

import com.back.nbe1214finalhot6.domain.auth.service.WithdrawalService;
import com.back.nbe1214finalhot6.domain.payment.dto.PaymentRequest;
import com.back.nbe1214finalhot6.domain.payment.dto.PaymentResponse;
import com.back.nbe1214finalhot6.domain.payment.service.PaymentCancelService;
import com.back.nbe1214finalhot6.domain.payment.service.PaymentFacade;
import com.back.nbe1214finalhot6.domain.wallet.entity.Account;
import com.back.nbe1214finalhot6.domain.wallet.entity.WalletTransactionType;
import com.back.nbe1214finalhot6.domain.wallet.exception.WalletErrorCode;
import com.back.nbe1214finalhot6.domain.wallet.exception.WalletTimeouts;
import com.back.nbe1214finalhot6.domain.wallet.perf.WalletPerfFixture.Member;
import com.back.nbe1214finalhot6.domain.wallet.service.ChargeService;
import com.back.nbe1214finalhot6.domain.wallet.service.RefundService;
import com.back.nbe1214finalhot6.support.IntegrationTest;
import com.back.nbe1214finalhot6.support.perf.ConcurrentRunner;
import com.back.nbe1214finalhot6.support.perf.ConcurrentRunner.Task;
import com.back.nbe1214finalhot6.support.perf.PerfFixture;
import com.back.nbe1214finalhot6.support.perf.PerfObserver;
import com.back.nbe1214finalhot6.support.perf.PerfReport;
import com.back.nbe1214finalhot6.support.perf.PerfReport.Environment;
import com.back.nbe1214finalhot6.support.perf.PerfRounds;
import com.back.nbe1214finalhot6.support.perf.PerfRounds.Round;
import com.back.nbe1214finalhot6.support.perf.RunResult;
import com.back.nbe1214finalhot6.support.perf.stmt.StatementProxyConfig;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.IntFunction;
import java.util.function.ToLongFunction;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;

/**
 * 지갑 동시성 기준값 W1~W3: 돈이 움직이는 요청이 한 지갑에 몰려도 잔액·원장·모의계좌가 맞는가, 그리고 얼마나 걸리나.
 *
 * <ul>
 *   <li>W1 같은 지갑에 충전·환불·결제를 섞어 동시에 → 지갑 행 락(충전·환불은 이어서 모의계좌 락)
 *   <li>W2 같은 멱등키로 충전을 동시에 → 락 안에서 멱등키 확인, (지갑, 멱등키) 유니크 제약
 *   <li>W3 탈퇴 정산과 결제 취소 환급을 동시에 → 지갑 행 락, 탈퇴한 지갑의 환급 거절
 * </ul>
 *
 * <p>커넥션 풀은 운영 기본값과 같은 10 으로 고정한다. 판정 순서는 돈 → 결과 코드 → 속도다. 돈이 틀리면 속도는 보지 않는다.
 */
@Tag("perf")
@IntegrationTest
@Import({PerfFixture.class, WalletPerfFixture.class, StatementProxyConfig.class})
@TestPropertySource(
    properties = {
      "spring.datasource.hikari.maximum-pool-size=10",
      // -PperfLockLog=true 일 때만 측정 연결마다 락 대기 로그를 켠다(아니면 아무 일도 하지 않는 SQL)
      "spring.datasource.hikari.connection-init-sql=${perf.lockLog.init:select 1}"
    })
class WalletConcurrencyPerfTest {

  private static final long AMOUNT = 10_000L;
  private static final Duration TIMEOUT = Duration.ofSeconds(120);
  private static final String W1 = "W1-mixed";
  private static final String W2 = "W2-same-key";
  private static final String W3 = "W3-withdraw-vs-cancel";
  private static final String W4 = "W4-lock-held";
  /** W4 에서 다른 트랜잭션이 지갑 행 락을 쥐고 있는 시간(ms). 타임아웃(락 대기 2초·트랜잭션 3초)보다 길어야 한다. */
  private static final long HOLD_MS = 5_000;

  @Autowired PerfFixture fixture;
  @Autowired WalletPerfFixture wallets;
  @Autowired ChargeService chargeService;
  @Autowired RefundService refundService;
  @Autowired PaymentFacade paymentFacade;
  @Autowired PaymentCancelService cancelService;
  @Autowired WithdrawalService withdrawalService;
  @Autowired DataSource dataSource;

  // 지갑 락 대기 상한(ms). 0 이하면 상한을 끈 개선 전 동작이다(-PperfWalletLockTimeoutMs=0 -PperfWalletTxTimeoutSeconds=-1 로 끈다)
  @Value("${wallet.lock-timeout-ms:2000}")
  long lockTimeoutMs;

  Environment env;
  PerfObserver observer;

  @BeforeEach
  void setUp() {
    fixture.ensureBudget();
    env = PerfReport.environment(dataSource);
    observer = new PerfObserver(dataSource, "wallet/W");
  }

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
  @DisplayName(
      "W4 다른 트랜잭션이 지갑 락을 5초 쥐고 있으면: 락 대기 상한이 걸려 있으면 2초 근처에 WAL-010 으로 실패하고, 꺼 두면(0) 락이 풀릴 때까지 기다려 모두 성공한다")
  void W4_락을_쥐고_있을_때() {
    boolean limited = lockTimeoutMs > 0;
    runAll(
        W4,
        n -> {
          int charges = Math.max(1, n / 2);
          int refunds = Math.max(1, n - charges);
          long start = AMOUNT * refunds;
          Member member = wallets.member(start);
          // 락을 쥔 쪽은 측정 대상이 아니다. 별도 스레드가 지갑 행을 FOR UPDATE 로 잡고, 첫 요청이 시작되면 HOLD_MS 뒤에 커밋한다
          CountDownLatch acquired = new CountDownLatch(1);
          CountDownLatch started = new CountDownLatch(1);
          CompletableFuture<Void> holder = holdWalletLock(member.walletId(), acquired, started);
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
              W4,
              n,
              tasks,
              // 오류율 = 시간 제한으로 실패한 요청의 비율(꺼 두면 0)
              r -> r.count(ConcurrentRunner.OK),
              r -> {
                boolean holderDone = true;
                try {
                  holder.get(30, TimeUnit.SECONDS);
                } catch (Exception e) {
                  holderDone = false;
                }
                long okCharges = r.counts("charge").getOrDefault(ConcurrentRunner.OK, 0L);
                long okRefunds = r.counts("refund").getOrDefault(ConcurrentRunner.OK, 0L);
                long lockTimeouts = r.count(WalletErrorCode.LOCK_TIMEOUT.getCode());
                long processingTimeouts = r.count(WalletErrorCode.PROCESSING_TIMEOUT.getCode());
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
                boolean allExplained = succeeded + lockTimeouts + processingTimeouts == tasks.size();
                boolean behavior =
                    limited
                        ? lockTimeouts >= 1
                            && firstLockTimeoutMs >= lockTimeoutMs * 0.9
                            && firstLockTimeoutMs <= lockTimeoutMs * 1.5
                        // 상한을 끈 경우(개선 전 동작): 모두 성공하고 가장 빠른 요청도 락 보유 시간에 가깝다
                        : succeeded == tasks.size() && fastestMs >= HOLD_MS * 0.9;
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
                    "holdMs", HOLD_MS, "lockTimeoutMs", lockTimeoutMs,
                    "fastestMs", fastestMs, "firstLockTimeoutMs", firstLockTimeoutMs,
                    "walletBalance", balance, "expectedWalletBalance", expectedWallet,
                    "walletLedgerSum", ledger,
                    "accountBalance", account, "expectedAccountBalance", expectedAccount,
                    "accountLedgerSum", accountLedger,
                    "outcomes", r.counts().toString());
              });
        },
        "holdMs", HOLD_MS,
        "lockTimeoutMs", lockTimeoutMs);
  }

  @Test
  @DisplayName("요청 1건이 잠그는 행 수: 충전·환불·결제·같은 키 충전·취소·탈퇴 정산(진단 실행에서만 센다)")
  void 잠그는_행_수() {
    Long merchantId = fixture.merchant();

    // W1: 충전·환불·결제를 한 건씩. 월 한도 같은 "처음이면 새로 만드는 행"은 결제를 한 번 미리 해 둔 상태에서 센다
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

    // W2: 이미 반영된 키로 두 번째 요청(멱등 건너뛰기 경로)
    Member same = wallets.member(0);
    String key = PerfFixture.newKey();
    chargeService.charge(same.walletId(), AMOUNT, key);
    observer.recordLockedRows(
        W2,
        "같은 멱등키로 온 두 번째 충전 요청 1건(이미 반영돼 건너뛰는 경로)",
        () -> chargeService.charge(same.walletId(), AMOUNT, key));

    // W3: 결제 취소 환급과 탈퇴 정산을 서로 다른 회원으로 한 건씩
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

  // ---------- 공통 ----------

  /** 스레드 수마다 예열 1회 + N라운드를 돌리고, 불변 조건이 하나라도 깨지면 실패시킨다(결과는 먼저 저장된다). */
  private void runAll(String base, IntFunction<Round> prepare, Object... extraConditions) {
    String scenario = observer.scenario(base);
    observer.reset();
    List<String> violations = new ArrayList<>();
    Object[] pairs = new Object[2 + extraConditions.length];
    pairs[0] = "amount";
    pairs[1] = AMOUNT;
    System.arraycopy(extraConditions, 0, pairs, 2, extraConditions.length);
    for (int n : PerfRounds.threads()) {
      Map<String, Object> conditions = PerfObserver.conditions(n, pairs);
      violations.addAll(
          PerfRounds.measure(
              scenario, "t" + n, conditions, PerfRounds.rounds(), true, TIMEOUT, env,
              () -> prepare.apply(n)));
    }
    assertThat(violations).as("불변 조건 위반").isEmpty();
  }

  /** 별도 스레드가 지갑 행을 잠그고, 첫 요청이 시작된 뒤 {@link #HOLD_MS} 동안 쥐었다가 커밋한다. */
  private CompletableFuture<Void> holdWalletLock(
      Long walletId, CountDownLatch acquired, CountDownLatch started) {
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
                Thread.sleep(HOLD_MS);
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

  /** 시간 제한으로 난 실패는 에러 코드(WAL-010·011)를 결과 이름으로 돌려주고, 그 밖의 예외는 그대로 던진다. */
  private static String timeoutOutcome(RuntimeException e) {
    return WalletTimeouts.classify(e).map(WalletErrorCode::getCode).orElseThrow(() -> e);
  }

  /** 락을 쥔 쪽이 지갑을 잠근 것을 확인한 뒤에 요청을 시작한다. 첫 요청이 쥔 시간의 시작점이다. */
  private static void awaitLock(CountDownLatch acquired, CountDownLatch started)
      throws InterruptedException {
    acquired.await(30, TimeUnit.SECONDS);
    started.countDown();
  }

  /** 라운드를 준비한 뒤 동시 실행 직전에 표집을 시작하고, 끝나면 공통 지표를 판정 결과에 붙인다. */
  private Round round(
      String base,
      int n,
      List<Task> tasks,
      ToLongFunction<RunResult> okCount,
      Function<RunResult, Map<String, Object>> check) {
    PerfObserver.Session session = observer.begin();
    return Round.of(
        tasks,
        r -> {
          // 판정용 조회가 표집에 섞이지 않게 표집을 먼저 끝낸다
          long ok = okCount.applyAsLong(r);
          Map<String, Object> common = session.finish(base, n, r, ok);
          // 1스레드처럼 종류별로 최소 1건씩 넣으면 실제 요청 수(tasks)가 조건의 n 과 다르다. 처리량·오류율은 실제 요청 수로 다시 계산한다
          int requests = tasks.size();
          if (requests != n) {
            double wallMs = r.wallMillis();
            common.put("throughput_rps", Math.round(requests * 1000.0 / wallMs * 100) / 100.0);
            common.put("ms_per_req", Math.round(wallMs / requests * 100) / 100.0);
            common.put(
                "error_rate_pct", Math.round((requests - ok) * 100.0 / requests * 100) / 100.0);
          }
          Map<String, Object> checks = new LinkedHashMap<>(check.apply(r));
          checks.putAll(common);
          return checks;
        });
  }

  private static long expectedOutcomes(RunResult r, String... expected) {
    List<String> names = List.of(expected);
    return r.counts().entrySet().stream()
        .filter(e -> names.contains(e.getKey()))
        .mapToLong(Map.Entry::getValue)
        .sum();
  }

  private static Map<String, Object> checks(boolean ok, Object... pairs) {
    return PerfRounds.checks(ok, pairs);
  }
}
