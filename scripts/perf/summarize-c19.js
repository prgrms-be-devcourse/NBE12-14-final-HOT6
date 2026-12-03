#!/usr/bin/env node
// C19(요율 경계 직후 몰림) 결과를 시나리오·경우별로 요약한다.
//   node scripts/perf/summarize-c19.js [--data docs/perf/data] [--out docs/perf/result]
// 결과: docs/perf/result/cashback/C19/summary.md
const fs = require("fs");
const path = require("path");
const args = process.argv.slice(2);
const opt = {};
for (let i = 0; i < args.length; i += 2) opt[args[i].slice(2)] = args[i + 1];
const root = path.join(__dirname, "..", "..");
const dataDir = path.resolve(root, opt.data ?? "docs/perf/data", "cashback", "C19");
const outDir = path.resolve(root, opt.out ?? "docs/perf/result", "cashback", "C19");

const load = (dir) =>
  fs.existsSync(dir)
    ? fs.readdirSync(dir).filter((f) => f.endsWith(".json") && !f.startsWith("proxy-")).sort().map((f) => JSON.parse(fs.readFileSync(path.join(dir, f), "utf8")))
    : [];
const groupBy = (list, key) => list.reduce((m, x) => ((m[key(x)] ??= []).push(x), m), {});
const med = (a) => {
  const v = a.filter((x) => typeof x === "number").sort((x, y) => x - y);
  return v.length ? v[Math.floor((v.length - 1) / 2)] : null;
};
const row = (c) => `| ${c.join(" | ")} |`;
const list = (rs, f) => rs.map(f).join(", ");

/** 문장 계측 진단(proxy-*.json): 잠그는 순서별 트랜잭션 수·시간·문장 수와 잠금 보유 시간. 지연·처리량이 아니라 한 요청의 몫을 본다. */
function proxyTable(dir) {
  const files = fs.readdirSync(dir).filter((f) => /^proxy-.*\.json$/.test(f)).sort();
  if (!files.length) return "";
  const byPath = {};
  for (const f of files) for (const [p, v] of Object.entries(JSON.parse(fs.readFileSync(path.join(dir, f), "utf8")).paths ?? {})) (byPath[p] ??= []).push(v);
  const hold = (vs) => {
    const m = {};
    for (const v of vs) for (const [t, s] of Object.entries(v.lock_hold_ms ?? {})) (m[t] ??= []).push(s.p50);
    return Object.entries(m).map(([t, a]) => `${t} ${med(a)}`).join(", ") || "-";
  };
  const rows = Object.entries(byPath)
    .filter(([p]) => p !== "(락 없음)")
    .sort((a, b) => b[1].reduce((s, v) => s + v.count, 0) - a[1].reduce((s, v) => s + v.count, 0))
    .map(([p, vs]) => row([p, vs.reduce((s, v) => s + v.count, 0), med(vs.map((v) => v.tx_ms?.p50)), med(vs.map((v) => v.stmt_per_req?.p50)), hold(vs)]));
  return [
    `문장 계측(진단 실행 ${files.length}개 파일, 지연·처리량이 아니라 요청 한 건의 몫을 본다)\n`,
    row(["잠그는 순서", "트랜잭션 수(전체 회차)", "트랜잭션 p50(ms)", "건당 문장 수(p50)", "잠금 보유 p50(ms, 대상별)"]),
    row(Array(5).fill("---")),
    ...rows,
  ].join("\n");
}

/** 락 대기 로그 실행(lock_log=true): DB 가 직접 잰 대기(임계값 이상만)와 DB 표집이 본 막은 쪽 ← 막힌 쪽. */
function lockTable(dir) {
  const runs = load(dir);
  if (!runs.length) return "";
  const byCase = groupBy(runs, (r) => r.label.replace(/-r\d+$/, ""));
  const pairs = {};
  const rows = Object.entries(byCase).map(([label, rs]) => {
    const kinds = {};
    for (const r of rs) {
      for (const [t, v] of Object.entries(r.checks.lock_wait_log_by_object ?? {})) kinds[t] = (kinds[t] ?? 0) + v;
      for (const b of r.checks.top_blockers ?? []) {
        const m = /pair=(.*), count=(\d+)\]$/.exec(b);
        if (m) pairs[m[1]] = (pairs[m[1]] ?? 0) + Number(m[2]);
      }
    }
    return row([
      label,
      list(rs, (r) => r.checks.lock_wait_log_n ?? 0),
      med(rs.map((r) => r.checks.lock_wait_log_total_ms)),
      med(rs.map((r) => r.checks.lock_wait_log_p50_ms)),
      Math.max(...rs.map((r) => r.checks.lock_wait_log_max_ms ?? 0)),
      Object.entries(kinds).map(([t, v]) => `${t} ${v}`).join(", ") || "-",
      list(rs, (r) => r.checks.deadlocks),
      `${rs.filter((r) => r.checks.invariantsOk).length}/${rs.length}`,
    ]);
  });
  const top = Object.entries(pairs)
    .sort((a, b) => b[1] - a[1])
    .slice(0, 3)
    .map(([p, n]) => `- ${n}회: ${p.replace(/\s+/g, " ")}`)
    .join("\n");
  const thr = runs[0].checks.lock_wait_log_threshold_ms ?? 5;
  return (
    [
      `락 대기 로그(DB 가 직접 잰 대기, 임계 ${thr}ms 이상만)\n`,
      row(["경우", "대기 건수(회차별)", "합계 ms(중앙)", "p50 ms(중앙)", "최대 ms", "대기 대상(합)", "교착(회차별)", "불변 조건 통과"]),
      row(Array(8).fill("---")),
      ...rows,
    ].join("\n") + (top ? `\n\n막은 쪽 ← 막힌 쪽(DB 표집 합산, 상위 3)\n${top}` : "")
  );
}

const sections = [];
const scenarios = fs.existsSync(dataDir) ? fs.readdirSync(dataDir).sort((a, b) => (a.startsWith("A-") - b.startsWith("A-")) || a.localeCompare(b)) : [];
for (const sc of scenarios) {
  const dir = path.join(dataDir, sc);
  const runs = load(dir);
  if (!runs.length) continue;
  if (sc.startsWith("A-lock-")) {
    sections.push(`## ${sc} (락 대기 로그 진단)\n\n` + lockTable(dir));
    continue;
  }
  if (sc.startsWith("A-proxy-")) {
    sections.push(`## ${sc} (문장 계측 진단)\n\n` + proxyTable(dir));
    continue;
  }
  const byCase = groupBy(runs, (r) => r.label.replace(/-r\d+$/, ""));
  const rows = Object.entries(byCase).map(([label, rs]) => {
    const c = rs[0].conditions;
    const ck = rs[0].checks;
    const ok = rs.filter((r) => r.checks.invariantsOk).length;
    return row([
      label,
      `${c.level} (${c.users}명 × ${c.callsPerUser}${c.paceMs ? `, ${c.paceMs}ms 간격` : ""})`,
      c.crossYear ? "해를 넘김" : "같은 해",
      `${list(rs, (r) => r.checks.newReserved)} / 기대 ${ck.expectedNewReserved}`,
      list(rs, (r) => r.checks.newExhausted),
      list(rs, (r) => r.checks.lateReserved),
      list(rs, (r) => r.checks.wrongRateNew + r.checks.wrongRateLate),
      `${ck.finalStatus} ${ck.history}`,
      `${ok}/${rs.length}`,
      list(rs, (r) => r.checks.deadlocks),
      `${med(rs.map((r) => r.checks.callP50Ms))} / ${med(rs.map((r) => r.checks.callP95Ms))} / ${med(rs.map((r) => r.checks.callP99Ms))} / ${Math.max(...rs.map((r) => r.checks.callMaxMs))}`,
      `${med(rs.map((r) => r.checks.throughput_rps))}`,
    ]);
  });
  sections.push(
    `## ${sc}\n\n` +
      [
        row(["경우", "수준", "경계", "새 요율 적립 / 기대(회차별)", "새 요율 거절", "경계 앞 접수 적립", "요율 오적용", "최종 상태와 이력", "불변 조건 통과", "교착", "호출 p50 / p95 / p99 / 최대(ms)", "처리량(건/초)"]),
        row(Array(12).fill("---")),
        ...rows,
      ].join("\n"),
  );
}

const doc = `# C19 요율 경계 직후 몰림 결과 (하네스)

요율은 접수 시각(requestedAt) 기준이다. 경계 시각 앞뒤로 접수된 결제가 한꺼번에 들어와도 각자 그 시각의 요율로 적립되는지, 예산이 초과되지 않는지, 공지선·긴급선이 한 번씩만 일어나는지 본다. 달 중에는 요율을 인하만 할 수 있어서 요율 인상은 새 달의 월 기본 요율로만 일어난다. 호출은 \`reserve\` 이고 결제 전체 경로는 세지 않는다. 커넥션 풀은 10개다.

- C19-new-month: 새 달 1일 0시에 기본 요율이 3% → 5% 로 오른 직후. 호출 10번에 1번(ref 는 5번에 1번)은 경계 앞(앞 달) 접수라 옛 요율(3%)이어야 한다. 월 배정은 새 달 요청이 공지선·긴급선에 닿도록 잡았다(chain: 요청의 약 70%에서 긴급선, notice: 요청을 모두 받고도 공지선과 긴급선 사이)
- C19-rate-cut: 예고해 둔 요율 인하(3% → 2%)의 적용 시각 직후. 경계 앞 접수는 3%, 뒤 접수는 2%여야 한다
- 수준: team = 100명이 한 명당 30번(팀 기준, p99 3초 이내), ref = 5 TPS 로 100건(참고 기준, p99 1초 이내)

판정: ① 요율 오적용 0 ② 월·연 예산 확보 합계 = 적립 예정 합계, 예산 초과 0 ③ 공지선·긴급선은 모델이 계산한 건수에서 한 번씩만 일어나고(상태 이력 일치) 그 뒤 요청은 적립 0 ④ 월 한도 사용량 = 확보 합계 ⑤ 결제 실패 0 ⑥ 교착 0 ⑦ 호출 p99 가 수준별 한도 안. A- 로 시작하는 폴더는 진단 실행(락 대기 로그 lock, 문장 계측 proxy)이나 코드를 임시로 바꾼 실험이며 지연·처리량은 쓰지 않는다.

${sections.join("\n\n")}

지연은 이 PC(로컬 PostgreSQL, 커넥션 풀 10)의 참고값이다. 호출 지연은 \`reserve\` 한 번의 시간이다(풀·락 대기 포함).
`;
fs.mkdirSync(outDir, { recursive: true });
fs.writeFileSync(path.join(outDir, "summary.md"), doc);
console.log("저장:", path.relative(root, path.join(outDir, "summary.md")));
