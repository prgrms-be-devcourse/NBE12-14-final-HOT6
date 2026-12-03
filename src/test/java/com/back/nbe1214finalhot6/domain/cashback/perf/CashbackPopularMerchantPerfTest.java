package com.back.nbe1214finalhot6.domain.cashback.perf;

import static org.assertj.core.api.Assertions.assertThat;

import com.back.nbe1214finalhot6.domain.payment.dto.PaymentRequest;
import com.back.nbe1214finalhot6.domain.payment.entity.PaymentStatus;
import com.back.nbe1214finalhot6.domain.payment.service.PaymentFacade;
import com.back.nbe1214finalhot6.domain.wallet.entity.WalletTransactionType;
import com.back.nbe1214finalhot6.setting.SettingKey;
import com.back.nbe1214finalhot6.setting.service.OperatorSettingService;
import com.back.nbe1214finalhot6.support.IntegrationTest;
import com.back.nbe1214finalhot6.support.MutableClock;
import com.back.nbe1214finalhot6.support.perf.ConcurrentRunner.Task;
import com.back.nbe1214finalhot6.support.perf.PerfFixture;
import com.back.nbe1214finalhot6.support.perf.PerfObserver;
import com.back.nbe1214finalhot6.support.perf.PerfReport;
import com.back.nbe1214finalhot6.support.perf.PerfReport.Environment;
import com.back.nbe1214finalhot6.support.perf.PerfRounds;
import com.back.nbe1214finalhot6.support.perf.PerfRounds.Round;
import com.back.nbe1214finalhot6.support.perf.stmt.StatementProxyConfig;
import java.time.Duration;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;

/**
 * C19-2. 인기 가맹점 쏠림. 라면·생수처럼 많이 사는 것을 파는 가맹점에 결제가 몰리는 모양을 결제 전체 경로({@code PaymentFacade.pay}: 결제 행 → QR 사용 처리 → 지갑 차감 →
 * 캐시백 적립 예약)로 본다. 캐시백 {@code reserve} 는 가맹점을 모르고 결제 경로에서만 가맹점 행을 읽으므로, 점주 한 곳에 몰려도 공유되는 행이 늘지 않는지가 질문이다.
 *
 * <ul>
 *   <li>C19-2a 점주 쏠림: 100명이 30건씩(3,000건, QR 은 미리 만들어 둔다) 점주 1·2·3곳에 몰아 결제한다. 100곳에 흩어진 경우를 기준선으로 같이 잰다. 참고 수준(5 TPS)도 1곳 몰림으로 잰다
 *   <li>C19-2b 같은 지갑 연속 결제: 한 지갑이 45만 원짜리를 여러 번(순서대로 / 동시에) 결제한다. 지갑 잔액(200만 원)과 월 적립 한도 모두 중간에 닿는다
 * </ul>
 *
 * <p>판정: 2a ① 결제 전부 완료(실패 0) ② 적립 예정 건수·금액(건당 300원) 일치, 월·연 예산 확보 증가분 = 적립 합계 ③ 월 한도 사용량 = 적립 합계 ④ 지갑 잔액 0, 원장 차감 건수 =
 * 결제 건수, QR 사용 처리 = 결제 건수 ⑤ 교착 0 ⑥ 호출 p99 가 수준별 한도 안. 2b ① 잔액만큼만 완료(음수 없음) ② 적립 합계 = min(월 한도, 완료 × 건당 적립), 한도를 넘는 적립 없음 ③ 예산 확보
 * 증가분 = 적립 합계 ④ 교착 0.
 *
 * <p>커넥션 풀은 운영 기본값과 같은 10 이다.
 */
@Tag("perf")
@IntegrationTest
@Import({PerfFixture.class, StatementProxyConfig.class})
@TestPropertySource(
    properties = {
      "spring.datasource.hikari.maximum-pool-size=10",
      "spring.datasource.hikari.connection-init-sql=${perf.lockLog.init:select 1}"
    })
class CashbackPopularMerchantPerfTest {

  private static final long AMOUNT = 10_000L;
  private static final long EARN = 300L; // 3% (PerfFixture 의 기본 요율)
  private static final long BIG_AMOUNT = 450_000L;
  private static final long BIG_EARN = 13_500L;
  private static final long WALLET_FUND = 2_000_000L;
  private static final Duration TIMEOUT = Duration.ofMinutes(5);
  private static final String RESULT_DIR = "cashback/C19-2";

  /**
   * 부하 수준: 사용자 수, 한 명당 호출 수, 호출 간격(ms, 0이면 몰아서), p99 한도, 도착률(건/초, 0이면 닫힌 루프), p99 한도를 판정에 쓸지. 도착률이 있으면 응답과 상관없이 정해진 간격으로 새 요청이
   * 들어오고(열린 루프), 호출 k번은 사용자 k % users 의 몫이다. 한계 근처 값을 보려는 경우라 p99 는 판정이 아니라 기록으로만 둔다.
   */
  private record Level(String name, int users, int calls, long paceMs, double p99LimitMs, int arrivalRate, boolean enforceP99) {
    Level(String name, int users, int calls, long paceMs, double p99LimitMs) {
      this(name, users, calls, paceMs, p99LimitMs, 0, true);
    }

    int total() {
      return users * calls;
    }
  }

  private static final Level TEAM = new Level("team", 100, 30, 0, 3_000);
  private static final Level REF = new Level("ref", 20, 5, 200, 1_000);
  // 한계 근처: C1 의 HTTP 한계(80/s)와 하네스의 예산 행 천장(약 170~200/s) 사이와 그 위에서 같은 도착률로 점주 1곳 대 100곳을 비교한다
  private static final Level ARR100 = new Level("arr100", 200, 10, 0, 3_000, 100, false);
  private static final Level ARR150 = new Level("arr150", 300, 10, 0, 3_000, 150, false);

  private record Case(String label, int merchants, Level level) {}

  private static final List<Case> SURGE_CASES =
      List.of(
          new Case("hot1-team", 1, TEAM),
          new Case("hot2-team", 2, TEAM),
          new Case("hot3-team", 3, TEAM),
          new Case("spread100-team", 100, TEAM),
          new Case("hot1-ref", 1, REF),
          new Case("hot1-arr100", 1, ARR100),
          new Case("spread100-arr100", 100, ARR100),
          new Case("hot1-arr150", 1, ARR150),
          new Case("spread100-arr150", 100, ARR150));

  private record WalletCase(String label, int threads, int attempts) {}

  private static final List<WalletCase> WALLET_CASES =
      List.of(
          new WalletCase("same-wallet-seq", 1, 8),
          new WalletCase("same-wallet-conc", 8, 8),
          new WalletCase("same-wallet-conc60", 60, 60));

  @Autowired PerfFixture fixture;
  @Autowired PaymentFacade paymentFacade;
  @Autowired OperatorSettingService settingService;
  @Autowired DataSource dataSource;
  @Autowired JdbcTemplate jdbc;
  @Autowired MutableClock clock;

  Environment env;
  PerfObserver observer;

  @BeforeEach
  void setUp() {
    fixture.ensureBudget();
    env = PerfReport.environment(dataSource);
    observer = new PerfObserver(dataSource, RESULT_DIR);
  }

  @AfterEach
  void restoreClock() {
    clock.reset();
  }

  @Test
  @DisplayName("C19-2a 인기 가맹점 쏠림: 점주 1·2·3곳에 100명×30건, 적립·예산 정확, 100곳 분산과 비교")
  void C19_2a_점주_쏠림() {
    String base = "C19-2a-merchant-surge";
    String scenario = observer.scenario(base);
    List<String> violations = new ArrayList<>();
    observer.reset();
    for (Case c : SURGE_CASES) {
      Map<String, Object> conditions = new LinkedHashMap<>(PerfObserver.conditions(c.level().total(), "amount", AMOUNT));
      conditions.put("level", c.level().name());
      conditions.put("users", c.level().users());
      conditions.put("callsPerUser", c.level().calls());
      conditions.put("paceMs", c.level().paceMs());
      conditions.put("merchants", c.merchants());
      conditions.put("arrivalRate", c.level().arrivalRate());
      violations.addAll(
          PerfRounds.measure(
              scenario, c.label(), conditions, PerfRounds.rounds(), true, TIMEOUT, env, () -> surgeRound(base, c)));
    }
    assertThat(violations).as("불변 조건 위반").isEmpty();
  }

  @Test
  @DisplayName("C19-2b 같은 지갑이 큰 금액을 연속 결제: 잔액·월 적립 한도가 중간에 닿아도 정확")
  void C19_2b_같은_지갑_연속_결제() {
    String base = "C19-2b-same-wallet";
    String scenario = observer.scenario(base);
    List<String> violations = new ArrayList<>();
    observer.reset();
    for (WalletCase c : WALLET_CASES) {
      Map<String, Object> conditions = new LinkedHashMap<>(PerfObserver.conditions(c.attempts(), "amount", BIG_AMOUNT));
      conditions.put("threads", c.threads());
      conditions.put("walletFund", WALLET_FUND);
      violations.addAll(
          PerfRounds.measure(
              scenario, c.label(), conditions, PerfRounds.rounds(), true, TIMEOUT, env, () -> walletRound(base, c)));
    }
    assertThat(violations).as("불변 조건 위반").isEmpty();
  }

  // ---------- C19-2a ----------

  private Round surgeRound(String base, Case c) {
    Level lv = c.level();
    List<Long> merchants = new ArrayList<>();
    for (int m = 0; m < c.merchants(); m++) {
      merchants.add(fixture.merchant());
    }
    List<Long> wallets = new ArrayList<>();
    PaymentRequest[][] requests = new PaymentRequest[lv.users()][lv.calls()];
    String[][] keys = new String[lv.users()][lv.calls()];
    List<String> tokens = new ArrayList<>();
    for (int u = 0; u < lv.users(); u++) {
      Long walletId = fixture.wallet(AMOUNT * lv.calls()); // 정확히 낼 만큼만 넣어 마지막에 잔액 0
      wallets.add(walletId);
      for (int j = 0; j < lv.calls(); j++) {
        Long merchantId = merchants.get((u * lv.calls() + j) % c.merchants());
        String token = fixture.qr(merchantId, AMOUNT);
        tokens.add(token);
        requests[u][j] = fixture.payRequest(walletId, token);
        keys[u][j] = PerfFixture.newKey();
      }
    }
    long walletFrom = wallets.get(0);
    long walletTo = wallets.get(wallets.size() - 1);
    YearMonth month = YearMonth.now(clock);
    long monthlyBefore = monthlyReserved(month);
    long annualBefore = annualReserved(month.getYear());

    AtomicInteger completed = new AtomicInteger();
    AtomicInteger notCompleted = new AtomicInteger();
    List<Long> callNanos = Collections.synchronizedList(new ArrayList<>());
    List<Task> tasks = new ArrayList<>();
    if (lv.arrivalRate() > 0) {
      // 열린 루프: k번째 요청은 응답과 상관없이 k / 도착률 초에 들어온다
      for (int k = 0; k < lv.total(); k++) {
        int user = k % lv.users();
        int j = k / lv.users();
        tasks.add(
            Task.delayed(
                "pay",
                (long) k * 1000L / lv.arrivalRate(),
                () -> {
                  long t0 = System.nanoTime();
                  try {
                    PaymentStatus status = paymentFacade.pay(keys[user][j], requests[user][j]).status();
                    (status == PaymentStatus.COMPLETED ? completed : notCompleted).incrementAndGet();
                  } catch (RuntimeException e) {
                    notCompleted.incrementAndGet();
                  }
                  callNanos.add(System.nanoTime() - t0);
                  return "OK";
                }));
      }
    }
    for (int u = 0; u < (lv.arrivalRate() > 0 ? 0 : lv.users()); u++) {
      int user = u;
      tasks.add(
          Task.of(
              "user",
              () -> {
                long start = System.nanoTime();
                for (int j = 0; j < lv.calls(); j++) {
                  if (lv.paceMs() > 0) {
                    sleepUntil(start + ((long) j * lv.users() + user) * lv.paceMs() * 1_000_000L);
                  }
                  long t0 = System.nanoTime();
                  try {
                    PaymentStatus status = paymentFacade.pay(keys[user][j], requests[user][j]).status();
                    (status == PaymentStatus.COMPLETED ? completed : notCompleted).incrementAndGet();
                  } catch (RuntimeException e) {
                    notCompleted.incrementAndGet();
                  }
                  callNanos.add(System.nanoTime() - t0);
                }
                return "OK";
              }));
    }

    PerfObserver.Session session = observer.begin();
    return Round.of(
        tasks,
        result -> {
          Map<String, Object> common = session.finish(base, lv.total(), result, completed.get());
          long total = lv.total();
          long usersOk = lv.arrivalRate() > 0 ? result.count("OK") : result.count("OK") * lv.calls();
          long payments = count("select count(*) from payment where wallet_id between ? and ? and status = 'COMPLETED'", walletFrom, walletTo);
          long pending = count("select count(*) from cashback_earning where wallet_id between ? and ? and status = 'PENDING' and amount = ?", walletFrom, walletTo, EARN);
          long earningTotal = count("select coalesce(sum(amount), 0) from cashback_earning where wallet_id between ? and ?", walletFrom, walletTo);
          long monthlyDelta = monthlyReserved(month) - monthlyBefore;
          long annualDelta = annualReserved(month.getYear()) - annualBefore;
          long limitUsed = count("select coalesce(sum(used_amount), 0) from cashback_monthly_limit where wallet_id between ? and ?", walletFrom, walletTo);
          long balances = wallets.stream().mapToLong(fixture::balance).sum();
          long debitLines = wallets.stream().mapToLong(w -> fixture.ledgerLines(w, WalletTransactionType.PAYMENT_DEVMONEY)).sum();
          long usedQr = tokens.stream().filter(t -> "USED".equals(fixture.qrStatus(t))).count();
          double p99 = percentileMs(callNanos, 99);
          long deadlocks = ((Number) common.get("deadlocks")).longValue();

          boolean good =
              completed.get() == total
                  && notCompleted.get() == 0
                  && payments == total
                  && pending == total
                  && earningTotal == total * EARN
                  && monthlyDelta == total * EARN
                  && annualDelta == total * EARN
                  && limitUsed == total * EARN
                  && balances == 0
                  && debitLines == total
                  && usedQr == total
                  && (!lv.enforceP99() || p99 <= lv.p99LimitMs())
                  && usersOk == total
                  && deadlocks == 0;
          Map<String, Object> checks =
              new LinkedHashMap<>(
                  PerfRounds.checks(
                      good,
                      "completed", completed.get(),
                      "notCompleted", notCompleted.get(),
                      "p99Enforced", lv.enforceP99(),
                      "completedPaymentRows", payments,
                      "pendingEarningRows", pending,
                      "earningAmountSum", earningTotal,
                      "expectedEarningAmount", total * EARN,
                      "monthlyReservedDelta", monthlyDelta,
                      "annualReservedDelta", annualDelta,
                      "limitUsedSum", limitUsed,
                      "walletBalanceSum", balances,
                      "debitLines", debitLines,
                      "usedQr", usedQr,
                      "merchants", c.merchants(),
                      "callP50Ms", percentileMs(callNanos, 50),
                      "callP95Ms", percentileMs(callNanos, 95),
                      "callP99Ms", p99,
                      "callMaxMs", percentileMs(callNanos, 100),
                      "p99LimitMs", lv.p99LimitMs(),
                      "p99WithinLimit", p99 <= lv.p99LimitMs()));
          checks.putAll(common);
          return checks;
        });
  }

  // ---------- C19-2b ----------

  private Round walletRound(String base, WalletCase c) {
    long limit = settingService.getLong(SettingKey.CASHBACK_USER_MONTHLY_LIMIT);
    int affordable = (int) (WALLET_FUND / BIG_AMOUNT);
    Long merchantId = fixture.merchant();
    Long walletId = fixture.wallet(WALLET_FUND);
    PaymentRequest[] requests = new PaymentRequest[c.attempts()];
    String[] keys = new String[c.attempts()];
    List<String> tokens = new ArrayList<>();
    for (int i = 0; i < c.attempts(); i++) {
      String token = fixture.qr(merchantId, BIG_AMOUNT);
      tokens.add(token);
      requests[i] = fixture.payRequest(walletId, token);
      keys[i] = PerfFixture.newKey();
    }
    YearMonth month = YearMonth.now(clock);
    long monthlyBefore = monthlyReserved(month);
    long annualBefore = annualReserved(month.getYear());

    AtomicInteger completed = new AtomicInteger();
    AtomicInteger notCompleted = new AtomicInteger();
    AtomicInteger next = new AtomicInteger();
    List<Task> tasks = new ArrayList<>();
    for (int t = 0; t < c.threads(); t++) {
      tasks.add(
          Task.of(
              "pay",
              () -> {
                int i;
                while ((i = next.getAndIncrement()) < c.attempts()) {
                  try {
                    PaymentStatus status = paymentFacade.pay(keys[i], requests[i]).status();
                    (status == PaymentStatus.COMPLETED ? completed : notCompleted).incrementAndGet();
                  } catch (RuntimeException e) {
                    notCompleted.incrementAndGet();
                  }
                }
                return "OK";
              }));
    }

    PerfObserver.Session session = observer.begin();
    return Round.of(
        tasks,
        result -> {
          Map<String, Object> common = session.finish(base, c.attempts(), result, completed.get() + notCompleted.get());
          long completedRows = fixture.payments(walletId, PaymentStatus.COMPLETED);
          long balance = fixture.balance(walletId);
          long expectedEarn = Math.min(limit, (long) affordable * BIG_EARN);
          long earningSum = count("select coalesce(sum(amount), 0) from cashback_earning where wallet_id = ?", walletId);
          long maxEarning = count("select coalesce(max(amount), 0) from cashback_earning where wallet_id = ?", walletId);
          long pendingRows = count("select count(*) from cashback_earning where wallet_id = ? and status = 'PENDING'", walletId);
          long expectedRows = (expectedEarn + BIG_EARN - 1) / BIG_EARN;
          long limitUsed = count("select coalesce(sum(used_amount), 0) from cashback_monthly_limit where wallet_id = ?", walletId);
          long monthlyDelta = monthlyReserved(month) - monthlyBefore;
          long annualDelta = annualReserved(month.getYear()) - annualBefore;
          long usedQr = tokens.stream().filter(t -> "USED".equals(fixture.qrStatus(t))).count();
          long deadlocks = ((Number) common.get("deadlocks")).longValue();

          boolean good =
              completed.get() == affordable
                  && completedRows == affordable
                  && balance == WALLET_FUND - (long) affordable * BIG_AMOUNT
                  && earningSum == expectedEarn
                  && maxEarning <= BIG_EARN
                  && pendingRows == expectedRows
                  && limitUsed == expectedEarn
                  && monthlyDelta == expectedEarn
                  && annualDelta == expectedEarn
                  && usedQr == affordable
                  && deadlocks == 0;
          Map<String, Object> checks =
              new LinkedHashMap<>(
                  PerfRounds.checks(
                      good,
                      "completed", completed.get(),
                      "notCompleted", notCompleted.get(),
                      "expectedCompleted", affordable,
                      "completedPaymentRows", completedRows,
                      "walletBalance", balance,
                      "monthlyLimit", limit,
                      "earningAmountSum", earningSum,
                      "expectedEarningAmount", expectedEarn,
                      "pendingEarningRows", pendingRows,
                      "expectedEarningRows", expectedRows,
                      "maxEarning", maxEarning,
                      "limitUsed", limitUsed,
                      "monthlyReservedDelta", monthlyDelta,
                      "annualReservedDelta", annualDelta,
                      "usedQr", usedQr));
          checks.putAll(common);
          return checks;
        });
  }

  // ---------- 확인 ----------

  private long monthlyReserved(YearMonth month) {
    return count(
        "select reserved_amount from cashback_monthly_budget where budget_year = ? and budget_month = ?",
        month.getYear(),
        month.getMonthValue());
  }

  private long annualReserved(int year) {
    return count("select reserved_amount from cashback_annual_budget where budget_year = ?", year);
  }

  private long count(String sql, Object... args) {
    return jdbc.queryForObject(sql, Long.class, args);
  }

  private static double percentileMs(List<Long> nanos, int percentile) {
    List<Long> sorted;
    synchronized (nanos) {
      sorted = nanos.stream().sorted().toList();
    }
    if (sorted.isEmpty()) {
      return -1;
    }
    int rank = (int) Math.ceil(percentile / 100.0 * sorted.size());
    return Math.round(sorted.get(Math.max(0, rank - 1)) / 10_000.0) / 100.0;
  }

  private static void sleepUntil(long targetNanos) throws InterruptedException {
    long wait = targetNanos - System.nanoTime();
    if (wait > 0) {
      Thread.sleep(wait / 1_000_000L, (int) (wait % 1_000_000L));
    }
  }
}
