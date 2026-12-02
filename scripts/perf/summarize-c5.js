#!/usr/bin/env node
// C5(지급 배치와 취소) 결과를 시나리오·경우별로 요약한다.
//   node scripts/perf/summarize-c5.js [--data docs/perf/data] [--out docs/perf/result]
// 결과: docs/perf/result/cashback/C5/summary.md
const fs = require("fs");
const path = require("path");
const diag = require("./diag-tables");
const args = process.argv.slice(2);
const opt = {};
for (let i = 0; i < args.length; i += 2) opt[args[i].slice(2)] = args[i + 1];
const root = path.join(__dirname, "..", "..");
const dataDir = path.resolve(root, opt.data ?? "docs/perf/data", "cashback", "C5");
const outDir = path.resolve(root, opt.out ?? "docs/perf/result", "cashback", "C5");

const load = (dir) =>
  fs.existsSync(dir)
    ? fs.readdirSync(dir).filter((f) => f.endsWith(".json")).sort().map((f) => JSON.parse(fs.readFileSync(path.join(dir, f), "utf8")))
    : [];
const groupBy = (list, key) => list.reduce((m, x) => ((m[key(x)] ??= []).push(x), m), {});
const med = (a) => {
  const v = a.filter((x) => typeof x === "number").sort((x, y) => x - y);
  return v.length ? v[Math.floor((v.length - 1) / 2)] : null;
};
const row = (c) => `| ${c.join(" | ")} |`;
const list = (rs, f) => rs.map(f).join(", ");

// 시나리오별 "결과" 칸
const outcome = {
  throughput: (rs) => `지급 ${list(rs, (r) => r.checks.paid)} · 건/초 ${list(rs, (r) => r.checks.paidPerSec)}`,
  double: (rs) => `지급 합계 ${list(rs, (r) => r.checks.paidSum)} · 건너뜀 합계 ${list(rs, (r) => r.checks.skippedSum)} · 입금 기록 중복 ${list(rs, (r) => r.checks.duplicateEarnLines)}`,
  cancel: (rs) => `취소·회수 ${list(rs, (r) => r.checks.targetsCanceledOrClawedBack)}/${rs[0].checks.cancelTargets} · 회수 ${list(rs, (r) => r.checks.clawbackLines)} · 지급 ${list(rs, (r) => r.checks.paid)} · 건너뜀 ${list(rs, (r) => r.checks.skipped)}`,
  retry: (rs) => `1차 지급/실패 ${list(rs, (r) => r.checks.firstRunPaid + "/" + r.checks.firstRunFailed)} · 2차 지급/실패 ${list(rs, (r) => r.checks.secondRunPaid + "/" + r.checks.secondRunFailed)}`,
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
  const kind = Object.keys(outcome).find((k) => sc.includes("C5-" + k));
  const byCase = groupBy(runs, (r) => r.label.replace(/-r\d+$/, ""));
  const rows = Object.entries(byCase).map(([label, rs]) => {
    const ok = rs.filter((r) => r.checks.invariantsOk).length;
    return row([
      label,
      rs[0].conditions.n,
      kind ? outcome[kind](rs) : "",
      `${list(rs, (r) => r.checks.walletCashbackSum)} / ${list(rs, (r) => r.checks.paidSum)}`,
      `${ok}/${rs.length}`,
      `${Math.max(...rs.map((r) => r.checks.deadlocks ?? 0))}`,
      `${Math.round(med(rs.map((r) => r.wallMs)) / 100) / 10}초`,
    ]);
  });
  sections.push(
    `## ${sc}\n\n` +
      [
        row(["경우", "지급 대기 건수", "시나리오별 확인(회차별)", "지갑 캐시백 잔액 합 / 지급 합계", "불변 조건 통과", "교착 최대", "배치 시간(중앙)"]),
        row(Array(7).fill("---")),
        ...rows,
      ].join("\n"),
  );
}

const doc = `# C5 지급 배치와 취소 결과 (하네스)

지급 예정 시각이 지난 적립 예정 건을 SQL 로 만들고(월·연 예산 확보액, 월 한도 사용량도 같은 값으로 맞춤) 지급 배치를 돌린다. 한 건당 트랜잭션 하나(지갑 입금 → 상태 전환 → 확보→지급 예산 이동)다.

- C5-throughput: 1만 건을 배치 하나로 처리하는 처리량(건/초)
- C5-double: 배치 2개를 동시에 실행. 한 건도 두 번 지급되지 않아야 한다(지급 합계 = 건수, 입금 기록 중복 0)
- C5-cancel: 배치가 도는 중에 지급 대기 건의 5건 중 1건을 취소(지급 뒤면 회수)하고 새 reserve 100건이 계속 들어온다. p0 는 시작과 동시, p50 은 배치가 절반 처리됐을 때 출발
- C5-retry: 지갑 절반을 탈퇴 상태로 두고 배치(실패 건은 적립 예정으로 남음) → 지갑을 되돌리고 다시 배치(나머지 지급)

판정: ① 월 확보 = 적립 예정 합계, 월 지급 = 지급 완료 + 회수 합계(회수해도 지급 예산은 되돌리지 않는다), 연 예산도 같은 증가분 ② 지갑 캐시백 잔액 = 원장 합계 = 지급 합계, 같은 적립 건의 입금 기록이 둘이 아님 ③ 월 한도 사용량 = 적립 예정 + 지급 완료 합계 ④ 교착 0.

${sections.join("\n\n")}

처리량은 이 PC(로컬 PostgreSQL, 커넥션 풀 10)의 참고값이다. 보호 장치를 뺀 실험(A-) 폴더는 1라운드이며, A-no-paid-guard 의 라운드에는 예열 라운드가 남긴 지급 대상이 섞여 있다(그 라운드도 실패로 잡혔다).
`;
fs.mkdirSync(outDir, { recursive: true });
fs.writeFileSync(path.join(outDir, "summary.md"), doc);
console.log("저장:", path.relative(root, path.join(outDir, "summary.md")));
