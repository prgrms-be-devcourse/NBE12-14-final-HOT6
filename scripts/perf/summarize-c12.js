#!/usr/bin/env node
// C12(교차 교착 탐색) 결과를 시나리오·경우별로 요약한다.
//   node scripts/perf/summarize-c12.js [--data docs/perf/data] [--out docs/perf/result]
// 결과: docs/perf/result/cashback/C12/summary.md
const fs = require("fs");
const path = require("path");
const args = process.argv.slice(2);
const opt = {};
for (let i = 0; i < args.length; i += 2) opt[args[i].slice(2)] = args[i + 1];
const root = path.join(__dirname, "..", "..");
const dataDir = path.resolve(root, opt.data ?? "docs/perf/data", "cashback", "C12");
const outDir = path.resolve(root, opt.out ?? "docs/perf/result", "cashback", "C12");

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

/** 문장 계측 진단(proxy-*.json): 잠그는 순서별 트랜잭션 수·시간·문장 수. 지연·처리량이 아니라 락 순서를 본다. */
function proxyTable(dir) {
  const files = fs.readdirSync(dir).filter((f) => /^proxy-.*\.json$/.test(f)).sort();
  if (!files.length) return "";
  const byPath = {};
  for (const f of files) for (const [p, v] of Object.entries(JSON.parse(fs.readFileSync(path.join(dir, f), "utf8")).paths ?? {})) (byPath[p] ??= []).push(v);
  const rows = Object.entries(byPath)
    .filter(([p]) => p !== "(락 없음)")
    .sort((a, b) => b[1].reduce((s, v) => s + v.count, 0) - a[1].reduce((s, v) => s + v.count, 0))
    .map(([p, vs]) => row([p, vs.reduce((s, v) => s + v.count, 0), vs.reduce((s, v) => s + v.rollbacks, 0), med(vs.map((v) => v.tx_ms?.p50)), med(vs.map((v) => v.stmt_per_req?.p50))]));
  return [
    `문장 계측(진단 실행 ${files.length}개 파일, 지연·처리량이 아니라 경로별 잠그는 순서를 본다)\n`,
    row(["잠그는 순서", "트랜잭션 수(전체 회차)", "롤백", "트랜잭션 p50(ms)", "건당 문장 수(p50)"]),
    row(Array(5).fill("---")),
    ...rows,
  ].join("\n");
}

/** 락 대기 로그 실행(lock_log=true): DB 가 직접 잰 대기(임계값 이상만)를 경우별로 모은다. 지연·처리량은 쓰지 않는다. */
function lockTable(dir) {
  const runs = load(dir);
  if (!runs.length) return "";
  const byCase = groupBy(runs, (r) => r.label.replace(/-r\d+$/, ""));
  const rows = Object.entries(byCase).map(([label, rs]) => {
    const kinds = {};
    for (const r of rs) for (const [t, v] of Object.entries(r.checks.lock_wait_log_by_object ?? {})) kinds[t] = (kinds[t] ?? 0) + v;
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
  const thr = runs[0].checks.lock_wait_log_threshold_ms ?? 5;
  return [
    `락 대기 로그(DB 가 직접 잰 대기, 임계 ${thr}ms 이상만)\n`,
    row(["경우", "대기 건수(회차별)", "합계 ms(중앙)", "p50 ms(중앙)", "최대 ms", "대기 대상(합)", "교착(회차별)", "불변 조건 통과"]),
    row(Array(8).fill("---")),
    ...rows,
  ].join("\n");
}

const sections = [];
const scenarios = fs.existsSync(dataDir) ? fs.readdirSync(dataDir).sort((a, b) => (a.startsWith("A-") - b.startsWith("A-")) || a.localeCompare(b)) : [];
for (const sc of scenarios) {
  const runs = load(path.join(dataDir, sc));
  if (!runs.length) continue;
  if (sc.startsWith("A-lock-")) {
    sections.push(`## ${sc} (락 대기 로그 진단)\n\n` + lockTable(path.join(dataDir, sc)));
    continue;
  }
  if (sc.startsWith("A-proxy-")) {
    sections.push(`## ${sc} (문장 계측 진단)\n\n` + proxyTable(path.join(dataDir, sc)));
    continue;
  }
  const byCase = groupBy(runs, (r) => r.label.replace(/-r\d+$/, ""));
  const rows = Object.entries(byCase).map(([label, rs]) => {
    const ok = rs.filter((r) => r.checks.invariantsOk).length;
    const tasks = rs[0].conditions.wallets !== undefined ? rs.map((r) => r.checks.tasksOk ?? r.checks.withdrawOk).join(", ") : "";
    return row([
      label,
      rs[0].conditions.crossYear ? "서로 다른 해" : "같은 해",
      tasks,
      list(rs, (r) => r.checks.deadlocks),
      `${ok}/${rs.length}`,
      list(rs, (r) => (r.checks.paidSum ?? "") + (r.checks.clawedBackSum ? `/${r.checks.clawedBackSum}` : "")).replace(/^[,/ ]+$/, ""),
      `${Math.round(med(rs.map((r) => r.wallMs)) / 100) / 10}초`,
    ]);
  });
  sections.push(
    `## ${sc}\n\n` +
      [
        row(["경우", "두 달", "성공한 작업(회차별)", "교착(회차별)", "불변 조건 통과", "지급/회수 합계(회차별)", "실행 시간(중앙)"]),
        row(Array(7).fill("---")),
        ...rows,
      ].join("\n"),
  );
}

const doc = `# C12 교차 교착 탐색 결과 (하네스)

락 순서를 코드로 점검했을 때 뒤집힐 수 있다고 본 경로를 많은 스레드로 섞어 교착(40P01)이 나는지 본다. 모든 라운드에서 교착 0과 모든 작업의 성공이 합격이다.

- C12-1 탈퇴 순회: 지갑 8개를 동시에 탈퇴시킨다. 지갑마다 대기 적립이 두 달에 걸쳐 있고, 짝수 번째 지갑은 첫째 달 건을, 홀수 번째 지갑은 둘째 달 건을 먼저 쌓았다. 탈퇴는 대기 적립을 훑으며 건마다 연 예산 → 월 예산을 잠그므로, 두 달이 서로 다른 해이면 연 예산 행을 반대 순서로 잠글 수 있다(같은 해는 대조군)
- C12-2 마감 대 취소: 첫째 달 마감 2건과 두 달의 적립 취소(3건에 1건, 8개 스레드). 같은 해(3월→4월)와 해를 넘기는 경우(12월→1월)
- C12-3 섞기: 지급 배치 1개, 결제 취소와 같은 순서(지갑 → 적립)의 취소 4개(7건에 1건, 지급이 4분의 1 끝난 뒤 출발해 회수도 섞임), 지갑 4개의 탈퇴

판정: ① 교착 0, 모든 작업 성공 ② 월 확보 = 적립 예정 합계, 월 지급 = 지급 완료 + 회수 합계, 연 예산도 같은 증가분 ③ 월 한도 사용량 = 적립 예정 + 지급 완료 합계 ④ 지갑 캐시백 잔액 = 원장 합계 = 지급 완료 합계. A- 로 시작하는 폴더는 코드를 임시로 바꾼 실험이다(A-release-month-first: 취소의 예산 반환을 월 → 연 순서로 뒤집음, A-fix-sorted-withdraw: 탈퇴가 대기 적립을 달 순서로 훑게 고침, A-wallet-last: 직접 취소가 지갑을 적립 뒤에 잠그게 뒤집음).

${sections.join("\n\n")}
`;
fs.mkdirSync(outDir, { recursive: true });
fs.writeFileSync(path.join(outDir, "summary.md"), doc);
console.log("저장:", path.relative(root, path.join(outDir, "summary.md")));
