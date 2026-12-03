package com.back.nbe1214finalhot6.domain.wallet.perf;

import static org.assertj.core.api.Assertions.assertThat;

import com.back.nbe1214finalhot6.support.IntegrationTest;
import com.back.nbe1214finalhot6.support.perf.ConcurrentRunner.Task;
import com.back.nbe1214finalhot6.support.perf.PerfFixture;
import com.back.nbe1214finalhot6.support.perf.PerfObserver;
import com.back.nbe1214finalhot6.support.perf.PerfReport;
import com.back.nbe1214finalhot6.support.perf.PerfReport.Environment;
import com.back.nbe1214finalhot6.support.perf.PerfRounds;
import com.back.nbe1214finalhot6.support.perf.PerfRounds.Round;
import com.back.nbe1214finalhot6.support.perf.RunResult;
import com.back.nbe1214finalhot6.support.perf.stmt.StatementProxyConfig;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.IntFunction;
import java.util.function.ToLongFunction;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;

/**
 * 지갑 동시성 측정 W1~W4 의 공통 설정과 도구: 돈이 움직이는 요청이 한 지갑에 몰려도 잔액·원장·모의계좌가 맞는가, 그리고 얼마나 걸리나.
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
abstract class WalletPerfBase {

  static final long AMOUNT = 10_000L;
  private static final Duration TIMEOUT = Duration.ofSeconds(120);

  @Autowired PerfFixture fixture;
  @Autowired WalletPerfFixture wallets;
  @Autowired DataSource dataSource;

  Environment env;
  PerfObserver observer;

  @BeforeEach
  void setUp() {
    fixture.ensureBudget();
    env = PerfReport.environment(dataSource);
    observer = new PerfObserver(dataSource, "wallet/W");
  }

  /** 스레드 수마다 예열 1회 + N라운드를 돌리고, 불변 조건이 하나라도 깨지면 실패시킨다(결과는 먼저 저장된다). */
  void runAll(String base, IntFunction<Round> prepare, Object... extraConditions) {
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

  /** 라운드를 준비한 뒤 동시 실행 직전에 표집을 시작하고, 끝나면 공통 지표를 판정 결과에 붙인다. */
  Round round(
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

  static long expectedOutcomes(RunResult r, String... expected) {
    List<String> names = List.of(expected);
    return r.counts().entrySet().stream()
        .filter(e -> names.contains(e.getKey()))
        .mapToLong(Map.Entry::getValue)
        .sum();
  }

  static Map<String, Object> checks(boolean ok, Object... pairs) {
    return PerfRounds.checks(ok, pairs);
  }
}
