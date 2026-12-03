package com.back.nbe1214finalhot6.domain.reconciliation.perf;

import static org.assertj.core.api.Assertions.assertThat;

import com.back.nbe1214finalhot6.domain.reconciliation.dto.ReconciliationOutcome;
import com.back.nbe1214finalhot6.domain.reconciliation.service.ReconciliationCheck;
import com.back.nbe1214finalhot6.domain.settlement.dto.SettlementRunResult;
import com.back.nbe1214finalhot6.domain.settlement.perf.ScaleDataFixture;
import com.back.nbe1214finalhot6.domain.settlement.perf.ScaleDataFixture.Loaded;
import com.back.nbe1214finalhot6.domain.settlement.perf.SettlementPerfFixture;
import com.back.nbe1214finalhot6.domain.settlement.service.DailySettlementService;
import com.back.nbe1214finalhot6.support.IntegrationTest;
import com.back.nbe1214finalhot6.support.perf.ConcurrentRunner;
import com.back.nbe1214finalhot6.support.perf.ConcurrentRunner.Task;
import com.back.nbe1214finalhot6.support.perf.PerfObserver;
import com.back.nbe1214finalhot6.support.perf.PerfReport;
import com.back.nbe1214finalhot6.support.perf.PerfReport.Environment;
import com.back.nbe1214finalhot6.support.perf.PerfRounds;
import com.back.nbe1214finalhot6.support.perf.PerfRounds.Round;
import com.back.nbe1214finalhot6.support.perf.stmt.StatementProxyConfig;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;

/**
 * R3. 결제가 많아져도 대사 11종이 제시간에 끝나는가.
 *
 * <p>결제 행만 대량으로 넣고(지갑·원장 없음) 일 정산을 한 뒤, 대사 11종을 종류별로 한 번씩 실행해 소요 시간을 잰다. 장부가 맞지 않아 불일치가 나오므로 일치 여부는 보지 않는다(일치는
 * R1·R2 에서 확인했다). 종류별 시간은 결과의 {@code <종류>Ms}, 검사한 건수는 {@code <종류>Checked} 에 남긴다. 조건 이름은 {@code m<가맹점 수>-n<결제 수>} 이다.
 *
 * <p>커넥션 풀은 운영 기본값과 같은 10 으로 고정한다.
 */
@Tag("perf")
@IntegrationTest
@Import({SettlementPerfFixture.class, ScaleDataFixture.class, StatementProxyConfig.class})
@TestPropertySource(
    properties = {
      "spring.datasource.hikari.maximum-pool-size=10",
      "spring.datasource.hikari.connection-init-sql=${perf.lockLog.init:select 1}"
    })
class ReconciliationScalePerfTest {

  private static final int[][] SCALES = {{50, 10_000}, {50, 100_000}, {2_000, 200_000}};
  private static final Duration TIMEOUT = Duration.ofMinutes(10);

  @Autowired ScaleDataFixture scaleData;
  @Autowired DailySettlementService settlementService;
  @Autowired List<ReconciliationCheck> checks;
  @Autowired DataSource dataSource;

  Environment env;

  @BeforeEach
  void setUp() {
    env = PerfReport.environment(dataSource);
  }

  @Test
  @DisplayName("R3-scale 결제 1만~20만 건 위의 대사 11종: 종류별 소요 시간 기록")
  void R3_대사_규모() {
    String base = "R3-scale";
    PerfObserver observer = new PerfObserver(dataSource, "reconciliation/R3");
    String scenario = observer.scenario(base);
    List<String> violations = new ArrayList<>();
    observer.reset();
    for (int[] scale : SCALES) {
      int merchants = scale[0];
      int payments = scale[1];
      Map<String, Object> conditions = scaleConditions("merchants", merchants);
      conditions.put("payments", payments);
      violations.addAll(
          PerfRounds.measure(
              scenario,
              "m" + merchants + "-n" + payments,
              conditions,
              PerfRounds.rounds(),
              true,
              TIMEOUT,
              env,
              () -> round(observer, base, merchants, payments)));
    }
    assertThat(violations).as("불변 조건 위반").isEmpty();
  }

  private Round round(PerfObserver observer, String base, int merchants, int payments) {
    Loaded loaded = scaleData.loadDay(merchants, payments);
    SettlementRunResult settled = settlementService.settle(loaded.date());
    if (settled.created() != merchants || settled.failed() != 0) {
      scaleData.cleanUp(loaded);
      throw new IllegalStateException("준비용 일 정산이 기대와 다릅니다: " + settled);
    }

    Map<String, Object> timings = new LinkedHashMap<>();
    List<Task> tasks = new ArrayList<>();
    tasks.add(
        Task.of(
            "reconcile",
            () -> {
              for (ReconciliationCheck check : checks) {
                String name = check.type().name();
                long start = System.nanoTime();
                ReconciliationOutcome outcome = check.check(loaded.date());
                timings.put(name + "Ms", (System.nanoTime() - start) / 1_000_000);
                timings.put(name + "Checked", outcome.checkedCount());
              }
              return ConcurrentRunner.OK;
            }));

    PerfObserver.Session session = observer.begin();

    return Round.of(
        tasks,
        result -> {
          try {
            long matched = result.counts("reconcile").getOrDefault(ConcurrentRunner.OK, 0L);
            Map<String, Object> common = session.finish(base, 1, result, matched);
            boolean ok = matched == 1 && timings.size() == checks.size() * 2;
            Map<String, Object> out =
                new LinkedHashMap<>(
                    PerfRounds.checks(
                        ok,
                        "merchants", merchants,
                        "payments", payments,
                        "checkTypes", checks.size()));
            out.putAll(timings);
            out.putAll(common);
            return out;
          } finally {
            scaleData.cleanUp(loaded);
          }
        });
  }

  /** 규모 측정은 스레드 수가 아니라 규모로 묶어 요약하므로 조건에서 threads 를 뺀다. */
  private static Map<String, Object> scaleConditions(Object... pairs) {
    Map<String, Object> conditions = PerfObserver.conditions(1, pairs);
    conditions.remove("threads");
    return conditions;
  }
}
