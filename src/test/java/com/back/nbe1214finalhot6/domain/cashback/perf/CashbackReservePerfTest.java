package com.back.nbe1214finalhot6.domain.cashback.perf;

import static org.assertj.core.api.Assertions.assertThat;

import com.back.nbe1214finalhot6.domain.cashback.dto.CashbackExclusionReason;
import com.back.nbe1214finalhot6.domain.cashback.dto.CashbackReserveRequest;
import com.back.nbe1214finalhot6.domain.cashback.dto.CashbackReserveResponse;
import com.back.nbe1214finalhot6.domain.cashback.service.CashbackService;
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
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.IntFunction;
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
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * C1. {@code reserve} 구간 계측과 예산 행 경합.
 *
 * <p>결제 트랜잭션 안에서 가장 늦게 잡히는 자원은 예산 행이다(락 순서: 월 한도 → 연 예산 → 월 예산). 서로 다른 지갑이 같은 달 예산에 동시에
 * {@code reserve} 를 부르면 연 예산·월 예산 행에서 줄을 선다. 한계 처리량의 기대값은 1 ÷ 예산 락 보유 시간이다.
 *
 * <ul>
 *   <li>C1-budget: 서로 다른 지갑 N개 × 같은 달 예산(적립 대상). 같은 N 의 적립 제외 한 번을 이어서 돌려 예산 처리가 더하는 비용을 함께 남긴다
 *   <li>C1-same-wallet: 같은 지갑 N개 요청(월 한도 행 경합)
 *   <li>C1-excluded: 적립 제외(비교군). 한도·예산 행을 건드리지 않는 같은 호출
 *   <li>C1-locked-rows: 한 번의 {@code reserve} 가 잠그는 행 수({@code pageinspect})
 * </ul>
 *
 * <p>기록하는 지표(측정 실행): 지연 p50·p95·max, throughput_rps, error_rate_pct, 풀 대기·사용 최댓값, 락 대기 비율, 교착 횟수, 불변 조건. 진단 실행
 * ({@code -PperfProxy=true}) 에서는 문장 계측 파일이 같은 run·라벨로 짝지어 저장된다. 병목 락의 보유 시간과 기대 한계 처리량은 요약 스크립트(summarize.js)가 그 파일로 계산한다.
 *
 * <p>호출은 {@code reserve} 하나가 트랜잭션 하나다. 실제 결제에서는 결제 트랜잭션이 끝날 때까지 락을 쥐므로 여기서 잰 락 보유 시간은 하한이다. 커넥션 풀은
 * 운영 기본값과 같은 10 으로 고정한다. 진단 실행의 지연·처리량은 측정값으로 쓰지 않는다.
 */
@Tag("perf")
@IntegrationTest
@Import({PerfFixture.class, StatementProxyConfig.class})
@TestPropertySource(
    properties = {
      "spring.datasource.hikari.maximum-pool-size=10",
      // -PperfLockLog=true 일 때만 측정 연결마다 락 대기 로그를 켠다(아니면 아무 일도 하지 않는 SQL)
      "spring.datasource.hikari.connection-init-sql=${perf.lockLog.init:select 1}"
    })
class CashbackReservePerfTest {

  private static final long AMOUNT = 10_000L;
  private static final long EXPECTED_CASHBACK = 300L; // 10,000 × 3%
  private static final Duration TIMEOUT = Duration.ofSeconds(120);
  private static final String RESULT_DIR = "cashback/C1";
  private static final String ANNUAL = "cashback_annual_budget";
  private static final DateTimeFormatter FILE_TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS");
  private static final JsonMapper MAPPER = JsonMapper.builder().enable(SerializationFeature.INDENT_OUTPUT).build();
  // 다른 시나리오·테스트의 결제 번호와 겹치지 않게 큰 수에서 시작한다
  private static final AtomicLong PAYMENT_SEQ = new AtomicLong(8_000_000_000_000L + System.nanoTime() % 1_000_000_000L);

  @Autowired PerfFixture fixture;
  @Autowired CashbackService cashbackService;
  @Autowired DataSource dataSource;
  @Autowired JdbcTemplate jdbc;
  @Autowired Clock clock;
  @Autowired PlatformTransactionManager transactionManager;

  Environment env;
  PerfObserver observer;

  @BeforeEach
  void setUp() {
    fixture.ensureBudget();
    env = PerfReport.environment(dataSource);
    observer = new PerfObserver(dataSource, RESULT_DIR);
  }

  @Test
  @DisplayName("C1-budget 서로 다른 지갑이 같은 달 예산에 동시 reserve: 확보 합계 = 건수 × 적립액")
  void C1_예산_경합() {
    runAll("C1-budget", PerfRounds.threads(), n -> reserveRound("C1-budget", n, false, false));
  }

  @Test
  @DisplayName("C1-same-wallet 같은 지갑 10개 요청(월 한도 행 경합)")
  void C1_같은_지갑() {
    runAll("C1-same-wallet", new int[] {10}, n -> reserveRound("C1-same-wallet", n, true, false));
  }

  @Test
  @DisplayName("C1-excluded 적립 제외(비교군): 한도·예산을 건드리지 않는다")
  void C1_적립_제외() {
    runAll("C1-excluded", PerfRounds.threads(), n -> reserveRound("C1-excluded", n, false, true));
  }

  @Test
  @DisplayName("C1-locked-rows reserve 1번이 잠그는 행: 월 한도·연 예산·월 예산 각 1행")
  void C1_잠그는_행() throws IOException {
    jdbc.execute("create extension if not exists pageinspect");
    Long walletId = fixture.wallet(0);
    // 이 지갑의 월 한도 행이 이미 있는 상태(대부분의 결제)에서 센다. 처음이면 행을 새로 만들고 곧 고쳐서 한 행이 두 번 세어진다
    cashbackService.reserve(
        new CashbackReserveRequest(
            PAYMENT_SEQ.incrementAndGet(), walletId, true, AMOUNT, LocalDateTime.now(clock)));
    CashbackReserveRequest request =
        new CashbackReserveRequest(
            PAYMENT_SEQ.incrementAndGet(), walletId, true, AMOUNT, LocalDateTime.now(clock));
    List<String> tables =
        List.of("cashback_monthly_limit", ANNUAL, "cashback_monthly_budget", "cashback_earning");

    // 커밋하기 전에, 같은 트랜잭션 안에서 이 트랜잭션이 잡은 행을 센다
    Map<String, Object> locked =
        new TransactionTemplate(transactionManager)
            .execute(
                status -> {
                  CashbackReserveResponse response = cashbackService.reserve(request);
                  assertThat(response.exclusionReason()).isEqualTo(CashbackExclusionReason.NONE);
                  Map<String, Object> rows = new LinkedHashMap<>();
                  for (String table : tables) {
                    rows.put(
                        table,
                        jdbc.queryForObject(
                            "select count(*) from generate_series(0, pg_relation_size('" + table + "') / 8192 - 1) p,"
                                + " lateral heap_page_items(get_raw_page('" + table + "', p::int)) i"
                                + " where i.t_xmax::text = pg_current_xact_id()::xid::text"
                                + " and i.t_xmin::text <> pg_current_xact_id()::xid::text",
                            Long.class));
                  }
                  return rows;
                });

    Map<String, Object> doc = new LinkedHashMap<>();
    doc.put("scenario", "C1-locked-rows");
    doc.put("tool", "pageinspect");
    doc.put("commit", System.getProperty("perf.commit", "unknown"));
    doc.put("executedAt", LocalDateTime.now().toString());
    doc.put("lockedRows", locked);
    doc.put("note", "reserve 한 번(적립 대상)이 커밋 전에 잡고 있는 행 수. 갱신(UPDATE)·잠금(FOR UPDATE)한 행은 그 행의 xmax 가 이 트랜잭션이라 센다. 이 트랜잭션이 새로 만든 버전(INSERT·UPDATE 결과)은 세지 않아 행당 1로 센다");
    Path file =
        Path.of(System.getProperty("perf.outputDir", "build/perf-results"))
            .resolve(RESULT_DIR)
            .resolve("C1-locked-rows")
            .resolve(FILE_TIME.format(LocalDateTime.now()) + "-rows.json");
    Files.createDirectories(file.getParent());
    try {
      Files.writeString(file, MAPPER.writeValueAsString(doc) + "\n", StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    System.out.println("[perf] C1-locked-rows " + locked);

    assertThat(locked.get("cashback_monthly_limit")).isEqualTo(1L);
    assertThat(locked.get(ANNUAL)).isEqualTo(1L);
    assertThat(locked.get("cashback_monthly_budget")).isEqualTo(1L);
  }

  // ---------- 라운드 ----------

  private Round reserveRound(String scenarioBase, int n, boolean sameWallet, boolean excluded) {
    YearMonth month = YearMonth.now(clock);
    long reservedBefore = monthlyReserved(month);
    long firstPaymentId = PAYMENT_SEQ.get() + 1;
    List<Task> tasks = tasks(n, sameWallet, excluded);
    long lastPaymentId = PAYMENT_SEQ.get();

    // 준비가 끝난 뒤, 동시 실행 직전에 표집·계측을 시작한다
    PerfObserver.Session session = observer.begin();

    return Round.of(
        tasks,
        result -> {
          long rows =
              jdbc.queryForObject(
                  "select count(*) from cashback_earning where payment_id between ? and ?",
                  Long.class,
                  firstPaymentId,
                  lastPaymentId);
          long reservedDelta = monthlyReserved(month) - reservedBefore;
          long expectedDelta = excluded ? 0 : EXPECTED_CASHBACK * n;
          String expectedLabel = excluded ? CashbackExclusionReason.NOT_ELIGIBLE.name() : "RESERVED";
          long matched = result.counts("reserve").getOrDefault(expectedLabel, 0L);
          boolean ok = rows == n && reservedDelta == expectedDelta && matched == n;

          Map<String, Object> checks =
              new LinkedHashMap<>(
                  PerfRounds.checks(
                      ok,
                      "earningRows", rows,
                      "reservedDelta", reservedDelta,
                      "expectedReservedDelta", expectedDelta,
                      "expectedOutcome", expectedLabel));
          checks.putAll(session.finish(scenarioBase, n, result, matched));
          double wallMs = result.wallMillis();
          // 병목 락의 보유 시간과 기대 한계 처리량은 진단 실행의 문장 계측 파일에서 summarize.js 가 계산한다
          if (!sameWallet && !excluded && !session.proxyActive()) {
            // 같은 N 의 적립 제외를 이어서 돌려, 예산 처리가 요청마다 더하는 시간을 낸다(측정 실행에서만)
            double baselineWallMs = baselineWallMs(n);
            checks.put("excluded_wall_ms", round2(baselineWallMs));
            checks.put("budget_cost_ms_per_req", round2((wallMs - baselineWallMs) / n));
            checks.put("throughput_ratio_vs_excluded", round2(baselineWallMs / wallMs));
          }
          return checks;
        });
  }

  private List<Task> tasks(int n, boolean sameWallet, boolean excluded) {
    Long shared = sameWallet ? fixture.wallet(0) : null;
    List<Task> tasks = new ArrayList<>();
    for (int i = 0; i < n; i++) {
      Long walletId = sameWallet ? shared : fixture.wallet(0);
      long paymentId = PAYMENT_SEQ.incrementAndGet();
      CashbackReserveRequest request =
          new CashbackReserveRequest(paymentId, walletId, !excluded, AMOUNT, LocalDateTime.now(clock));
      tasks.add(
          Task.of(
              "reserve",
              () -> {
                CashbackReserveResponse r = cashbackService.reserve(request);
                return r.exclusionReason() == CashbackExclusionReason.NONE
                    ? "RESERVED"
                    : r.exclusionReason().name();
              }));
    }
    return tasks;
  }

  /** 적립 제외 N건을 같은 방식으로 한 번 돌린 전체 시간(ms). 새 지갑·결제 번호를 쓰므로 앞 실행과 섞이지 않는다. */
  private double baselineWallMs(int n) {
    RunResult baseline = ConcurrentRunner.run(tasks(n, false, true), TIMEOUT);
    return baseline.wallMillis();
  }

  private long monthlyReserved(YearMonth month) {
    return jdbc.queryForObject(
        "select reserved_amount from cashback_monthly_budget where budget_year = ? and budget_month = ?",
        Long.class,
        month.getYear(),
        month.getMonthValue());
  }

  private static double round2(double value) {
    return Math.round(value * 100.0) / 100.0;
  }

  // ---------- 공통 ----------

  private void runAll(String base, int[] threads, IntFunction<Round> prepare) {
    String scenario = observer.scenario(base);
    List<String> violations = new ArrayList<>();
    observer.reset();
    for (int n : threads) {
      Map<String, Object> conditions = PerfObserver.conditions(n, "amount", AMOUNT);
      violations.addAll(
          PerfRounds.measure(
              scenario, "t" + n, conditions, PerfRounds.rounds(), true, TIMEOUT, env, () -> prepare.apply(n)));
    }
    assertThat(violations).as("불변 조건 위반").isEmpty();
  }
}
