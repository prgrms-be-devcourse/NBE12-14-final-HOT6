#!/usr/bin/env node
// C3(중단 전환 중 적립) 결과를 시나리오·경우(중단 시점)별로 요약한다.
//   node scripts/perf/summarize-c3.js [--data docs/perf/data] [--out docs/perf/result]
// 결과: docs/perf/result/cashback/C3/summary.md
const fs = require("fs");
const path = require("path");
const args = process.argv.slice(2);
const opt = {};
for (let i = 0; i < args.length; i += 2) opt[args[i].slice(2)] = args[i + 1];
const root = path.join(__dirname, "..", "..");
const dataDir = path.resolve(root, opt.data ?? "docs/perf/data", "cashback", "C3");
const outDir = path.resolve(root, opt.out ?? "docs/perf/result", "cashback", "C3");

const load = (dir) =>
  fs.existsSync(dir)
    ? fs.readdirSync(dir).filter((f) => f.endsWith(".json")).sort().map((f) => JSON.parse(fs.readFileSync(path.join(dir, f), "utf8")))
    : [];
const groupBy = (list, key) => list.reduce((m, x) => ((m[key(x)] ??= []).push(x), m), {});
const med = (a) => {
  const v = a.filter((x) => typeof x === "number").sort((x, y) => x - y);
  return v.length ? v[Math.floor((v.length - 1) / 2)] : null;
};
const fmt = (v) => (v === null || v === undefined || !isFinite(v) ? "-" : v + "ms");
const row = (c) => `| ${c.join(" | ")} |`;

const sections = [];
const scenarios = fs.existsSync(dataDir) ? fs.readdirSync(dataDir).sort((a, b) => (a.startsWith("A-") - b.startsWith("A-")) || a.localeCompare(b)) : [];
for (const sc of scenarios) {
  const runs = load(path.join(dataDir, sc));
  if (!runs.length) continue;
  if (sc.includes("C3-auto")) {
    const byAuto = groupBy(runs, (r) => r.label.replace(/-r\d+$/, ""));
    const autoRows = Object.entries(byAuto).map(([label, list]) => {
      const ck = list[0].checks;
      const ok = list.filter((r) => r.checks.invariantsOk).length;
      return row([
        label,
        list[0].conditions.allocated,
        list[0].conditions.n,
        list.map((r) => r.checks.reserved).join(", ") + ` / 기대 ${ck.expectReserved}`,
        list.map((r) => r.checks.exhausted).join(", "),
        ck.finalStatus,
        ck.history,
        `${ok}/${list.length}`,
      ]);
    });
    sections.push(
      `## ${sc}\n\n` +
        [row(["경우", "월 배정", "요청 N", "회차별 적립 / 기대", "회차별 거절", "최종 상태", "상태 이력", "불변 조건 통과"]), row(Array(8).fill("---")), ...autoRows].join("\n"),
    );
    continue;
  }
  const pay = sc.includes("pay");
  const byCase = groupBy(runs, (r) => r.label.replace(/-r\d+$/, ""));
  const rows = Object.entries(byCase).map(([label, list]) => {
    const ck = list[0].checks;
    const ok = list.filter((r) => r.checks.invariantsOk).length;
    const earned = (r) => (pay ? r.checks.earnedPayments : r.checks.reserved);
    const lateOk = (r) => (pay ? r.checks.lateEarned : r.checks.lateExhausted);
    return row([
      label,
      list[0].conditions.n,
      ck.doneWhenStopStarted,
      list.map(earned).join(", "),
      pay ? list.map((r) => r.checks.stoppedPayments - r.checks.lateRequests).join(", ") : list.map((r) => r.checks.exhausted).join(", "),
      pay ? `0건 적립 ${list.map(lateOk).join(", ")}` : `거절 ${list.map(lateOk).join(", ")}`,
      ck.history,
      `${ok}/${list.length}`,
      fmt(med(list.map((r) => r.checks.stopExecP50Ms))),
      fmt(Math.max(...list.map((r) => r.checks.stopExecMaxMs ?? -Infinity))),
    ]);
  });
  sections.push(
    `## ${sc}\n\n` +
      [
        row(["경우(중단 시점)", "요청 N", "중단 요청 출발 때 끝난 요청", "회차별 적립(확보)", pay ? "회차별 적립 0원 결제" : "회차별 거절", "중단 뒤 출발한 20건", "상태 이력", "불변 조건 통과", "중단 호출 실행 p50", "최대"]),
        row(Array(10).fill("---")),
        ...rows,
      ].join("\n"),
  );
}

const doc = `# C3 중단 전환 중 적립 결과 (하네스)

요청 N건이 들어오는 중에 월 예산이 중단으로 바뀌는 순간을 만든다. "경우"의 p25 는 요청의 25%가 끝났을 때 중단 요청 3건이 동시에 출발한다는 뜻이다(p0 는 시작과 동시, p75 는 75%). reserve 는 커넥션 풀을 한꺼번에 6건까지만 쓰게 해 중단 요청이 풀 대기에서 밀리지 않게 했다.

- C3-manual: 운영자 긴급 중단 3건 동시. 정상 → 중단 전이는 1건만 성공하고 나머지는 이미 중단됐다는 오류(CSH-012)여야 한다
- C3-sched: 공지 상태에서 중단 예약 시각이 지난 달을 스케줄러 2개가 동시에 처리(공지 → 중단). 전이는 1건만 일어난다
- C3-pay: 결제 전체에서 긴급 중단. 결제는 모두 COMPLETED 이고 적립만 멈춘다
- C3-auto: 운영자 동작 없이 reserve 만으로 자동 전이. 공지선은 남은 예산이 대비금(배정의 10%) 이하, 긴급선은 대비금의 50% 이하. chain 은 배정 10,000 에서 30건째에 공지, 32건째에 중단(32건 적립·28건 거절), notice 는 배정 19,500 에서 59건째에 공지만 되고 60건 모두 적립. 전이 지점과 이력(공지 1건, 중단 1건)이 요청 순서와 상관없이 같아야 한다

판정: ① 중단이 끝난 뒤 출발한 요청 20건은 하나도 적립되지 않는다 ② 확보한 건은 월·연 예산 확보액, 적립 행(PENDING), 한도 사용량에 정확히 남는다 ③ 거절된 건은 BUDGET_EXHAUSTED 로 기록되고 한도가 복원된다 ④ 상태 이력은 전이 한 번에 1건 ⑤ C3-pay 는 추가로 지갑 잔액 = 원장, 원장 2줄. 월 배정은 넉넉해서(요청 20배 분량) 자동 공지선·긴급선은 닿지 않는다.

${sections.join("\n\n")}

지연은 참고값이다. 중단 호출 실행 시간은 중단 요청이 출발한 뒤 끝날 때까지(요청 N%가 끝나길 기다린 시간은 뺌)이며 예산 행 잠금과 풀을 기다린 시간을 포함한다. 보호 장치를 뺀 실험(A-) 폴더는 1라운드이고 이 칸이 없을 수 있다.
`;
fs.mkdirSync(outDir, { recursive: true });
fs.writeFileSync(path.join(outDir, "summary.md"), doc);
console.log("저장:", path.relative(root, path.join(outDir, "summary.md")));
