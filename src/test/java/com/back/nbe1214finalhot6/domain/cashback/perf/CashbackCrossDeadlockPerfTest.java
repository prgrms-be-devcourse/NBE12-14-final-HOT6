package com.back.nbe1214finalhot6.domain.cashback.perf;

import static org.assertj.core.api.Assertions.assertThat;

import com.back.nbe1214finalhot6.domain.auth.entity.User;
import com.back.nbe1214finalhot6.domain.auth.entity.UserRole;
import com.back.nbe1214finalhot6.domain.auth.repository.UserRepository;
import com.back.nbe1214finalhot6.domain.auth.service.WithdrawalService;
import com.back.nbe1214finalhot6.domain.cashback.dto.MonthlyBudgetRequest;
import com.back.nbe1214finalhot6.domain.cashback.service.CashbackBudgetCloseProcessor;
import com.back.nbe1214finalhot6.domain.cashback.service.CashbackBudgetService;
import com.back.nbe1214finalhot6.domain.cashback.service.CashbackPayoutService;
import com.back.nbe1214finalhot6.domain.cashback.service.CashbackService;
import com.back.nbe1214finalhot6.domain.wallet.entity.Wallet;
import com.back.nbe1214finalhot6.domain.wallet.repository.WalletRepository;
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
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * C12. 교차 교착 탐색. 락 순서를 코드로 점검했을 때 뒤집힐 수 있다고 본 세 경로를 많은 스레드로 섞어 {@code deadlocks = 0} 인지 본다.
 *
 * <ul>
 *   <li>C12-1 탈퇴 순회: 지갑 2개를 동시에 탈퇴시킨다. 두 지갑의 대기 적립이 두 달에 걸쳐 있고 쌓인 순서가 서로 반대다. 탈퇴는 대기 적립을 훑으며 건마다 연 예산,
 *       월 예산을 잠그므로 두 달이 서로 다른 해이면 연 예산 행을 서로 반대 순서로 잠글 수 있다. 같은 해의 두 달은 대조군이다.
 *   <li>C12-2 마감 대 취소: 월 예산 마감(남은 예산 이월)과 같은 달·다음 달 적립 취소를 섞는다. 같은 해(3월→4월)와 해를 넘기는 경우(12월→1월)
 *   <li>C12-3 섞기: 지급 배치, 직접 취소, 탈퇴를 같은 지갑·두 달(서로 다른 해)에 동시에 건다
 * </ul>
 *
 * <p>적립 예정 건은 SQL 로 만들고 월·연 예산 확보액과 월 한도 사용량도 같은 값으로 맞춘다. 판정: ① 교착 0, 모든 작업 성공 ② 월 확보 = 적립 예정 합계, 월 지급 =
 * 지급 완료 + 회수 합계, 연 예산도 같은 증가분 ③ 월 한도 사용량 = 적립 예정 + 지급 완료 합계 ④ 지갑 캐시백 잔액 = 원장 합계 = 지급 완료 합계(회수된 건은 빠진다).
 */
@Tag("perf")
@IntegrationTest
@Import({PerfFixture.class, StatementProxyConfig.class})
@TestPropertySource(
    properties = {
      "spring.datasource.hikari.maximum-pool-size=10",
      "spring.datasource.hikari.connection-init-sql=${perf.lockLog.init:select 1}"
    })
class CashbackCrossDeadlockPerfTest {

  private static final long EARN = 300L;
  private static final BigDecimal RATE = new BigDecimal("0.03");
  private static final Duration TIMEOUT = Duration.ofMinutes(5);
  private static final String RESULT_DIR = "cashback/C12";
  private static final long ANNUAL_TOTAL = 10_000_000_000L;
  // 앞선 시험(C3~C5: 2200~2400년대)과 달이 겹치지 않게 2500년부터. 한 라운드가 두 해를 쓴다
  private static final AtomicInteger YEAR_SEQ = new AtomicInteger(2500);
  private static final AtomicLong PAYMENT_SEQ =
      new AtomicLong(8_000_000_000_000L + System.nanoTime() % 1_000_000_000L);
  private static final AtomicLong USER_SEQ = new AtomicLong(System.nanoTime() % 1_000_000L);

  /** 한 경우: 두 달이 서로 다른 해인지, 지갑 수, 지갑당 달당 적립 건수. */
  private record Case(String label, boolean crossYear, int wallets, int perMonth) {}

  @Autowired PerfFixture fixture;
  @Autowired WithdrawalService withdrawalService;
  @Autowired CashbackService cashbackService;
  @Autowired CashbackBudgetService budgetService;
  @Autowired CashbackBudgetCloseProcessor closeProcessor;
  @Autowired CashbackPayoutService payoutService;
  @Autowired UserRepository userRepository;
  @Autowired WalletRepository walletRepository;
  @Autowired DataSource dataSource;
  @Autowired JdbcTemplate jdbc;
  @Autowired MutableClock clock;
  @Autowired PlatformTransactionManager txManager;

  Environment env;
  PerfObserver observer;

  @BeforeEach
  void setUp() {
    env = PerfReport.environment(dataSource);
    observer = new PerfObserver(dataSource, RESULT_DIR);
  }

  @Test
  @DisplayName("C12-1 탈퇴 순회: 두 달에 걸친 대기 적립을 서로 반대 순서로 가진 지갑 2개 동시 탈퇴")
  void C12_1_탈퇴_순회() {
    run(
        "C12-1-withdraw",
        List.of(new Case("cross-year", true, 8, 20), new Case("same-year", false, 8, 20)),
        this::withdrawRound);
  }

  @Test
  @DisplayName("C12-2 마감 대 취소: 월 마감 2건과 같은 달·다음 달 적립 취소")
  void C12_2_마감_대_취소() {
    run(
        "C12-2-close",
        List.of(new Case("same-year", false, 6, 20), new Case("cross-year", true, 6, 20)),
        this::closeRound);
  }

  @Test
  @DisplayName("C12-3 섞기: 지급 배치 + 직접 취소 + 탈퇴를 같은 지갑·두 달에 동시에")
  void C12_3_섞기() {
    run("C12-3-mix", List.of(new Case("cross-year", true, 16, 10)), this::mixRound);
  }

  private void run(String base, List<Case> cases, Function<Case, Round> prepare) {
    String scenario = observer.scenario(base);
    List<String> violations = new ArrayList<>();
    observer.reset();
    for (Case c : cases) {
      Map<String, Object> conditions = new LinkedHashMap<>(PerfObserver.conditions(1, "earnings", c.wallets() * 2 * c.perMonth()));
      conditions.put("crossYear", c.crossYear());
      conditions.put("wallets", c.wallets());
      conditions.put("perMonth", c.perMonth());
      violations.addAll(
          PerfRounds.measure(scenario, c.label(), conditions, PerfRounds.rounds(), false, TIMEOUT, env, () -> prepare.apply(c)));
    }
    assertThat(violations).as("불변 조건 위반").isEmpty();
  }

  // ---------- 라운드 ----------

  /** 지갑 8개를 둘씩 짝지어(앞 지갑은 첫째 달 먼저, 뒤 지갑은 둘째 달 먼저 쌓음) 동시에 탈퇴시킨다. */
  private Round withdrawRound(Case c) {
    Seed s = seed(c, false, true);
    PerfObserver.Session session = observer.begin();
    List<Task> tasks = new ArrayList<>();
    for (Member m : s.members) {
      tasks.add(Task.of("withdraw", () -> {
        withdrawalService.settle(m.userId, m.walletId, 0L, "k" + m.walletId);
        return "OK";
      }));
    }
    return Round.of(
        tasks,
        result -> {
          long ok = result.count("OK");
          Map<String, Object> common = session.finish("C12-1-withdraw", tasks.size(), result, ok);
          Map<String, Object> inv = invariants(s);
          long withdrawn = count("select count(*) from wallet where id between ? and ? and status = 'WITHDRAWN'", s.walletFrom, s.walletTo);
          long pendingLeft = count("select count(*) from cashback_earning where wallet_id between ? and ? and status = 'PENDING'", s.walletFrom, s.walletTo);
          boolean good =
              ok == tasks.size()
                  && withdrawn == s.members.size()
                  && pendingLeft == 0
                  && (boolean) inv.get("ok")
                  && ((Number) common.get("deadlocks")).longValue() == 0;
          Map<String, Object> checks =
              new LinkedHashMap<>(PerfRounds.checks(good, "withdrawOk", ok, "withdrawn", withdrawn, "pendingLeft", pendingLeft, "errors", result.exampleMessages()));
          checks.putAll(inv);
          checks.putAll(common);
          return checks;
        });
  }

  /** 첫째 달 마감 2건과, 두 달의 적립 중 3건에 1건 취소(8개 스레드)를 동시에 건다. */
  private Round closeRound(Case c) {
    Seed s = seed(c, false, false);
    PerfObserver.Session session = observer.begin();
    AtomicInteger closed = new AtomicInteger();
    AtomicInteger skipped = new AtomicInteger();
    List<Task> tasks = new ArrayList<>();
    for (int i = 0; i < 2; i++) {
      tasks.add(Task.of("close", () -> {
        switch (closeProcessor.close(s.budgetIds.get(0))) {
          case CLOSED -> closed.incrementAndGet();
          case SKIPPED -> skipped.incrementAndGet();
          default -> throw new IllegalStateException("예상 밖 마감 결과");
        }
        return "OK";
      }));
    }
    long total = s.lastPayment - s.firstPayment + 1;
    int cancellers = 8;
    for (int w = 0; w < cancellers; w++) {
      int worker = w;
      tasks.add(Task.of("cancel", () -> {
        for (long k = worker; k < total; k += cancellers) {
          if (k % 3 == 0) {
            cancelLikePayment(s.firstPayment + k);
          }
        }
        return "OK";
      }));
    }
    return Round.of(
        tasks,
        result -> {
          long ok = result.count("OK");
          Map<String, Object> common = session.finish("C12-2-close", tasks.size(), result, ok);
          Map<String, Object> inv = invariants(s);
          long closedRows = count("select count(*) from cashback_monthly_budget where id = ? and status = 'CLOSED'", s.budgetIds.get(0));
          long transfers = count("select count(*) from cashback_budget_transfer where from_monthly_budget_id = ?", s.budgetIds.get(0));
          boolean good =
              ok == tasks.size()
                  && closed.get() == 1
                  && skipped.get() == 1
                  && closedRows == 1
                  && transfers == 1
                  && (boolean) inv.get("ok")
                  && ((Number) common.get("deadlocks")).longValue() == 0;
          Map<String, Object> checks =
              new LinkedHashMap<>(PerfRounds.checks(good, "tasksOk", ok, "closed", closed.get(), "skipped", skipped.get(), "transferRows", transfers, "errors", result.exampleMessages()));
          checks.putAll(inv);
          checks.putAll(common);
          return checks;
        });
  }

  /** 지급 배치 1개, 직접 취소 4개(7건에 1건), 지갑 4개의 탈퇴를 같은 순간에 시작한다. 이미 지급된 건의 취소는 회수로 이어진다. */
  private Round mixRound(Case c) {
    Seed s = seed(c, true, true);
    PerfObserver.Session session = observer.begin();
    AtomicInteger paid = new AtomicInteger();
    List<Task> tasks = new ArrayList<>();
    tasks.add(Task.of("payout", () -> {
      paid.addAndGet(payoutService.run().paid());
      return "OK";
    }));
    long total = s.lastPayment - s.firstPayment + 1;
    int cancellers = 4;
    for (int w = 0; w < cancellers; w++) {
      int worker = w;
      tasks.add(Task.of("cancel", () -> {
        awaitPaid(s, total / 4);
        for (long k = worker; k < total; k += cancellers) {
          if (k % 7 == 0) {
            try {
              cancelLikePayment(s.firstPayment + k);
            } catch (com.back.nbe1214finalhot6.common.exception.BusinessException e) {
              // 탈퇴한 지갑의 지급 건 회수는 거절된다(WAL-002). 규칙대로의 결과다
            }
          }
        }
        return "OK";
      }));
    }
    // 탈퇴시키는 지갑은 모두 같은 순서로 쌓은 것(짝수 번째)만 고른다. 탈퇴끼리의 순서 뒤집힘은 C12-1 이 따로 본다
    for (int i = 0; i < 4; i++) {
      Member m = s.members.get(i * 2);
      tasks.add(Task.of("withdraw", () -> {
        withdrawalService.settle(m.userId, m.walletId, 0L, "k" + m.walletId);
        return "OK";
      }));
    }
    return Round.of(
        tasks,
        result -> {
          long ok = result.count("OK");
          Map<String, Object> common = session.finish("C12-3-mix", tasks.size(), result, ok);
          Map<String, Object> inv = invariants(s);
          long withdrawn = count("select count(*) from wallet where id between ? and ? and status = 'WITHDRAWN'", s.walletFrom, s.walletTo);
          boolean good =
              ok == tasks.size()
                  && withdrawn == 4
                  && (boolean) inv.get("ok")
                  && ((Number) common.get("deadlocks")).longValue() == 0;
          Map<String, Object> checks =
              new LinkedHashMap<>(PerfRounds.checks(good, "tasksOk", ok, "paid", paid.get(), "withdrawn", withdrawn, "errors", result.exampleMessages()));
          checks.putAll(inv);
          checks.putAll(common);
          return checks;
        });
  }

  /** 지급 배치가 이 라운드의 건을 target 개 이상 지급할 때까지 기다린다(10초 뒤에는 출발). 지급된 건의 취소(회수)도 섞이게 한다. */
  private void awaitPaid(Seed s, long target) throws InterruptedException {
    long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
    while (count("select count(*) from cashback_earning where payment_id between ? and ? and status = 'PAID'", s.firstPayment, s.lastPayment) < target
        && System.nanoTime() < deadline) {
      Thread.sleep(5);
    }
  }

  /**
   * 결제 취소와 같은 순서로 취소한다: 지갑 행을 먼저 잠그고 적립을 취소한다(PaymentCancelService 가 지갑 환급 뒤에 부른다).
   *
   * <p>보호 장치 제거 실험: {@code -PperfVariant=wallet-last} 이면 순서를 뒤집어 적립을 먼저 취소하고 지갑을 나중에 잠근다. 지급 배치·탈퇴(지갑 → 적립)와 반대
   * 순서가 되므로 시험이 교착을 잡아야 한다.
   */
  private void cancelLikePayment(long paymentId) {
    long walletId = id("select wallet_id from cashback_earning where payment_id = ?", paymentId);
    boolean walletLast = "wallet-last".equals(PerfRounds.variant());
    new TransactionTemplate(txManager)
        .executeWithoutResult(
            status -> {
              if (walletLast) {
                cashbackService.cancel(paymentId);
                walletRepository.findByIdForUpdate(walletId).orElseThrow();
              } else {
                walletRepository.findByIdForUpdate(walletId).orElseThrow();
                cashbackService.cancel(paymentId);
              }
            });
  }

  // ---------- 준비 ----------

  private record Member(long userId, long walletId) {}

  /** 한 라운드의 두 달, 지갑, 적립 범위. annual0 은 시드 직후의 연 예산 확보·지급액(연도별). */
  private record Seed(
      List<YearMonth> months,
      List<Long> budgetIds,
      List<Member> members,
      long walletFrom,
      long walletTo,
      long firstPayment,
      long lastPayment,
      Map<Integer, long[]> annual0,
      Map<YearMonth, Long> seededReserved) {}

  /**
   * 두 달(해를 넘기면 12월과 다음 해 1월, 아니면 3월과 4월)의 예산과 지갑, 대기 적립을 만든다. 짝수 번째 지갑은 첫째 달 건을 먼저, 홀수 번째 지갑은 둘째 달 건을 먼저
   * 쌓는다(탈퇴가 훑는 순서가 서로 반대가 된다).
   *
   * @param payableNow 지급 예정 시각을 지난 건으로 만들지(아니면 30일 뒤라 배치 대상이 아니다)
   * @param users 지갑마다 회원 행도 만들지(탈퇴 서비스가 회원을 본다)
   */
  private Seed seed(Case c, boolean payableNow, boolean users) {
    clock.reset();
    int year = YEAR_SEQ.getAndAdd(2);
    List<YearMonth> months =
        c.crossYear()
            ? List.of(YearMonth.of(year, 12), YearMonth.of(year + 1, 1))
            : List.of(YearMonth.of(year, 3), YearMonth.of(year, 4));
    long monthAllocation = (long) c.wallets() * c.perMonth() * EARN * 4;
    List<Long> budgetIds = new ArrayList<>();
    for (YearMonth m : months) {
      budgetService.createAnnualIfAbsent(m.getYear(), ANNUAL_TOTAL);
      budgetService.putMonthly(m.getYear(), m.getMonthValue(), new MonthlyBudgetRequest(monthAllocation, RATE));
      budgetIds.add(id("select id from cashback_monthly_budget where budget_year = ? and budget_month = ?", m.getYear(), m.getMonthValue()));
    }
    LocalDateTime now = LocalDateTime.now(clock);
    List<Member> members = new ArrayList<>();
    long walletFrom = 0;
    for (int i = 0; i < c.wallets(); i++) {
      long userId;
      long walletId;
      if (users) {
        long seq = USER_SEQ.incrementAndGet();
        User user = userRepository.save(User.create("측정" + seq, "c12-" + seq + "@devpay.com", String.format("0108%07d", seq % 10_000_000), "pw", "pin", UserRole.USER));
        userId = user.getId();
        walletId = walletRepository.save(Wallet.create(userId, now)).getId();
      } else {
        userId = 0;
        walletId = fixture.wallet(0);
      }
      if (i == 0) {
        walletFrom = walletId;
      }
      members.add(new Member(userId, walletId));
    }
    long first = PAYMENT_SEQ.get() + 1;
    Timestamp payable = Timestamp.valueOf(payableNow ? now.minusDays(1) : now.plusDays(30));
    Map<YearMonth, Long> seeded = new LinkedHashMap<>();
    for (YearMonth m : months) {
      seeded.put(m, 0L);
    }
    for (int i = 0; i < members.size(); i++) {
      List<YearMonth> order = i % 2 == 0 ? months : List.of(months.get(1), months.get(0));
      for (YearMonth m : order) {
        long from = PAYMENT_SEQ.get() + 1;
        PAYMENT_SEQ.addAndGet(c.perMonth());
        jdbc.update(
            "insert into cashback_earning (payment_id, wallet_id, wallet_used_amount, applied_rate, amount, status,"
                + " requested_at, payable_at, limit_month, created_at)"
                + " select ? + g, ?, 10000, 0.03, ?, 'PENDING', ?, ?, ?, ? from generate_series(0, ?) g",
            from - 1 + 1, members.get(i).walletId(), EARN, payable, payable, Date.valueOf(m.atDay(1)), Timestamp.valueOf(now), c.perMonth() - 1);
        seeded.merge(m, c.perMonth() * EARN, Long::sum);
      }
    }
    long last = PAYMENT_SEQ.get();
    for (YearMonth m : months) {
      Date monthDate = Date.valueOf(m.atDay(1));
      jdbc.update(
          "insert into cashback_monthly_limit (wallet_id, limit_month, used_amount)"
              + " select wallet_id, limit_month, sum(amount) from cashback_earning where limit_month = ? and wallet_id between ? and ? group by wallet_id, limit_month",
          monthDate, walletFrom, walletFrom + c.wallets() - 1);
      jdbc.update(
          "update cashback_monthly_budget set reserved_amount = ? where budget_year = ? and budget_month = ?",
          seeded.get(m), m.getYear(), m.getMonthValue());
      jdbc.update(
          "update cashback_annual_budget set reserved_amount = reserved_amount + ? where budget_year = ?",
          seeded.get(m), m.getYear());
    }
    Map<Integer, long[]> annual0 = new LinkedHashMap<>();
    for (YearMonth m : months) {
      annual0.put(
          m.getYear(),
          new long[] {
            count("select reserved_amount from cashback_annual_budget where budget_year = ?", m.getYear()),
            count("select paid_amount from cashback_annual_budget where budget_year = ?", m.getYear())
          });
    }
    long walletTo = members.get(members.size() - 1).walletId();
    return new Seed(months, budgetIds, members, walletFrom, walletTo, first, last, annual0, seeded);
  }

  // ---------- 확인 ----------

  private Map<String, Object> invariants(Seed s) {
    boolean budgetOk = true;
    Map<Integer, long[]> annualExpected = new LinkedHashMap<>();
    long pendingTotal = 0;
    long paidTotal = 0;
    long clawedTotal = 0;
    for (int i = 0; i < s.months.size(); i++) {
      YearMonth m = s.months.get(i);
      Date monthDate = Date.valueOf(m.atDay(1));
      long pending = sum(monthDate, "PENDING");
      long paid = sum(monthDate, "PAID");
      long clawed = sum(monthDate, "CLAWED_BACK");
      long[] b = jdbc.queryForObject(
          "select reserved_amount, paid_amount from cashback_monthly_budget where id = ?",
          (rs, n) -> new long[] {rs.getLong(1), rs.getLong(2)},
          s.budgetIds.get(i));
      budgetOk &= b[0] == pending && b[1] == paid + clawed;
      long[] e = annualExpected.computeIfAbsent(m.getYear(), y -> new long[2]);
      e[0] += pending - s.seededReserved.get(m);
      e[1] += paid + clawed;
      pendingTotal += pending;
      paidTotal += paid;
      clawedTotal += clawed;
    }
    for (var entry : annualExpected.entrySet()) {
      long reserved = count("select reserved_amount from cashback_annual_budget where budget_year = ?", entry.getKey());
      long paid = count("select paid_amount from cashback_annual_budget where budget_year = ?", entry.getKey());
      long[] a0 = s.annual0.get(entry.getKey());
      budgetOk &= reserved - a0[0] == entry.getValue()[0] && paid - a0[1] == entry.getValue()[1];
    }
    long limitMismatch = count(
        "select count(*) from cashback_monthly_limit l where l.wallet_id between ? and ? and l.limit_month in (?, ?)"
            + " and l.used_amount <> coalesce((select sum(e.amount) from cashback_earning e where e.wallet_id = l.wallet_id"
            + " and e.limit_month = l.limit_month and e.status in ('PENDING', 'PAID')), 0)",
        s.walletFrom, s.walletTo, Date.valueOf(s.months.get(0).atDay(1)), Date.valueOf(s.months.get(1).atDay(1)));
    long cashbackSum = count("select coalesce(sum(cashback_balance), 0) from wallet where id between ? and ?", s.walletFrom, s.walletTo);
    long ledgerMismatch = count(
        "select count(*) from wallet w where w.id between ? and ? and w.cashback_balance <> coalesce((select sum(t.amount)"
            + " from wallet_transaction t where t.wallet_id = w.id and t.type in ('CASHBACK_EARN', 'CASHBACK_CLAWBACK')), 0)",
        s.walletFrom, s.walletTo);
    long duplicateEarnLines = count(
        "select count(*) from (select ref_key from wallet_transaction where type = 'CASHBACK_EARN'"
            + " and wallet_id between ? and ? group by ref_key having count(*) > 1) x",
        s.walletFrom, s.walletTo);
    boolean ok = budgetOk && limitMismatch == 0 && ledgerMismatch == 0 && duplicateEarnLines == 0 && cashbackSum == paidTotal;
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("ok", ok);
    m.put("budgetOk", budgetOk);
    m.put("pendingSum", pendingTotal);
    m.put("paidSum", paidTotal);
    m.put("clawedBackSum", clawedTotal);
    m.put("limitMismatchRows", limitMismatch);
    m.put("walletCashbackSum", cashbackSum);
    m.put("ledgerMismatchWallets", ledgerMismatch);
    m.put("duplicateEarnLines", duplicateEarnLines);
    return m;
  }

  private long sum(Date monthDate, String status) {
    return count("select coalesce(sum(amount), 0) from cashback_earning where limit_month = ? and status = ?", monthDate, status);
  }

  private long id(String sql, Object... args) {
    return jdbc.queryForObject(sql, Long.class, args);
  }

  private long count(String sql, Object... args) {
    return jdbc.queryForObject(sql, Long.class, args);
  }
}
