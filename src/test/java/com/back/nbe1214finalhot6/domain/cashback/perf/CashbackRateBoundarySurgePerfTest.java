package com.back.nbe1214finalhot6.domain.cashback.perf;

import static org.assertj.core.api.Assertions.assertThat;

import com.back.nbe1214finalhot6.domain.cashback.config.CashbackProperties;
import com.back.nbe1214finalhot6.domain.cashback.dto.CashbackExclusionReason;
import com.back.nbe1214finalhot6.domain.cashback.dto.CashbackReserveRequest;
import com.back.nbe1214finalhot6.domain.cashback.dto.CashbackReserveResponse;
import com.back.nbe1214finalhot6.domain.cashback.dto.MonthlyBudgetRequest;
import com.back.nbe1214finalhot6.domain.cashback.dto.RateReductionRequest;
import com.back.nbe1214finalhot6.domain.cashback.service.CashbackBudgetService;
import com.back.nbe1214finalhot6.domain.cashback.service.CashbackPolicyService;
import com.back.nbe1214finalhot6.domain.cashback.service.CashbackService;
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
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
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
 * C19-1. 요율 경계 직후의 몰림. 요율은 접수 시각({@code requestedAt}) 기준이라, 경계 시각 앞뒤로 접수된 결제가 한꺼번에 들어와도 각자 그 시각의 요율로
 * 적립돼야 한다. 달 중에는 요율을 인하만 할 수 있어서 요율 인상은 새 달의 월 기본 요율로만 일어난다. 그래서 두 경우를 본다.
 *
 * <ul>
 *   <li>C19-new-month: 새 달 1일 0시에 더 높은 기본 요율(3% → 5%)이 시작된 직후. 앞 달에 접수된 지각 요청이 섞인다(앞 달 요율). 높은 요율이라 같은 수요가 대비금
 *       (공지선)과 긴급선을 넘도록 월 배정을 잡는다. 같은 해 경계(1월 → 2월)와 해를 넘기는 경계(12월 → 1월)
 *   <li>C19-rate-cut: 예고해 둔 요율 인하(3% → 2%)의 적용 시각 직후
 * </ul>
 *
 * <p>부하는 두 수준이다. team: 100명이 한 명당 30번 호출(팀 기준, p99 3초 이내). ref: 5 TPS 로 100건(참고 기준, p99 1초 이내). 호출은 {@code
 * reserve} 이고 결제 전체 경로는 세지 않는다(그 쪽은 k6 와 C15 몫). 커넥션 풀은 운영 기본값과 같은 10 이다.
 *
 * <p>판정: ① 요율 오적용 0(접수 시각이 경계 앞이면 옛 요율, 뒤면 새 요율) ② 월·연 예산 확보 합계 = 적립 예정 합계, 예산 초과 0 ③ 공지선·긴급선은 모델이 계산한
 * 건수에서 한 번씩만 일어나고(이력 일치), 그 뒤 요청은 적립 0 ④ 월 한도 사용량 = 확보 합계 ⑤ 결제 실패 0 ⑥ 교착 0 ⑦ 호출 p99 가 수준별 한도 안.
 */
@Tag("perf")
@IntegrationTest
@Import({PerfFixture.class, StatementProxyConfig.class})
@TestPropertySource(
    properties = {
      "spring.datasource.hikari.maximum-pool-size=10",
      "spring.datasource.hikari.connection-init-sql=${perf.lockLog.init:select 1}"
    })
class CashbackRateBoundarySurgePerfTest {

  private static final long AMOUNT = 10_000L;
  private static final BigDecimal OLD_RATE = new BigDecimal("0.03");
  private static final BigDecimal NEW_RATE = new BigDecimal("0.05");
  private static final BigDecimal CUT_RATE = new BigDecimal("0.02");
  private static final long OLD_EARN = 300L;
  private static final long NEW_EARN = 500L;
  private static final long CUT_EARN = 200L;
  private static final Duration TIMEOUT = Duration.ofMinutes(5);
  private static final String RESULT_DIR = "cashback/C19";
  private static final long ANNUAL_TOTAL = 10_000_000_000L;
  private static final long OLD_MONTH_ALLOCATED = 10_000_000L;
  private static final ZoneId ZONE = ZoneId.of("Asia/Seoul");
  // 다른 시험의 달과 겹치지 않게 2800년부터. 한 라운드가 연도 둘(해를 넘기는 경계)을 쓸 수 있어 2년씩 쓴다
  private static final int FIRST_YEAR = 2800;
  private static final AtomicInteger ROUND_SEQ = new AtomicInteger();
  private static final AtomicLong PAYMENT_SEQ =
      new AtomicLong(6_000_000_000_000L + System.nanoTime() % 1_000_000_000L);

  private enum Kind {
    NEW_MONTH,
    RATE_CUT
  }

  /** 부하 수준: 사용자 수, 한 명당 호출 수, 호출 간격(ms, 0이면 몰아서), 호출의 몇 번에 한 번이 경계 앞(지각) 접수인지, p99 한도. */
  private record Level(String name, int users, int calls, long paceMs, int lateEvery, double p99LimitMs) {
    int total() {
      return users * calls;
    }

    int late() {
      return users * (calls / lateEvery);
    }

    int onTime() {
      return total() - late();
    }
  }

  private static final Level TEAM = new Level("team", 100, 30, 0, 10, 3_000);
  private static final Level REF = new Level("ref", 20, 5, 200, 5, 1_000);

  /**
   * 한 경우. share 는 새 달 요청이 월 배정을 얼마나 쓰게 할지를 정한다(NEW_MONTH 에서만): 긴급선이 닿게(chain) 하거나 공지선까지만(notice) 닿게 한다.
   */
  private record Case(String label, Kind kind, Level level, boolean crossYear, boolean chain) {}

  private static final List<Case> NEW_MONTH_CASES =
      List.of(
          new Case("new-chain-team", Kind.NEW_MONTH, TEAM, false, true),
          new Case("new-notice-team", Kind.NEW_MONTH, TEAM, false, false),
          new Case("new-chain-team-cross-year", Kind.NEW_MONTH, TEAM, true, true),
          new Case("new-chain-ref", Kind.NEW_MONTH, REF, false, true));
  private static final List<Case> CUT_CASES =
      List.of(
          new Case("cut-team", Kind.RATE_CUT, TEAM, false, false),
          new Case("cut-ref", Kind.RATE_CUT, REF, false, false));

  @Autowired PerfFixture fixture;
  @Autowired CashbackService cashbackService;
  @Autowired CashbackBudgetService budgetService;
  @Autowired CashbackPolicyService policyService;
  @Autowired CashbackProperties properties;
  @Autowired DataSource dataSource;
  @Autowired JdbcTemplate jdbc;
  @Autowired MutableClock clock;

  Environment env;
  PerfObserver observer;

  @BeforeEach
  void setUp() {
    env = PerfReport.environment(dataSource);
    observer = new PerfObserver(dataSource, RESULT_DIR);
  }

  @AfterEach
  void restoreClock() {
    clock.reset();
  }

  @Test
  @DisplayName("C19-new-month 새 달 1일 0시 요율 인상(3→5%) 직후 몰림: 접수 시각대로 적립, 공지선·긴급선은 한 번씩")
  void C19_새_달_요율_인상_직후_몰림() {
    run("C19-new-month", NEW_MONTH_CASES);
  }

  @Test
  @DisplayName("C19-rate-cut 예고한 요율 인하(3→2%) 적용 시각 직후 몰림: 접수 시각대로 적립")
  void C19_요율_인하_적용_직후_몰림() {
    run("C19-rate-cut", CUT_CASES);
  }

  private void run(String base, List<Case> cases) {
    String scenario = observer.scenario(base);
    List<String> violations = new ArrayList<>();
    observer.reset();
    for (Case c : cases) {
      Map<String, Object> conditions = new LinkedHashMap<>(PerfObserver.conditions(c.level().total(), "amount", AMOUNT));
      conditions.put("level", c.level().name());
      conditions.put("users", c.level().users());
      conditions.put("callsPerUser", c.level().calls());
      conditions.put("paceMs", c.level().paceMs());
      conditions.put("crossYear", c.crossYear());
      violations.addAll(
          PerfRounds.measure(
              scenario, c.label(), conditions, PerfRounds.rounds(), true, TIMEOUT, env, () -> round(c)));
    }
    assertThat(violations).as("불변 조건 위반").isEmpty();
  }

  // ---------- 라운드 ----------

  private Round round(Case c) {
    Level lv = c.level();
    boolean newMonth = c.kind() == Kind.NEW_MONTH;
    int seq = ROUND_SEQ.getAndIncrement();
    int baseYear = FIRST_YEAR + seq * 2;

    // 경계: 새 달이면 새 달 1일 0시, 인하면 적용 시각. 지난 달은 배정할 수 없으므로 시계를 현재로 둔 채 예산을 만든다
    YearMonth newMonth0;
    YearMonth oldMonth;
    LocalDateTime boundary;
    clock.reset();
    long newAllocated;
    if (newMonth) {
      oldMonth = c.crossYear() ? YearMonth.of(baseYear, 12) : YearMonth.of(baseYear, 1);
      newMonth0 = oldMonth.plusMonths(1);
      boundary = newMonth0.atDay(1).atStartOfDay();
      newAllocated = allocationFor(lv.onTime(), c.chain());
    } else {
      newMonth0 = YearMonth.of(baseYear, 3);
      oldMonth = newMonth0;
      boundary = newMonth0.atDay(25).atStartOfDay();
      newAllocated = (long) lv.total() * OLD_EARN * 20; // 선에 닿지 않는 넉넉한 배정
    }
    Set<Integer> years = new LinkedHashSet<>(List.of(oldMonth.getYear(), newMonth0.getYear()));
    for (int y : years) {
      budgetService.createAnnualIfAbsent(y, ANNUAL_TOTAL);
    }
    if (newMonth) {
      budgetService.putMonthly(oldMonth.getYear(), oldMonth.getMonthValue(), new MonthlyBudgetRequest(OLD_MONTH_ALLOCATED, OLD_RATE));
      budgetService.putMonthly(newMonth0.getYear(), newMonth0.getMonthValue(), new MonthlyBudgetRequest(newAllocated, NEW_RATE));
    } else {
      budgetService.putMonthly(newMonth0.getYear(), newMonth0.getMonthValue(), new MonthlyBudgetRequest(newAllocated, OLD_RATE));
      clock.set(newMonth0.atDay(15).atTime(12, 0).atZone(ZONE).toInstant());
      policyService.reduceRate(new RateReductionRequest(CUT_RATE, boundary, "C19 시험"), 1L);
    }
    long newBudgetId = budgetIdOf(newMonth0);
    long oldBudgetId = budgetIdOf(oldMonth);
    Map<Integer, Long> annualBefore = new LinkedHashMap<>();
    for (int y : years) {
      annualBefore.put(y, annualReserved(y));
    }
    BigDecimal contingency = BigDecimal.valueOf(count("select contingency_amount from cashback_monthly_budget where id = ?", newBudgetId));
    long newEarn = newMonth ? NEW_EARN : CUT_EARN;
    BigDecimal newRate = newMonth ? NEW_RATE : CUT_RATE;

    // 요청을 미리 만든다. 사용자 u 의 j번째 호출은 lateEvery 번에 한 번이 경계 앞 접수(지각)다
    long firstPaymentId = PAYMENT_SEQ.get() + 1;
    CashbackReserveRequest[][] requests = new CashbackReserveRequest[lv.users()][lv.calls()];
    boolean[][] late = new boolean[lv.users()][lv.calls()];
    long firstWallet = 0;
    for (int u = 0; u < lv.users(); u++) {
      Long walletId = fixture.wallet(0);
      if (u == 0) {
        firstWallet = walletId;
      }
      for (int j = 0; j < lv.calls(); j++) {
        late[u][j] = j % lv.lateEvery() == lv.lateEvery() - 1;
        int offset = 1 + (u * lv.calls() + j) % 3_000;
        LocalDateTime at = late[u][j] ? boundary.minusSeconds(offset) : boundary.plusSeconds(offset);
        requests[u][j] =
            new CashbackReserveRequest(PAYMENT_SEQ.incrementAndGet(), walletId, true, AMOUNT, at);
      }
    }
    long lastPaymentId = PAYMENT_SEQ.get();
    long walletFrom = firstWallet;
    long walletTo = firstWallet + lv.users() - 1;

    AtomicInteger newReserved = new AtomicInteger();
    AtomicInteger newExhausted = new AtomicInteger();
    AtomicInteger lateReserved = new AtomicInteger();
    AtomicInteger lateExhausted = new AtomicInteger();
    AtomicInteger otherOutcome = new AtomicInteger();
    List<Long> callNanos = Collections.synchronizedList(new ArrayList<>());
    List<Task> tasks = new ArrayList<>();
    for (int u = 0; u < lv.users(); u++) {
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
                  CashbackReserveResponse r = cashbackService.reserve(requests[user][j]);
                  callNanos.add(System.nanoTime() - t0);
                  boolean reserved = r.exclusionReason() == CashbackExclusionReason.NONE;
                  boolean exhausted = r.exclusionReason() == CashbackExclusionReason.BUDGET_EXHAUSTED;
                  if (late[user][j]) {
                    (reserved ? lateReserved : exhausted ? lateExhausted : otherOutcome).incrementAndGet();
                  } else {
                    (reserved ? newReserved : exhausted ? newExhausted : otherOutcome).incrementAndGet();
                  }
                }
                return "OK";
              }));
    }

    Model model = model(newAllocated, contingency, newEarn, lv.onTime(), newMonth);
    PerfObserver.Session session = observer.begin();
    return Round.of(
        tasks,
        result -> {
          Map<String, Object> common = session.finish(base(c), lv.total(), result, newReserved.get() + newExhausted.get() + lateReserved.get() + lateExhausted.get());
          long usersOk = result.count("OK");
          long wrongNew =
              count(
                  "select count(*) from cashback_earning where payment_id between ? and ? and requested_at >= ?"
                      + " and status = 'PENDING' and (applied_rate <> ? or amount <> ?)",
                  firstPaymentId, lastPaymentId, Timestamp.valueOf(boundary), newRate, newEarn);
          long wrongOld =
              count(
                  "select count(*) from cashback_earning where payment_id between ? and ? and requested_at < ?"
                      + " and status = 'PENDING' and (applied_rate <> ? or amount <> ?)",
                  firstPaymentId, lastPaymentId, Timestamp.valueOf(boundary), OLD_RATE, OLD_EARN);
          long monthlyNew = reservedOf(newBudgetId);
          long monthlyOld = newMonth ? reservedOf(oldBudgetId) : 0;
          // 지각 요청(경계 앞 접수)은 새 달이면 앞 달 예산에, 인하면 같은 달 예산에 옛 요율로 쌓인다
          long lateAmount = (long) lateReserved.get() * OLD_EARN;
          long expectedNew = model.reserved() * newEarn + (newMonth ? 0 : lateAmount);
          long expectedOld = newMonth ? lateAmount : 0;
          long reservedTotal = expectedNew + expectedOld;
          long monthlyTotal = monthlyNew + monthlyOld;
          long annualDelta = 0;
          for (int y : years) {
            annualDelta += annualReserved(y) - annualBefore.get(y);
          }
          long pending = count("select count(*) from cashback_earning where payment_id between ? and ? and status = 'PENDING'", firstPaymentId, lastPaymentId);
          long excluded =
              count(
                  "select count(*) from cashback_earning where payment_id between ? and ? and status = 'EXCLUDED'"
                      + " and exclusion_reason = 'BUDGET_EXHAUSTED'",
                  firstPaymentId, lastPaymentId);
          long limitUsed =
              count("select coalesce(sum(used_amount), 0) from cashback_monthly_limit where wallet_id between ? and ?", walletFrom, walletTo);
          String status = jdbc.queryForObject("select status from cashback_monthly_budget where id = ?", String.class, newBudgetId);
          List<String> history = history(newBudgetId);
          long policies =
              newMonth
                  ? 0
                  : count(
                      "select count(*) from cashback_policy where starts_at >= ? and starts_at < ?",
                      Timestamp.valueOf(newMonth0.atDay(1).atStartOfDay()),
                      Timestamp.valueOf(newMonth0.plusMonths(1).atDay(1).atStartOfDay()));
          double p99 = percentileMs(callNanos, 99);

          boolean good =
              usersOk == lv.users()
                  && otherOutcome.get() == 0
                  && newReserved.get() == model.reserved()
                  && newExhausted.get() == lv.onTime() - model.reserved()
                  && lateReserved.get() == lv.late()
                  && lateExhausted.get() == 0
                  && wrongNew == 0
                  && wrongOld == 0
                  && monthlyNew == expectedNew
                  && monthlyOld == expectedOld
                  && annualDelta == monthlyTotal
                  && pending == model.reserved() + lateReserved.get()
                  && excluded == newExhausted.get()
                  && limitUsed == reservedTotal
                  && status.equals(model.status())
                  && history.toString().equals(model.history().toString())
                  && (newMonth ? true : policies == 1)
                  && p99 <= lv.p99LimitMs()
                  && ((Number) common.get("deadlocks")).longValue() == 0;
          Map<String, Object> checks =
              new LinkedHashMap<>(
                  PerfRounds.checks(
                      good,
                      "usersOk", usersOk,
                      "newReserved", newReserved.get(),
                      "expectedNewReserved", model.reserved(),
                      "expectedNewReservedAmount", model.reservedAmount(),
                      "newExhausted", newExhausted.get(),
                      "lateReserved", lateReserved.get(),
                      "lateExhausted", lateExhausted.get(),
                      "otherOutcome", otherOutcome.get(),
                      "wrongRateNew", wrongNew,
                      "wrongRateLate", wrongOld,
                      "newMonthAllocated", newAllocated,
                      "monthlyNewReserved", monthlyNew,
                      "monthlyOldReserved", monthlyOld,
                      "annualReservedDelta", annualDelta,
                      "pendingRows", pending,
                      "excludedRows", excluded,
                      "limitUsedSum", limitUsed,
                      "finalStatus", status,
                      "expectedStatus", model.status(),
                      "history", history.toString(),
                      "policyRows", policies,
                      "callP50Ms", percentileMs(callNanos, 50),
                      "callP95Ms", percentileMs(callNanos, 95),
                      "callP99Ms", p99,
                      "callMaxMs", percentileMs(callNanos, 100),
                      "p99LimitMs", lv.p99LimitMs()));
          checks.putAll(common);
          return checks;
        });
  }

  private static String base(Case c) {
    return c.kind() == Kind.NEW_MONTH ? "C19-new-month" : "C19-rate-cut";
  }

  // ---------- 모델: 공지선·긴급선이 닿는 건수 ----------

  /** 새 달 요청이 건당 earn 씩 순서대로 확보될 때의 끝 상태. 판정 규칙은 CashbackBudgetStateService 와 같다(긴급선 먼저, 한 번에 한 단계). */
  private record Model(long reserved, long reservedAmount, String status, List<String> history) {}

  private Model model(long allocated, BigDecimal contingency, long earn, int requests, boolean linesApply) {
    long reserved = 0;
    long reservedAmount = 0;
    String status = "ACTIVE";
    List<String> history = new ArrayList<>();
    if (!linesApply) {
      return new Model(requests, (long) requests * earn, status, history);
    }
    BigDecimal emergencyLine = contingency.multiply(properties.emergencyRatio());
    for (int i = 0; i < requests; i++) {
      if (status.equals("STOPPED") || allocated - reservedAmount < earn) {
        break;
      }
      reserved++;
      reservedAmount += earn;
      BigDecimal remaining = BigDecimal.valueOf(allocated - reservedAmount);
      boolean emergency = remaining.compareTo(emergencyLine) <= 0;
      if (status.equals("ACTIVE") && emergency) {
        history.add("ACTIVE>STOPPED:AUTO_EMERGENCY_LINE");
        status = "STOPPED";
      } else if (status.equals("NOTICED") && emergency) {
        history.add("NOTICED>STOPPED:AUTO_EMERGENCY_LINE");
        status = "STOPPED";
      } else if (status.equals("ACTIVE") && remaining.compareTo(contingency) <= 0) {
        history.add("ACTIVE>NOTICED:AUTO_NOTICE_LINE");
        status = "NOTICED";
      }
    }
    return new Model(reserved, reservedAmount, status, history);
  }

  /** chain: 새 달 요청의 약 70%에서 긴급선에 닿는 배정. notice: 요청을 모두 받고도 남은 예산이 공지선과 긴급선 사이에 있는 배정. 100원 단위로 올린다. */
  private static long allocationFor(int newRequests, boolean chain) {
    double raw = chain ? NEW_EARN * newRequests * 0.7 / 0.95 : NEW_EARN * (double) newRequests / 0.93;
    return (long) Math.ceil(raw / 100.0) * 100;
  }

  // ---------- 확인 ----------

  private long reservedOf(long budgetId) {
    return count("select reserved_amount from cashback_monthly_budget where id = ?", budgetId);
  }

  private long annualReserved(int year) {
    return count("select reserved_amount from cashback_annual_budget where budget_year = ?", year);
  }

  private long budgetIdOf(YearMonth month) {
    return count(
        "select id from cashback_monthly_budget where budget_year = ? and budget_month = ?",
        month.getYear(),
        month.getMonthValue());
  }

  /** 월 예산의 상태 이력 "이전>이후:사유" 목록(발생 순). */
  private List<String> history(long budgetId) {
    return jdbc.query(
        "select from_status, to_status, reason from cashback_budget_state_log where monthly_budget_id = ? order by id",
        (rs, i) -> rs.getString(1) + ">" + rs.getString(2) + ":" + rs.getString(3),
        budgetId);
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
