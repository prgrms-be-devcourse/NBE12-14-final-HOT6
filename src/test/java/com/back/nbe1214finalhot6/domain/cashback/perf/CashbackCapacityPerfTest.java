package com.back.nbe1214finalhot6.domain.cashback.perf;

import static org.assertj.core.api.Assertions.assertThat;

import com.back.nbe1214finalhot6.domain.payment.dto.PaymentRequest;
import com.back.nbe1214finalhot6.domain.payment.entity.PaymentStatus;
import com.back.nbe1214finalhot6.domain.payment.service.PaymentFacade;
import com.back.nbe1214finalhot6.domain.wallet.entity.WalletTransactionType;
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
 * C17. 결제 수용량 탐색. 결제 전체 경로({@code PaymentFacade.pay})에 부하를 단계적으로 올려, 몇 명(또는 초당 몇 건)까지 받고 응답이 몇 초까지 늘어나는지, 처리량이 더 늘지 않는 지점이
 * 어디인지 본다. 합격 판정이 아니라 한계 탐색이므로 p99 는 기록만 하고, 매 단계 적립·예산·한도·잔액 불변 조건과 교착 0 만 판정한다.
 *
 * <ul>
 *   <li>닫힌 루프: 사용자 수를 50 → 400 으로 올린다. 한 명이 10건을 응답이 오는 대로 이어서 결제한다(팀 기준 100명 단계 포함)
 *   <li>열린 루프: 응답과 상관없이 도착률을 50 → 300건/초로 올리며 10초씩 요청을 넣는다. 응답이 늦어져도 새 요청이 쌓이는 모양이라 한계를 넘으면 지연이 커진다
 * </ul>
 *
 * <p>QR·지갑은 미리 만들고 결제 호출만 잰다. 점주는 20곳에 고르게 나눠 가맹점 행 쏠림은 배제한다(쏠림은 C19-2). 커넥션 풀은 운영 기본값과 같은 10 이다.
 */
@Tag("perf")
@IntegrationTest
@Import({PerfFixture.class, StatementProxyConfig.class})
@TestPropertySource(
    properties = {
      "spring.datasource.hikari.maximum-pool-size=10",
      "spring.datasource.hikari.connection-init-sql=${perf.lockLog.init:select 1}"
    })
class CashbackCapacityPerfTest {

  private static final long AMOUNT = 10_000L;
  private static final long EARN = 300L; // 3% (PerfFixture 의 기본 요율)
  private static final int MERCHANTS = 20;
  private static final int OPEN_CALLS_PER_WALLET = 5;
  private static final int OPEN_SECONDS = 10;
  private static final Duration TIMEOUT = Duration.ofMinutes(5);
  private static final String RESULT_DIR = "cashback/C17";

  /** 단계. 도착률이 0 이면 닫힌 루프(users 명이 calls 건씩), 아니면 열린 루프(도착률 × 10초 건을 users 지갑에 나눈다). */
  private record Step(String label, int users, int calls, int arrivalRate) {
    int total() {
      return users * calls;
    }

    static Step closed(int users) {
      return new Step("closed-u" + users, users, 10, 0);
    }

    static Step open(int rate) {
      int total = rate * OPEN_SECONDS;
      return new Step("open-r" + rate, total / OPEN_CALLS_PER_WALLET, OPEN_CALLS_PER_WALLET, rate);
    }
  }

  private static final List<Step> STEPS =
      List.of(
          Step.closed(50),
          Step.closed(100),
          Step.closed(200),
          Step.closed(400),
          Step.open(50),
          Step.open(100),
          Step.open(150),
          Step.open(200),
          Step.open(300));

  @Autowired PerfFixture fixture;
  @Autowired PaymentFacade paymentFacade;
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
  @DisplayName("C17 결제 수용량 탐색: 사용자 수·도착률을 단계적으로 올리며 지연·처리량·불변 조건 기록")
  void C17_수용량_탐색() {
    String base = "C17-capacity";
    String scenario = observer.scenario(base);
    List<String> violations = new ArrayList<>();
    observer.reset();
    for (Step s : STEPS) {
      Map<String, Object> conditions = new LinkedHashMap<>(PerfObserver.conditions(s.total(), "amount", AMOUNT));
      conditions.put("step", s.label());
      conditions.put("users", s.users());
      conditions.put("callsPerUser", s.calls());
      conditions.put("arrivalRate", s.arrivalRate());
      conditions.put("merchants", MERCHANTS);
      violations.addAll(
          PerfRounds.measure(
              scenario, s.label(), conditions, PerfRounds.rounds(), true, TIMEOUT, env, () -> round(base, s)));
    }
    assertThat(violations).as("불변 조건 위반").isEmpty();
  }

  private Round round(String base, Step s) {
    List<Long> merchants = new ArrayList<>();
    for (int m = 0; m < MERCHANTS; m++) {
      merchants.add(fixture.merchant());
    }
    List<Long> wallets = new ArrayList<>();
    PaymentRequest[][] requests = new PaymentRequest[s.users()][s.calls()];
    String[][] keys = new String[s.users()][s.calls()];
    List<String> tokens = new ArrayList<>();
    for (int u = 0; u < s.users(); u++) {
      Long walletId = fixture.wallet(AMOUNT * s.calls()); // 정확히 낼 만큼만 넣어 마지막에 잔액 0
      wallets.add(walletId);
      for (int j = 0; j < s.calls(); j++) {
        String token = fixture.qr(merchants.get((u * s.calls() + j) % MERCHANTS), AMOUNT);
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
    if (s.arrivalRate() > 0) {
      // 열린 루프: k번째 요청은 응답과 상관없이 k / 도착률 초에 들어온다. 같은 지갑의 호출은 사용자 수만큼 떨어져 순서를 지킨다
      for (int k = 0; k < s.total(); k++) {
        int user = k % s.users();
        int j = k / s.users();
        tasks.add(
            Task.delayed(
                "pay",
                (long) k * 1000L / s.arrivalRate(),
                () -> {
                  call(keys[user][j], requests[user][j], completed, notCompleted, callNanos);
                  return "OK";
                }));
      }
    } else {
      for (int u = 0; u < s.users(); u++) {
        int user = u;
        tasks.add(
            Task.of(
                "user",
                () -> {
                  for (int j = 0; j < s.calls(); j++) {
                    call(keys[user][j], requests[user][j], completed, notCompleted, callNanos);
                  }
                  return "OK";
                }));
      }
    }

    PerfObserver.Session session = observer.begin();
    return Round.of(
        tasks,
        result -> {
          Map<String, Object> common = session.finish(base, s.total(), result, completed.get());
          long total = s.total();
          long payments = count("select count(*) from payment where wallet_id between ? and ? and status = 'COMPLETED'", walletFrom, walletTo);
          long pending = count("select count(*) from cashback_earning where wallet_id between ? and ? and status = 'PENDING' and amount = ?", walletFrom, walletTo, EARN);
          long earningTotal = count("select coalesce(sum(amount), 0) from cashback_earning where wallet_id between ? and ?", walletFrom, walletTo);
          long monthlyDelta = monthlyReserved(month) - monthlyBefore;
          long annualDelta = annualReserved(month.getYear()) - annualBefore;
          long limitUsed = count("select coalesce(sum(used_amount), 0) from cashback_monthly_limit where wallet_id between ? and ?", walletFrom, walletTo);
          long balances = wallets.stream().mapToLong(fixture::balance).sum();
          long debitLines = wallets.stream().mapToLong(w -> fixture.ledgerLines(w, WalletTransactionType.PAYMENT_DEVMONEY)).sum();
          long usedQr = tokens.stream().filter(t -> "USED".equals(fixture.qrStatus(t))).count();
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
                  && deadlocks == 0;
          Map<String, Object> checks =
              new LinkedHashMap<>(
                  PerfRounds.checks(
                      good,
                      "completed", completed.get(),
                      "notCompleted", notCompleted.get(),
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
                      "callP50Ms", percentileMs(callNanos, 50),
                      "callP95Ms", percentileMs(callNanos, 95),
                      "callP99Ms", percentileMs(callNanos, 99),
                      "callMaxMs", percentileMs(callNanos, 100)));
          checks.putAll(common);
          return checks;
        });
  }

  private void call(
      String key, PaymentRequest request, AtomicInteger completed, AtomicInteger notCompleted, List<Long> callNanos) {
    long t0 = System.nanoTime();
    try {
      PaymentStatus status = paymentFacade.pay(key, request).status();
      (status == PaymentStatus.COMPLETED ? completed : notCompleted).incrementAndGet();
    } catch (RuntimeException e) {
      notCompleted.incrementAndGet();
    }
    callNanos.add(System.nanoTime() - t0);
  }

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
}
