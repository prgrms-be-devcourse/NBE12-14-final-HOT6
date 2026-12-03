#!/usr/bin/env node
// C2(예산 소진 경계) 결과를 경우(K, N)별로 요약한다. 일반 요약기(summarize.js)는 스레드 수로 묶어서 같은 N 의 다른 경우가 섞이므로 따로 둔다.
//   node scripts/perf/summarize-c2.js [--data docs/perf/data] [--out docs/perf/result]
// 결과: docs/perf/result/cashback/C2/summary.md
const fs = require("fs");
const path = require("path");
const args = process.argv.slice(2);
const opt = {};
for (let i = 0; i < args.length; i += 2) opt[args[i].slice(2)] = args[i + 1];
const root = path.join(__dirname, "..", "..");
const dataDir = path.resolve(root, opt.data ?? "docs/perf/data", "cashback", "C2");
const outDir = path.resolve(root, opt.out ?? "docs/perf/result", "cashback", "C2");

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

const sections = [];
const scenarios = fs.existsSync(dataDir) ? fs.readdirSync(dataDir).sort((a, b) => (a.startsWith("A-") - b.startsWith("A-")) || a.localeCompare(b)) : [];
for (const sc of scenarios) {
  const runs = load(path.join(dataDir, sc));
  if (!runs.length) continue;
  const byCase = groupBy(runs, (r) => r.label.replace(/-r\d+$/, ""));
  const rows = Object.entries(byCase).map(([label, list]) => {
    const c = list[0];
    const ck = c.checks;
    const exp = ck.expectedReserved ?? ck.expectedEarned;
    const got = ck.reserved ?? ck.earnedPayments;
    const ok = list.filter((r) => r.checks.invariantsOk).length;
    return row([
      label,
      c.conditions.n,
      c.conditions.allocated,
      ck.contingency,
      exp,
      list.map((r) => r.checks.reserved ?? r.checks.earnedPayments).join(", "),
      ck.monthlyReserved,
      `${ok}/${list.length}`,
      `${med(list.map((r) => r.latencyMs?.p50))}ms`,
      `${med(list.map((r) => r.latencyMs?.max))}ms`,
    ]);
  });
  sections.push(
    `## ${sc}\n\n` +
      [row(["경우", "요청 N", "월 배정(원)", "대비금(원)", "기대 확보", "회차별 실제 확보", "월 확보(마지막 회차, 원)", "불변 조건 통과", "p50", "최대"]), row(Array(10).fill("---")), ...rows].join("\n"),
  );
}

const doc = `# C2 예산 소진 경계 결과 (하네스)

적립액은 건당 300원(10,000원 × 3%)이다. 월 배정은 "경우" 이름의 K×300원(+끝수)이고, 라운드마다 겹치지 않는 먼 달에 새로 만든다. **기대 확보**는 소진이 아니라 긴급선(대비금 × 긴급선 비율, 기본 10% × 0.5 = 배정의 5%) 때문에 그달이 먼저 중단되는 것까지 반영한 값이다: 확보 직후 남은 예산이 긴급선 이하가 되면 다음 건부터 거절된다. 그래서 배정이 적립액의 K배여도 확보가 K건이 되는 것은 남은 예산이 0 이 되는 순간에 긴급선이 닿을 때(K가 작을 때)뿐이다.

각 경우는 예열 1회를 버리고 5라운드를 돌렸다. 판정 항목: 확보 건수 = 기대, 거절 = N − 확보(사유 BUDGET_EXHAUSTED), 월·연 예산 확보 증가 = 확보 × 300원, 월 확보 ≤ 월 배정, 한도 사용량 합 = 확보액(거절된 건의 한도는 모두 복원), C2-pay 는 추가로 결제 N건 모두 COMPLETED, 지갑 잔액 = 원장 마지막 줄 잔액, 원장 2줄(충전·결제), 적립 없는 결제의 한도·예산 누수 0.

${sections.join("\n\n")}

지연(p50·최대)은 참고값이다. 이 시나리오의 목적은 정확성이라 지연·처리량은 판정에 쓰지 않는다.
`;
fs.mkdirSync(outDir, { recursive: true });
fs.writeFileSync(path.join(outDir, "summary.md"), doc);
console.log("저장:", path.relative(root, path.join(outDir, "summary.md")));
