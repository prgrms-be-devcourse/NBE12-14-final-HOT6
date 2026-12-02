package com.back.nbe1214finalhot6.support.perf;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * DB 가 직접 잰 <b>락 대기 시간</b>을 서버 로그에서 읽는다. 성능 측정(@Tag("perf")) 전용이며 Docker 로 띄운 PostgreSQL 에서만 쓴다.
 *
 * <p>{@code log_lock_waits = on} 이면 락을 {@code deadlock_timeout} 넘게 기다린 세션에 대해 기다림이 끝날 때
 * {@code process 123 acquired ExclusiveLock on tuple (1,2) of relation ... after 24.5 ms} 줄이 남는다. {@link #start(String)} 로 현재 로그
 * 끝을 기억하고, {@link #summary()} 로 그 뒤에 쌓인 줄을 읽어 건수·합계·분포로 요약한다.
 *
 * <p>켜는 법: 측정 연결마다 {@code set log_lock_waits = on; set deadlock_timeout = '5ms'} 를 걸어야 한다.
 * {@code ./gradlew perfTest -PperfLockLog=true} 가 커넥션 초기화 SQL 로 넘긴다(측정 DB 만 영향). 이 값 미만의 대기는 로그에 남지 않으므로 결과에
 * 임계값을 함께 적는다. 데드락 검사가 임계값마다 돌아 약간의 오버헤드가 있어서, 이 값을 켠 실행의 지연·처리량은 측정값으로 쓰지 않는다.
 */
public final class LockWaitLog {

  /** 요약. totalMs 는 기록된 대기의 합이며 임계값 미만의 대기는 들어 있지 않다. */
  public record Summary(
      int waits,
      double totalMs,
      double p50Ms,
      double maxMs,
      Map<String, Integer> byLockObject,
      double thresholdMs,
      boolean available) {}

  private static final Pattern ACQUIRED =
      Pattern.compile("acquired (\\w+) on (\\w+).* after ([0-9]+(?:\\.[0-9]+)?) ms");

  private final String container;
  private final int offset;
  private final double thresholdMs;

  private LockWaitLog(String container, int offset, double thresholdMs) {
    this.container = container;
    this.offset = offset;
    this.thresholdMs = thresholdMs;
  }

  /** 지금의 로그 끝을 기억한다. 컨테이너 이름은 {@code perf.dbContainer}(기본 devpay-db), 임계값은 {@code perf.lockLog.thresholdMs}(기본 5). */
  public static LockWaitLog start() {
    String container = System.getProperty("perf.dbContainer", "devpay-db");
    double threshold = Double.parseDouble(System.getProperty("perf.lockLog.thresholdMs", "5"));
    return new LockWaitLog(container, readLines(container).size(), threshold);
  }

  /** {@code -PperfLockLog=true} 로 켰는지. */
  public static boolean enabled() {
    return Boolean.parseBoolean(System.getProperty("perf.lockLog", "false"));
  }

  public Summary summary() {
    List<String> lines = readLines(container);
    if (lines.size() < offset) {
      return new Summary(0, 0, 0, 0, Map.of(), thresholdMs, false); // 로그가 비워졌다
    }
    List<Double> waits = new ArrayList<>();
    Map<String, Integer> byObject = new TreeMap<>();
    for (String line : lines.subList(offset, lines.size())) {
      Matcher m = ACQUIRED.matcher(line);
      if (m.find()) {
        waits.add(Double.parseDouble(m.group(3)));
        byObject.merge(m.group(2), 1, Integer::sum); // transaction, tuple, relation 등
      }
    }
    waits.sort(Double::compare);
    double total = waits.stream().mapToDouble(Double::doubleValue).sum();
    double p50 = waits.isEmpty() ? 0 : waits.get(Math.max(0, (int) Math.ceil(waits.size() * 0.5) - 1));
    double max = waits.isEmpty() ? 0 : waits.get(waits.size() - 1);
    return new Summary(
        waits.size(), round(total), round(p50), round(max), new LinkedHashMap<>(byObject), thresholdMs, true);
  }

  private static double round(double v) {
    return Math.round(v * 100.0) / 100.0;
  }

  private static List<String> readLines(String container) {
    List<String> lines = new ArrayList<>();
    try {
      Process process = new ProcessBuilder("docker", "logs", container).redirectErrorStream(true).start();
      try (BufferedReader reader =
          new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
        String line;
        while ((line = reader.readLine()) != null) {
          lines.add(line);
        }
      }
      process.waitFor();
    } catch (IOException e) {
      throw new IllegalStateException("docker logs 를 읽지 못했다: " + container, e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
    return lines;
  }
}
