#!/usr/bin/env node
// C19-2(인기 가맹점 쏠림, 같은 지갑 연속 결제) 결과를 시나리오·경우별로 요약한다.
//   node scripts/perf/summarize-c19-2.js [--data docs/perf/data] [--out docs/perf/result]
// 결과: docs/perf/result/cashback/C19-2/summary.md
const fs = require("fs");
const path = require("path");
const args = process.argv.slice(2);
const opt = {};
for (let i = 0; i < args.length; i += 2) opt[args[i].slice(2)] = args[i + 1];
const root = path.join(__dirname, "..", "..");
const dataDir = path.resolve(root, opt.data ?? "docs/perf/data", "cashback", "C19-2");
const outDir = path.resolve(root, opt.out ?? "docs/perf/result", "cashback", "C19-2");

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
const table = (head, rows) => [row(head), row(Array(head.length).fill("---")), ...rows].join("\n");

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
    `락 대기 로그(DB 가 직접 잰 대기, 임계 ${thr}ms 이상만)\n\n` +
    table(["경우", "대기 건수(회차별)", "합계 ms(중앙)", "p50 ms(중앙)", "최대 ms", "대기 대상(합)", "교착(회차별)", "불변 조건 통과"], rows) +
    (top ? `\n\n막은 쪽 ← 막힌 쪽(DB 표집 합산, 상위 3)\n${top}` : "")
  );
}

function surgeTable(runs) {
  const byCase = groupBy(runs, (r) => r.label.replace(/-r\d+$/, ""));
  const rows = Object.entries(byCase).map(([label, rs]) => {
    const c = rs[0].conditions;
    const ck = rs[0].checks;
    return row([
      label,
      c.arrivalRate ? `${c.level} (도착률 ${c.arrivalRate}건/초, ${c.users * c.callsPerUser}건)` : `${c.level} (${c.users}명 × ${c.callsPerUser}${c.paceMs ? `, ${c.paceMs}ms 간격` : ""})`,
      c.merchants,
      `${list(rs, (r) => r.checks.completed)} / ${c.users * c.callsPerUser}`,
      `${list(rs, (r) => r.checks.earningAmountSum)} / 기대 ${ck.expectedEarningAmount}`,
      list(rs, (r) => (r.checks.monthlyReservedDelta === r.checks.earningAmountSum && r.checks.annualReservedDelta === r.checks.earningAmountSum ? "일치" : "불일치")),
      `${rs.filter((r) => r.checks.invariantsOk).length}/${rs.length}`,
      list(rs, (r) => r.checks.deadlocks),
      `${med(rs.map((r) => r.checks.callP50Ms))} / ${med(rs.map((r) => r.checks.callP95Ms))} / ${med(rs.map((r) => r.checks.callP99Ms))} / ${Math.max(...rs.map((r) => r.checks.callMaxMs))}`,
      med(rs.map((r) => r.checks.throughput_rps)),
      rs[0].checks.p99Enforced === false ? `기록만 (한도 안 ${rs.filter((r) => r.checks.p99WithinLimit).length}/${rs.length})` : `판정 (한도 안 ${rs.filter((r) => r.checks.p99WithinLimit).length}/${rs.length})`,
      `${Math.max(...rs.map((r) => r.checks.pool_pending_max))} / ${med(rs.map((r) => r.checks.lock_wait_ratio_pct))}`,
    ]);
  });
  return table(
    ["경우", "수준", "점주 수", "결제 완료 / 시도", "적립 합계(원) / 기대", "월·연 확보 증가분 = 적립", "불변 조건 통과", "교착", "호출 p50 / p95 / p99 / 최대(ms)", "처리량(건/초)", "p99 3초", "풀 대기 최대 / 락 대기 비율(%)"],
    rows,
  );
}

function walletTable(runs) {
  const byCase = groupBy(runs, (r) => r.label.replace(/-r\d+$/, ""));
  const rows = Object.entries(byCase).map(([label, rs]) => {
    const c = rs[0].conditions;
    const ck = rs[0].checks;
    return row([
      label,
      c.threads,
      `${list(rs, (r) => r.checks.completed)} / 기대 ${ck.expectedCompleted}`,
      list(rs, (r) => r.checks.walletBalance),
      `${list(rs, (r) => r.checks.earningAmountSum)} / 기대 ${ck.expectedEarningAmount} (월 한도 ${ck.monthlyLimit})`,
      list(rs, (r) => r.checks.limitUsed),
      list(rs, (r) => r.checks.monthlyReservedDelta),
      `${rs.filter((r) => r.checks.invariantsOk).length}/${rs.length}`,
      list(rs, (r) => r.checks.deadlocks),
    ]);
  });
  return table(["경우", "스레드", "결제 완료(회차별) / 기대", "지갑 잔액(원)", "적립 합계(원) / 기대", "월 한도 사용(원)", "월 예산 확보 증가분(원)", "불변 조건 통과", "교착"], rows);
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
  sections.push(`## ${sc}\n\n` + (sc.includes("2a") ? surgeTable(runs) : walletTable(runs)));
}

const doc = `# C19-2 인기 가맹점 쏠림 결과 (하네스, 결제 전체 경로)

라면·생수처럼 많이 사는 것을 파는 가맹점에 결제가 몰리는 모양을 결제 전체 경로(QR 사용 처리 → 지갑 차감 → 캐시백 적립 예약)로 본다. 캐시백 \`reserve\` 는 가맹점을 모르고 결제 경로에서만 가맹점 행을 읽으므로, 점주 한 곳에 몰려도 공유되는 행이 늘지 않는지가 질문이다. QR 은 미리 만들어 두고 결제 호출만 잰다. 커넥션 풀은 10개다.

- C19-2a 점주 쏠림: 100명이 30건씩(3,000건, 건당 10,000원, 적립 3% = 300원)을 점주 1·2·3곳에 몰아 결제한다(닫힌 루프, 팀 기준). 100곳에 흩어진 경우(spread100)를 기준선으로 같이 잰다. 참고 수준(ref)은 5 TPS 로 100건을 점주 1곳에 보낸다. 한계 근처(arr100, arr150)는 응답과 상관없이 정해진 도착률(100건/초 2,000건, 150건/초 3,000건)로 요청이 들어오는 열린 루프이고 점주 1곳 대 100곳을 같은 조건으로 비교한다. 이 두 경우의 p99 는 판정이 아니라 기록이다
- C19-2b 같은 지갑 연속 결제: 한 지갑(잔액 200만 원)이 45만 원짜리를 8번(순서대로 / 8스레드 동시에), 60번(60스레드 동시에) 결제한다. 잔액으로는 4건만 낼 수 있고, 월 적립 한도(50,000원)는 4번째 적립(13,500원 중 9,500원만)에서 닿는다
- 수준: team = 팀 기준(p99 3초 이내), ref = 참고 기준(p99 1초 이내)

판정: 2a ① 결제 전부 완료(실패 0) ② 적립 예정 건수·금액 일치, 월·연 예산 확보 증가분 = 적립 합계 ③ 월 한도 사용량 = 적립 합계 ④ 지갑 잔액 0, 원장 차감 건수 = 결제 건수, QR 사용 처리 = 결제 건수 ⑤ 교착 0 ⑥ 호출 p99 가 수준별 한도 안. 2b ① 잔액만큼만 완료(음수 없음) ② 적립 합계 = min(월 한도, 완료 × 건당 적립), 한도를 넘는 적립 없음 ③ 예산 확보 증가분 = 적립 합계 ④ 교착 0. A- 로 시작하는 폴더는 진단 실행(락 대기 로그 lock)이나 코드를 임시로 바꾼 실험(exp)이다. 실험 exp-noclamp(월 한도 상한 계산 제거), exp-nolimitlock(월 한도 행 잠금 제거), exp-merchant-lock(결제 트랜잭션에 점주 행 쓰기 잠금을 일부러 추가: 시험이 점주 경합을 잡을 만큼 민감한지 보는 것)은 측정 뒤 소스를 원복했고, 진단·실험의 지연은 그 실험을 설명할 때만 쓴다.

${sections.join("\n\n")}

지연은 이 PC(로컬 PostgreSQL, 커넥션 풀 10, k6 없이 같은 JVM 에서 호출)의 참고값이다. 호출 지연은 \`PaymentFacade.pay\` 한 번의 시간이다(풀·락 대기 포함). 락 대기 로그의 "대기 대상"은 DB 가 알려 주는 락 종류(transaction·tuple)이고 어느 테이블의 행인지는 말해 주지 않는다.
`;
fs.mkdirSync(outDir, { recursive: true });
fs.writeFileSync(path.join(outDir, "summary.md"), doc);
console.log("저장:", path.relative(root, path.join(outDir, "summary.md")));
