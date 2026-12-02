package com.back.nbe1214finalhot6.support.perf.stmt;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * 문장 계측 결과를 시나리오 결과 옆에 JSON 으로 저장한다. 진단 실행 전용이다.
 *
 * <pre>{@code
 * StatementCapture.begin();                 // 측정할 부분 직전에
 * ... 시나리오 실행 ...
 * StatementCapture.save("S1-same-key", "20261202-01", "t10-r3", Map.of("threads", 10));
 * }</pre>
 *
 * <p>파일은 {@code <perf.outputDir>/<시나리오>/proxy-<run>-<label>.json} 이다. 같은 {@code run} 번호로 하네스 결과(JSON)·DB 표집
 * 결과와 짝을 맞춘다. 문장 계측이 꺼져 있으면(기록이 비어 있으면) 저장하지 않고 {@code null} 을 돌려준다.
 */
public final class StatementCapture {

  private static final JsonMapper MAPPER = JsonMapper.builder().enable(SerializationFeature.INDENT_OUTPUT).build();

  private StatementCapture() {}

  /** 이전 기록을 비우고 새로 모으기 시작한다. 예열은 이 호출 앞에서 끝내 둔다. */
  public static void begin() {
    StatementRecorder.clear();
  }

  /** @return 저장한 파일 경로, 기록이 없으면 null */
  public static Path save(String scenario, String run, String label, Map<String, ?> conditions) {
    List<StatementRecorder.Event> events = StatementRecorder.snapshot();
    if (events.isEmpty()) {
      System.out.println("[stmt] 기록이 없다. perf.proxy=true 와 StatementProxyConfig 를 확인한다");
      return null;
    }
    Map<String, Object> doc = document(scenario, run, label, conditions, events);
    Path file = outputDir().resolve(scenario).resolve("proxy-" + run + "-" + label + ".json");
    try {
      Files.createDirectories(file.getParent());
      Files.writeString(file, MAPPER.writeValueAsString(doc) + "\n", StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException("문장 계측 결과 저장 실패: " + file, e);
    }
    System.out.println("[stmt] " + file);
    return file;
  }

  static Map<String, Object> document(
      String scenario, String run, String label, Map<String, ?> conditions, List<StatementRecorder.Event> events) {
    List<TxAnalyzer.Tx> txs = TxAnalyzer.transactions(events);
    Map<String, Object> environment = new LinkedHashMap<>();
    environment.put("commit", System.getProperty("perf.commit", "unknown"));
    environment.put("dirty", Boolean.parseBoolean(System.getProperty("perf.dirty", "false")));
    environment.put("javaVersion", System.getProperty("java.version"));
    environment.put("cpus", Runtime.getRuntime().availableProcessors());
    environment.put("executedAt", LocalDateTime.now().toString());

    Map<String, Object> doc = new LinkedHashMap<>();
    doc.put("kind", "diagnose"); // 진단 실행. 측정 실행의 지연·TPS 와 섞어 쓰지 않는다
    doc.put("tool", "datasource-proxy");
    doc.put("scenario", scenario);
    doc.put("run", run);
    doc.put("label", label);
    doc.put("conditions", conditions);
    doc.put("environment", environment);
    doc.put("events", events.size());
    doc.put("dropped", StatementRecorder.dropped());
    doc.putAll(TxAnalyzer.summarize(txs));
    Map<String, Object> acquire = TxAnalyzer.acquireSummary(events);
    if (acquire != null) {
      doc.put("pool_acquire_ms", acquire);
    }
    return doc;
  }

  private static Path outputDir() {
    return Paths.get(System.getProperty("perf.outputDir", "docs/perf/data"));
  }
}
