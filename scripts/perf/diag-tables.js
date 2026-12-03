// 진단 실행(문장 계측 -PperfProxy, 락 대기 로그 -PperfLockLog) 결과를 요약 표로 만든다. C3~C5 요약 스크립트가 함께 쓴다.
// 진단 실행의 지연·처리량은 쓰지 않는다. 문장 수, 잠금 보유 시간, 락 대기 대상을 본다.
const fs = require("fs");
const path = require("path");

const med = (a) => {
  const v = a.filter((x) => typeof x === "number").sort((x, y) => x - y);
  return v.length ? v[Math.floor((v.length - 1) / 2)] : null;
};
const round = (x, d = 2) => (x == null ? "-" : String(Math.round(x * 10 ** d) / 10 ** d));
const row = (c) => `| ${c.join(" | ")} |`;
const readJson = (f) => JSON.parse(fs.readFileSync(f, "utf8"));

/** 문장 계측 파일(proxy-*.json)을 경로(잠그는 순서)별로 모아 중앙값을 낸다. */
function proxyTable(dir) {
  const files = fs.readdirSync(dir).filter((f) => /^proxy-.*\.json$/.test(f)).sort();
  if (!files.length) return "";
  const byPath = {};
  for (const f of files) for (const [p, v] of Object.entries(readJson(path.join(dir, f)).paths ?? {})) (byPath[p] ??= []).push(v);
  const rank = (p) => (p === "(락 없음)" ? 1 : 0);
  const rows = Object.entries(byPath)
    .sort((a, b) => rank(a[0]) - rank(b[0]) || b[1].reduce((s, v) => s + v.count, 0) - a[1].reduce((s, v) => s + v.count, 0))
    .map(([p, vs]) => {
      const group = (key) => {
        const m = {};
        for (const v of vs) for (const [t, s] of Object.entries(v[key] ?? {})) (m[t] ??= []).push(s.p50);
        return Object.entries(m).map(([t, a]) => `${t} ${round(med(a))}`).join(", ");
      };
      return row([
        p,
        vs.reduce((s, v) => s + v.count, 0),
        round(med(vs.map((v) => v.tx_ms?.p50))),
        round(med(vs.map((v) => v.stmt_per_req?.p50)), 1),
        group("lock_hold_ms") || "-",
        group("segment_ms") || "-",
      ]);
    });
  return (
    `문장 계측(진단 실행 ${files.length}개 파일, 지연·처리량이 아니라 건당 문장 수와 시간의 몫을 본다)\n\n` +
    [row(["잠그는 순서", "트랜잭션 수", "트랜잭션 p50(ms)", "건당 문장 수(p50)", "잠금 보유 p50(ms, 대상별)", "구간별 p50(ms)"]), row(Array(6).fill("---")), ...rows].join("\n")
  );
}

/** 락 대기 로그 실행(lock_log=true)을 경우별로 표로 만든다. 누가 누구를 막았는지는 DB 표집(top_blockers)을 합산한다. */
function lockTable(dir) {
  const runs = fs.readdirSync(dir).filter((f) => f.endsWith(".json") && !f.startsWith("proxy-")).sort().map((f) => readJson(path.join(dir, f)));
  if (!runs.length) return "";
  const byCase = {};
  for (const r of runs) (byCase[r.label.replace(/-r\d+$/, "")] ??= []).push(r);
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
      rs.map((r) => r.checks.lock_wait_log_n ?? 0).join(", "),
      round(med(rs.map((r) => r.checks.lock_wait_log_total_ms)), 1),
      round(med(rs.map((r) => r.checks.lock_wait_log_p50_ms)), 1),
      round(Math.max(...rs.map((r) => r.checks.lock_wait_log_max_ms ?? 0)), 1),
      Object.entries(kinds).map(([t, v]) => `${t} ${v}`).join(", ") || "-",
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
    `락 대기 로그(DB 가 직접 잰 대기, 임계 ${thr}ms 이상만, 회차별 건수)\n\n` +
    [row(["경우", "대기 건수(회차별)", "합계 ms(중앙)", "p50 ms", "최대 ms", "대기 대상(합)", "불변 조건 통과"]), row(Array(7).fill("---")), ...rows].join("\n") +
    (top ? `\n\n막은 쪽 ← 막힌 쪽(DB 표집 합산, 상위 3)\n${top}` : "")
  );
}

module.exports = { proxyTable, lockTable };
