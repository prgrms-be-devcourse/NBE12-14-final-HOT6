#!/usr/bin/env node
// C17(결제 수용량 탐색) 결과를 단계별로 요약한다.
//   node scripts/perf/summarize-c17.js [--data docs/perf/data] [--out docs/perf/result]
// 결과: docs/perf/result/cashback/C17/summary.md
const fs = require("fs");
const path = require("path");
const args = process.argv.slice(2);
const opt = {};
for (let i = 0; i < args.length; i += 2) opt[args[i].slice(2)] = args[i + 1];
const root = path.join(__dirname, "..", "..");
const dataDir = path.resolve(root, opt.data ?? "docs/perf/data", "cashback", "C17");
const outDir = path.resolve(root, opt.out ?? "docs/perf/result", "cashback", "C17");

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

function stepTable(runs, open) {
  const byCase = groupBy(runs, (r) => r.label.replace(/-r\d+$/, ""));
  const rows = Object.entries(byCase)
    .filter(([, rs]) => (rs[0].conditions.arrivalRate > 0) === open)
    .map(([label, rs]) => {
      const c = rs[0].conditions;
      const ck = rs[0].checks;
      return row([
        label,
        open ? `${c.arrivalRate}건/초 × 10초 (${c.users * c.callsPerUser}건)` : `${c.users}명 × ${c.callsPerUser}건 (${c.users * c.callsPerUser}건)`,
        `${list(rs, (r) => r.checks.completed)} / ${c.users * c.callsPerUser}`,
        `${rs.filter((r) => r.checks.invariantsOk).length}/${rs.length}`,
        list(rs, (r) => r.checks.deadlocks),
        `${med(rs.map((r) => r.checks.callP50Ms))} / ${med(rs.map((r) => r.checks.callP95Ms))} / ${med(rs.map((r) => r.checks.callP99Ms))} / ${Math.max(...rs.map((r) => r.checks.callMaxMs))}`,
        med(rs.map((r) => r.checks.throughput_rps)),
        med(rs.map((r) => r.checks.callP99Ms)) <= 3000 ? "안" : "넘음",
        `${Math.max(...rs.map((r) => r.checks.pool_pending_max))} / ${med(rs.map((r) => r.checks.lock_wait_ratio_pct))}`,
      ]);
    });
  return table(
    ["단계", "조건", "결제 완료(회차별) / 시도", "불변 조건 통과", "교착", "호출 p50 / p95 / p99 / 최대(ms, p는 회차 중앙)", "처리량(건/초, 중앙)", "p99 3초", "풀 대기 최대 / 락 대기 비율(%)"],
    rows,
  );
}

const runs = load(path.join(dataDir, "C17-capacity"));
const doc = `# C17 결제 수용량 탐색 결과 (하네스, 결제 전체 경로)

결제 전체 경로(QR 사용 처리 → 지갑 차감 → 캐시백 적립 예약)에 부하를 단계적으로 올려 몇 명(초당 몇 건)까지 받고 응답이 몇 초까지 늘어나는지, 처리량이 더 늘지 않는 지점이 어디인지 본다. 합격 판정이 아니라 한계 탐색이라 p99 는 기록만 하고, 단계마다 적립·예산·한도·잔액 불변 조건과 교착 0 만 판정한다. 건당 10,000원, 적립 3%(300원), 점주 20곳에 고르게 나눈다(쏠림은 C19-2). QR 은 미리 만들고 결제 호출만 잰다. 커넥션 풀은 10개다.

- 닫힌 루프: 사용자 50 → 400명이 한 명당 10건을 응답이 오는 대로 이어서 결제한다(팀 기준 100명 단계 포함)
- 열린 루프: 응답과 상관없이 도착률 50 → 300건/초로 10초 동안 요청을 넣는다. 한 지갑에 5건씩 나눈다

판정: ① 결제 전부 완료(실패 0) ② 적립 건수·금액, 월·연 예산 확보 증가분, 월 한도 사용량이 결제 건수 × 300원과 일치 ③ 지갑 잔액 0, 원장 차감 건수·QR 사용 처리 = 결제 건수 ④ 교착 0.

## 닫힌 루프 (사용자 수 상승)

${stepTable(runs, false)}

## 열린 루프 (도착률 상승)

${stepTable(runs, true)}

## HTTP(k6) 한계와의 비교

이 시험은 HTTP 를 거치지 않는다. HTTP 를 거치는 같은 결제 경로의 한계는 C1 의 k6 한계 TPS 측정(docs/perf/result/cashback/C1/C1-payment-cashback/summary.md, 3회전)을 그대로 인용한다. 새로 재지 않았다.

| 방식 | 호출 | 한계(건/초) |
| --- | --- | --- |
| k6 (C1, HTTP) | 요청 하나가 QR 생성 + 결제 두 번의 호출, 점주 20곳, 도착률 20건/초씩 200건/초까지 단계 30초 | 80 [80~100] |
| 이 하네스 (C17, JVM 직접 호출) | 결제만(QR 은 미리 만듦), 점주 20곳, 도착률 50~300건/초 단계 10초 | 약 130~180 (150건/초부터 지연 급증) |

두 값은 측정 범위가 달라 그대로 빼서 HTTP 계층의 몫으로 읽을 수 없다(k6 는 QR 생성 요청도 서버에 부하를 주고, 단계 구성도 다르다). 병목이 연간 예산 행이라는 점은 같고, 실제 한계는 HTTP 를 거친 k6 값(약 80건/초) 쪽이 현실에 가깝다. 같은 단계로 직접 비교하려면 C1 시나리오를 환경 변수(RAMP_START, RAMP_STEP, STEP_SEC)만 바꿔 다시 돌리면 된다.

지연은 이 PC(로컬 PostgreSQL, 커넥션 풀 10, HTTP·네트워크 없이 같은 JVM 에서 호출)의 참고값이다. 호출 지연은 \`PaymentFacade.pay\` 한 번의 시간이다(풀·락 대기 포함). 닫힌 루프의 지연은 사용자 수에 거의 비례해 늘고(처리량이 일정해 대기만 쌓임), 열린 루프는 도착률이 처리 능력을 넘는 순간 지연이 급격히 커진다. 
`;
fs.mkdirSync(outDir, { recursive: true });
fs.writeFileSync(path.join(outDir, "summary.md"), doc);
console.log("저장:", path.relative(root, path.join(outDir, "summary.md")));
