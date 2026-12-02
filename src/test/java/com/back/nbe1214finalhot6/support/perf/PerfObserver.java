package com.back.nbe1214finalhot6.support.perf;

import com.back.nbe1214finalhot6.support.perf.stmt.LockedRowCounter;
import com.back.nbe1214finalhot6.support.perf.stmt.StatementCapture;
import com.back.nbe1214finalhot6.support.perf.stmt.StatementRecorder;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * 시나리오 라운드 하나에 "풀 대기·DB 락 대기·교착·락 대기 로그·문장 계측" 을 한 번에 붙이는 도우미.
 *
 * <p>시나리오마다 같은 키 이름과 단위로 같은 지표가 나오게 하려고 한곳에 모았다. 사용법:
 *
 * <pre>{@code
 * PerfObserver observer = new PerfObserver(dataSource, "cashback/C1");   // 테스트 클래스 필드 (폴더 앞부분은 생략 가능)
 *
 * // 시나리오 이름은 observer.scenario("S1-name") (폴더 앞부분 포함)
 * // 조건: threads, variant, run, proxy, lock_log 가 같은 이름으로 들어간다
 * Map<String, Object> conditions = PerfObserver.conditions(n, "amount", AMOUNT);
 *
 * // 라운드를 준비한 뒤(작업 목록을 만든 뒤), 동시 실행 직전에
 * PerfObserver.Session session = observer.begin();
 * return Round.of(tasks, result -> {
 *   boolean ok = ...;                                       // 시나리오의 불변 조건
 *   Map<String, Object> checks = new LinkedHashMap<>(PerfRounds.checks(ok, ...));
 *   checks.putAll(session.finish("S1-scenario", n, result, matched));   // 공통 지표
 *   return checks;
 * });
 * }</pre>
 *
 * <p>{@code finish} 가 넣는 키: {@code throughput_rps, ms_per_req, error_rate_pct, pool_pending_max, pool_active_max, pool_size,
 * pool_samples, lock_wait_ratio_pct, lock_wait_sample_pct, db_samples, deadlocks, top_blockers}, 그리고 {@code -PperfLockLog=true}
 * 일 때 {@code lock_wait_log_*}. 진단 실행({@code -PperfProxy=true})에서는 문장 계측 파일도 같은 실행 번호·라벨(tN-rK)로 저장한다. 예열
 * 라운드(0번째)는 저장하지 않는다.
 *
 * <p>풀은 Hikari 여야 하고(PoolSampler·DbSampler), 락 대기 로그는 시나리오에 {@code
 * spring.datasource.hikari.connection-init-sql=${perf.lockLog.init:select 1}} 를 붙여야 한다.
 */
public final class PerfObserver {

  private static final DateTimeFormatter FILE_TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS");
  private static final JsonMapper MAPPER = JsonMapper.builder().enable(SerializationFeature.INDENT_OUTPUT).build();

  private final DataSource dataSource;
  // 결과 폴더의 앞부분(<도메인>/<묶음>/). 비우면 perf.outputDir 바로 아래에 시나리오 폴더가 생긴다
  private final String dir;
  // 조건(시나리오·스레드 수)마다 몇 번째 라운드인지. 0번째는 예열이라 파일로 저장하지 않는다(PerfRounds 와 같은 규칙)
  private final Map<String, AtomicInteger> rounds = new ConcurrentHashMap<>();

  /** 결과를 perf.outputDir 바로 아래 시나리오 폴더에 쌓는다. */
  public PerfObserver(DataSource dataSource) {
    this(dataSource, "");
  }

  /**
   * @param dir 결과 폴더의 앞부분. 예: {@code "cashback/C1"} 이면 {@code <perf.outputDir>/cashback/C1/<시나리오>/} 에 쌓인다
   */
  public PerfObserver(DataSource dataSource, String dir) {
    this.dataSource = dataSource;
    this.dir = dir.isEmpty() || dir.endsWith("/") ? dir : dir + "/";
  }

  /**
   * 결과 폴더까지 포함한 시나리오 이름. {@code PerfRounds.measure} 의 시나리오 인자로 쓴다(variant 이 있으면 폴더 안의 이름에 붙는다).
   * 예: {@code scenario("C1-budget")} → {@code cashback/C1/C1-budget}
   */
  public String scenario(String base) {
    return dir + PerfRounds.scenarioName(base);
  }

  /** 새 시나리오를 시작할 때 라운드 번호를 0 으로 되돌린다. */
  public void reset() {
    rounds.clear();
  }

  /** 모든 시나리오가 같은 이름으로 남기는 조건. 이어서 시나리오 고유의 (이름, 값) 쌍을 붙일 수 있다. */
  public static Map<String, Object> conditions(int threads, Object... extraPairs) {
    Map<String, Object> conditions = new LinkedHashMap<>();
    conditions.put("threads", threads);
    for (int i = 0; i + 1 < extraPairs.length; i += 2) {
      conditions.put(String.valueOf(extraPairs[i]), extraPairs[i + 1]);
    }
    conditions.put("variant", PerfRounds.variant());
    conditions.put("run", System.getProperty("perf.run", "adhoc"));
    conditions.put("proxy", Boolean.getBoolean("perf.proxy"));
    conditions.put("lock_log", LockWaitLog.enabled());
    return conditions;
  }

  /** 준비가 끝난 뒤, 동시 실행 직전에 부른다. 표집·계측을 시작한다. */
  public Session begin() {
    StatementCapture.begin();
    return new Session(
        PoolSampler.start(dataSource, 50),
        DbSampler.start(dataSource, 20),
        LockWaitLog.enabled() ? LockWaitLog.start() : null);
  }

  /**
   * 요청 1건이 커밋 직전에 잡고 있는 행 수를 세어 {@code <perf.outputDir>/<폴더 앞부분>/<시나리오>-locked-rows/<시각>-rows.json} 로 저장한다.
   *
   * <p>진단 실행({@code -PperfProxy=true}, {@code StatementProxyConfig} 를 {@code @Import} 한 시나리오)에서만 센다. 테이블 전체를 읽으므로 요청
   * 1건으로 한다(부하 중에는 쓰지 않는다). 진단 실행이 아니면 아무것도 하지 않고, 요약에는 빈칸으로 남는다. {@code pageinspect} 확장과 슈퍼유저가
   * 필요하다. 월 한도 같은 "처음이면 새로 만드는 행"은 미리 만들어 둔 상태에서 세어야 한다(요청을 한 번 미리 실행해 둔다).
   *
   * @param scenarioBase 시나리오 이름(variant 를 붙이기 전). 폴더 이름은 {@code <시나리오>-locked-rows}
   * @param note 요약에 붙일 설명 문장(무엇을 센 것인지)
   * @param request 요청 1건을 실행하는 코드(트랜잭션이 커밋되어야 한다)
   */
  public void recordLockedRows(String scenarioBase, String note, Runnable request) {
    if (!Boolean.getBoolean("perf.proxy")) {
      System.out.println("[perf] 잠그는 행 수는 진단 실행(-PperfProxy=true)에서만 센다: " + scenarioBase);
      return;
    }
    new JdbcTemplate(dataSource).execute("create extension if not exists pageinspect");
    LockedRowCounter.enable();
    try {
      request.run();
      List<Map<String, Object>> transactions = new ArrayList<>();
      for (LockedRowCounter.Result result : LockedRowCounter.results()) {
        Map<String, Object> tx = new LinkedHashMap<>();
        tx.put("lockOrder", String.join(" > ", result.lockedRows().keySet()));
        tx.put("lockedRows", result.lockedRows());
        transactions.add(tx);
      }
      Map<String, Object> doc = new LinkedHashMap<>();
      doc.put("scenario", scenarioBase + "-locked-rows");
      doc.put("tool", "pageinspect");
      doc.put("commit", System.getProperty("perf.commit", "unknown"));
      doc.put("executedAt", LocalDateTime.now().toString());
      doc.put("transactions", transactions);
      doc.put("note", note);
      Path file =
          Path.of(System.getProperty("perf.outputDir", "build/perf-results"))
              .resolve(dir.isEmpty() ? "." : dir)
              .resolve(scenarioBase + "-locked-rows")
              .resolve(FILE_TIME.format(LocalDateTime.now()) + "-rows.json");
      Files.createDirectories(file.getParent());
      Files.writeString(file, MAPPER.writeValueAsString(doc) + "\n", StandardCharsets.UTF_8);
      System.out.println("[perf] " + scenarioBase + "-locked-rows " + transactions);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    } finally {
      LockedRowCounter.disable();
    }
  }

  public final class Session {

    private final PoolSampler pool;
    private final DbSampler db;
    private final LockWaitLog lockLog;

    private Session(PoolSampler pool, DbSampler db, LockWaitLog lockLog) {
      this.pool = pool;
      this.db = db;
      this.lockLog = lockLog;
    }

    /** 문장 계측이 켜져 있어 기록이 있는지(진단 실행). */
    public boolean proxyActive() {
      return !StatementRecorder.snapshot().isEmpty();
    }

    /**
     * 표집을 끝내고 공통 지표를 돌려준다.
     *
     * @param scenarioBase 시나리오 이름(variant 를 붙이기 전)
     * @param n 동시 요청 수. 조건의 threads 와 같은 값
     * @param result 동시 실행 결과
     * @param okCount 기대한 결과를 받은 요청 수. n 과 다르면 error_rate_pct 로 나온다
     */
    public Map<String, Object> finish(String scenarioBase, int n, RunResult result, long okCount) {
      PoolSampler.Summary poolSummary = pool.summary();
      DbSampler.Summary dbSummary = db.summary();
      pool.close();
      db.close();

      int index =
          rounds.computeIfAbsent(scenarioBase + "/t" + n, k -> new AtomicInteger()).getAndIncrement();
      if (index > 0 && proxyActive()) {
        StatementCapture.save(
            scenario(scenarioBase),
            System.getProperty("perf.run", "adhoc"),
            "t" + n + "-r" + index,
            Map.of("threads", n));
      }

      double wallMs = result.wallMillis();
      Map<String, Object> checks = new LinkedHashMap<>();
      checks.put("throughput_rps", round2(n * 1000.0 / wallMs));
      checks.put("ms_per_req", round2(wallMs / n));
      checks.put("error_rate_pct", round2((n - okCount) * 100.0 / n));
      checks.put("pool_pending_max", poolSummary.pendingMax());
      checks.put("pool_active_max", poolSummary.activeMax());
      checks.put("pool_size", poolSummary.poolSize());
      checks.put("pool_samples", poolSummary.samples());
      checks.put("lock_wait_ratio_pct", dbSummary.lockWaitRatioPct());
      checks.put("lock_wait_sample_pct", dbSummary.lockWaitSamplePct());
      checks.put("db_samples", dbSummary.samples());
      checks.put("deadlocks", dbSummary.deadlocks());
      checks.put("top_blockers", dbSummary.topBlockers());
      if (lockLog != null) {
        // DB 가 직접 잰 락 대기(서버 로그). 임계값 미만의 대기는 들어 있지 않다
        try {
          Thread.sleep(200); // 서버가 로그를 쓰는 시간
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
        }
        LockWaitLog.Summary w = lockLog.summary();
        checks.put("lock_wait_log_n", w.waits());
        checks.put("lock_wait_log_total_ms", w.totalMs());
        checks.put("lock_wait_log_p50_ms", w.p50Ms());
        checks.put("lock_wait_log_max_ms", w.maxMs());
        checks.put("lock_wait_log_by_object", w.byLockObject());
        checks.put("lock_wait_log_threshold_ms", w.thresholdMs());
      }
      return checks;
    }
  }

  private static double round2(double value) {
    return Math.round(value * 100.0) / 100.0;
  }
}
