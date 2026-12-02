#!/usr/bin/env node
// C4(운영자 동작과 결제의 경합) 결과를 시나리오·경우(동작 시점)별로 요약한다.
//   node scripts/perf/summarize-c4.js [--data docs/perf/data] [--out docs/perf/result]
// 결과: docs/perf/result/cashback/C4/summary.md
const fs = require("fs");
const path = require("path");
const diag = require("./diag-tables");
const args = process.argv.slice(2);
const opt = {};
for (let i = 0; i < args.length; i += 2) opt[args[i].slice(2)] = args[i + 1];
const root = path.join(__dirname, "..", "..");
const dataDir = path.resolve(root, opt.data ?? "docs/perf/data", "cashback", "C4");
const outDir = path.resolve(root, opt.out ?? "docs/perf/result", "cashback", "C4");

const load = (dir) =>
  fs.existsSync(dir)
    ? fs.readdirSync(dir).filter((f) => f.endsWith(".json")).sort().map((f) => JSON.parse(fs.readFileSync(path.join(dir, f), "utf8")))
    : [];
const groupBy = (list, key) => list.reduce((m, x) => ((m[key(x)] ??= []).push(x), m), {});
const med = (a) => {
  const v = a.filter((x) => typeof x === "number").sort((x, y) => x - y);
  return v.length ? v[Math.floor((v.length - 1) / 2)] : null;
};
const max = (a) => Math.max(...a.filter((x) => typeof x === "number"));
const row = (c) => `| ${c.join(" | ")} |`;

// 시나리오별로 보여 줄 "결과" 칸: 라운드별 값 목록
const outcome = {
  rate: (list) => `요율 오적용 ${list.map((r) => r.checks.wrongRateBeforeEffective + r.checks.wrongRateAfterEffective).join(", ")} · 정책 행 ${list.map((r) => r.checks.policyRows).join(", ")}`,
  transfer: (list) => `이월 행 ${list.map((r) => r.checks.transferRows).join(", ")} · 이월액 ${list.map((r) => r.checks.carriedOut).join(", ")} · 이월 후 남은 예산 ${list.map((r) => r.checks.remainingAfter).join(", ")}`,
  limit: (list) => `한도 초과 거절 ${list.map((r) => r.checks.overLimit).join(", ")} · 새 한도 지갑 ${list.map((r) => r.checks.lateWalletsAtNewLimit).join(", ")}/5 · 불일치 지갑 ${list.map((r) => r.checks.limitUsageMismatchWallets).join(", ")}`,
  close: (list) => `거절 ${list.map((r) => r.checks.exhausted).join(", ")} · 이월액 ${list.map((r) => r.checks.carriedOut).join(", ")} · 마감 뒤 거절 ${list.map((r) => r.checks.lateExhausted).join(", ")}/20`,
};

const sections = [];
const scenarios = fs.existsSync(dataDir) ? fs.readdirSync(dataDir).sort((a, b) => (a.startsWith("A-") - b.startsWith("A-")) || a.localeCompare(b)) : [];
for (const sc of scenarios) {
  const runs = load(path.join(dataDir, sc));
  if (!runs.length) continue;
  if (sc.startsWith("A-proxy-")) {
    sections.push(`## ${sc} (문장 계측 진단)

` + diag.proxyTable(path.join(dataDir, sc)));
    continue;
  }
  if (sc.startsWith("A-lock-")) {
    sections.push(`## ${sc} (락 대기 로그 진단)

` + diag.lockTable(path.join(dataDir, sc)));
    continue;
  }
  const kind = Object.keys(outcome).find((k) => sc.includes("C4-" + k));
  const byCase = groupBy(runs, (r) => r.label.replace(/-r\d+$/, ""));
  const rows = Object.entries(byCase).map(([label, list]) => {
    const ok = list.filter((r) => r.checks.invariantsOk).length;
    return row([
      label,
      list[0].checks.doneWhenActionStarted,
      list.map((r) => r.checks.reserved).join(", "),
      list[0].checks.actionOutcomes,
      kind ? outcome[kind](list) : "",
      `${ok}/${list.length}`,
      `${max(list.map((r) => r.checks.deadlocks))}`,
      `${med(list.map((r) => r.checks.actionExecP50Ms))} / ${max(list.map((r) => r.checks.actionExecMaxMs))}ms`,
      `${med(list.map((r) => r.checks.reserveP50Ms))} / ${med(list.map((r) => r.checks.reserveP95Ms))}ms`,
      `${med(list.map((r) => r.checks.lock_wait_ratio_pct))}%`,
    ]);
  });
  sections.push(
    `## ${sc}\n\n` +
      [
        row(["경우(동작 시점)", "동작 출발 때 끝난 요청", "회차별 적립(확보)", "동작 결과(첫 회차)", "시나리오별 확인(회차별)", "불변 조건 통과", "교착 최대", "동작 실행 p50 / 최대", "reserve p50 / p95", "락 대기 비율(중앙)"]),
        row(Array(10).fill("---")),
        ...rows,
      ].join("\n"),
  );
}

const doc = `# C4 운영자 동작과 결제의 경합 결과 (하네스)

reserve 60건이 들어오는 중에 운영자가 예산 행을 건드린다. "경우"의 p25 는 요청의 25%가 끝났을 때 운영자 동작이 출발한다는 뜻이다(p0 는 시작과 동시, p75 는 75%). 월 배정은 요청 20배 분량이라 자동 공지선·긴급선에 닿지 않는다. 커넥션 풀은 10개, reserve 는 풀을 한꺼번에 6건까지만 쓴다.

- C4-rate: 요율 인하 2건 동시(3% → 2%, 적용 시각 25일 0시). 1건만 성공하고 나머지는 이번 달 인하 횟수 초과(CSH-009)여야 한다. 접수 시각이 20일인 60건은 항상 3%(300원), 인하가 끝난 뒤 출발한 접수 시각 28일 20건은 2%(200원)여야 한다
- C4-transfer: 수동 이월 3건 동시(배정의 40% 씩, 다음 달로). 남은 예산으로는 2건만 가능하고 나머지는 CSH-011 이어야 한다
- C4-limit: 이용자 월 한도 변경 2건 동시(60,000 → 900). 지갑 10개에 요청이 몰리고, 변경이 끝난 뒤 새 지갑 5개가 각각 4번 요청하면 3번 적립·1번 한도 초과(RRRL)여야 한다
- C4-close: 월 마감 3건 동시(시험 달 하나만, 남은 예산 자동 이월). 1건만 마감하고 나머지는 SKIPPED, 마감이 끝난 뒤 출발한 요청 20건은 모두 거절돼야 한다

판정: ① 교착 0, 운영자 동작이 5초 안에 끝남 ② 요율은 접수 시각 기준 ③ 월·연 예산 확보액, 적립 행(PENDING), 한도 사용량이 서로 맞고 남은 예산이 음수가 되지 않음.

${sections.join("\n\n")}

지연은 참고값이다. 동작 실행 시간은 운영자 동작 호출이 시작된 뒤 끝날 때까지(요청이 끝나길 기다린 시간은 뺌) 예산 행(또는 설정 행) 잠금과 풀을 기다린 시간을 포함한다. 락 대기 비율은 DB 표집(20ms 간격)에서 잠금을 기다리는 세션 비율이며 요청이 같은 연 예산 행에 줄을 서는 평소 값도 높다.
`;
fs.mkdirSync(outDir, { recursive: true });
fs.writeFileSync(path.join(outDir, "summary.md"), doc);
console.log("저장:", path.relative(root, path.join(outDir, "summary.md")));
