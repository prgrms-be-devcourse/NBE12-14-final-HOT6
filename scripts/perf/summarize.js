 #!/usr/bin/env node
// 측정 결과 JSON(docs/perf/data/<도메인>/<묶음>/<시나리오>)을 사람이 읽는 요약으로 만든다.
//
//   node scripts/perf/summarize.js <시나리오> [옵션]
//
//   --run <번호>        측정 실행 번호(없으면 가장 최근)
//   --diag <번호>       진단 실행(문장 계측) 번호(없으면 측정 실행과 같은 번호, 없으면 가장 최근)
//   --lock <번호>       락 대기 로그 실행 번호(없으면 가장 최근)
//   --desc <문장>       1번 표 위에 쓸 시나리오 설명
//   --with <시나리오>   비교군. 1번 절에 표를 더하고 그래프에 선을 더한다(예: C1-excluded)
//   --compare <시나리오> 같은 락 테이블의 락 보유 시간(p50)을 나란히 비교한다(예: C1-budget)
//   --rows <폴더 이름>  잠그는 행 수 JSON 폴더(기본: <시나리오>-locked-rows, 없으면 <앞부분>-locked-rows)
//   --data <폴더>       입력(기본 docs/perf/data), --out <폴더> 출력(기본 docs/perf/result)
//
// 결과: <out>/<도메인>/<묶음>/<시나리오>/summary.md 와 그래프(threads-p50.svg, 처리량이 있으면 threads-throughput.svg).
//
// 요약의 절은 시나리오와 관계없이 항상 같다. 측정하지 않았거나 측정할 수 없는 지표는 **빈칸**으로 둔다
// (해당 실행을 하지 않았거나, 1스레드 기준이 없거나, 그 시나리오에 없는 지표). 외부 패키지 없이 Node 만 쓴다.
const fs = require("fs");
const path = require("path");

// ---------- 인자 ----------
const args = process.argv.slice(2);
const opt = {};
const positional = [];
for (let i = 0; i < args.length; i++) {
  if (args[i].startsWith("--")) opt[args[i].slice(2)] = args[++i];
  else positional.push(args[i]);
}
if (!positional[0]) {
  console.error("사용: node scripts/perf/summarize.js <시나리오> [--run 번호] [--diag 번호] [--lock 번호] [--with 시나리오] [--compare 시나리오]");
  process.exit(1);
}
const root = path.join(__dirname, "..", "..");
const dataDir = path.resolve(root, opt.data ?? "docs/perf/data");
const outDir = path.resolve(root, opt.out ?? "docs/perf/result");

/**
 * 시나리오 폴더의 data 기준 상대 경로. 이름만 주면 data/<이름>, data/<도메인>/<이름>, data/<도메인>/<묶음>/<이름> 순으로 찾는다
 * (예: C1-budget → cashback/C1/C1-budget). 경로(cashback/C1/C1-budget)를 그대로 줘도 된다.
 */
function scDir(sc) {
  const subdirs = (rel) => {
    const p = path.join(dataDir, rel);
    return fs.existsSync(p) ? fs.readdirSync(p, { withFileTypes: true }).filter((e) => e.isDirectory()).map((e) => path.posix.join(rel, e.name)) : [];
  };
  const candidates = [sc, ...subdirs("").map((d) => path.posix.join(d, sc)), ...subdirs("").flatMap(subdirs).map((d) => path.posix.join(d, sc))];
  return candidates.find((c) => fs.existsSync(path.join(dataDir, c))) ?? sc;
}
const dirOf = (sc) => path.join(dataDir, scDir(sc));
// k6 결과(<run>/measure, <run>/limit)는 형식이 달라 별도 스크립트가 읽는다
if (["measure", "limit"].some((k) => fs.existsSync(path.join(dirOf(positional[0]), k)))) {
  console.error(`k6 결과입니다. 다음으로 요약하세요: node scripts/perf/summarize-k6.js ${positional[0]}`);
  process.exit(1);
}
const scenario = path.basename(scDir(positional[0]));

// ---------- 값 다루기 (측정하지 않은 값은 빈 문자열) ----------
const med = (a) => {
  a = a.filter((x) => x != null).sort((x, y) => x - y);
  return a.length ? a[Math.floor((a.length - 1) / 2)] : null;
};
const fmt = (x, d = 1) => (x == null || Number.isNaN(x) ? "" : Number(x).toFixed(d).replace(/\.0+$/, "").replace(/(\.\d*[1-9])0+$/, "$1"));
const ms = (x, d = 1) => (x == null || Number.isNaN(x) ? "" : `${fmt(x, d)}ms`);
const rng = (a, d = 1) => {
  a = a.filter((x) => x != null);
  return a.length ? `${fmt(Math.min(...a), d)}~${fmt(Math.max(...a), d)}` : "";
};
const short = (t) => t.replace(/^cashback_/, "");
const readJson = (f) => JSON.parse(fs.readFileSync(f, "utf8"));
const num = (s) => (/^t(\d+)$/.test(s) ? Number(RegExp.$1) : null);
const row = (cells) => `| ${cells.join(" | ")} |`;
const header = (cols, align) => `${row(cols)}\n${row(cols.map((_, i) => (align?.[i] === "r" ? "---:" : "---")))}`;
const blanks = (n) => Array.from({ length: n }, () => "");

// ---------- 입력 읽기 ----------
function files(sc) {
  const dir = dirOf(sc);
  return fs.existsSync(dir) ? fs.readdirSync(dir).filter((f) => f.endsWith(".json")).sort() : [];
}

/** 하네스 결과(측정·진단·락 로그 실행이 모두 여기에 들어 있다). 파일 이름이 시각 순이다. */
function harness(sc) {
  return files(sc)
    .filter((f) => !f.startsWith("proxy-") && !f.endsWith("-rows.json"))
    .map((f) => ({ file: f, d: readJson(path.join(dirOf(sc), f)) }))
    .filter((x) => x.d.checks && x.d.latencyMs);
}
const kindOf = (d) => (d.conditions?.proxy ? "diag" : d.conditions?.lock_log ? "lock" : "measure");
const runOf = (d) => d.conditions?.run ?? "";
const groupKey = (d) => (d.conditions?.threads != null ? `t${d.conditions.threads}` : String(d.label).replace(/-r\d+$/, ""));

function latestRun(list, kind) {
  const of = list.filter((x) => kindOf(x.d) === kind);
  return of.length ? runOf(of[of.length - 1].d) : null;
}

function groupBy(list, kind, run) {
  const by = {};
  if (run == null) return by;
  for (const { d } of list) if (kindOf(d) === kind && runOf(d) === run) (by[groupKey(d)] ??= []).push(d);
  return by;
}

/** 문장 계측 파일: proxy-<실행>-t<N>-r<K>.json */
function proxyFiles(sc) {
  const out = [];
  for (const f of files(sc)) {
    const m = /^proxy-(.+)-(t\d+)-r\d+\.json$/.exec(f);
    if (m) out.push({ run: m[1], key: m[2], d: readJson(path.join(dirOf(sc), f)), mtime: fs.statSync(path.join(dirOf(sc), f)).mtimeMs });
  }
  return out.sort((a, b) => a.mtime - b.mtime);
}

const sortKeys = (keys) => [...keys].sort((a, b) => (num(a) != null && num(b) != null ? num(a) - num(b) : a.localeCompare(b, undefined, { numeric: true })));
const label = (k) => (num(k) != null ? `${num(k)}스레드` : k);

// ---------- 1번 표 ----------
const EXTRA_COLS = [
  // 시나리오가 따로 남기는 값. 자료가 있을 때만 열이 생긴다
  ["budget_cost_ms_per_req", "예산 처리 비용(ms/건)", 1],
  ["throughput_ratio_vs_excluded", "제외 대비 처리량", 2],
];

function outcome(d) {
  return Object.entries(d.counts).map(([k, v]) => `${k} ${v}`).join(", ");
}

function mainTable(sc, by) {
  const keys = sortKeys(Object.keys(by));
  const extras = EXTRA_COLS.filter(([k]) => keys.some((g) => by[g].some((d) => d.checks[k] != null)));
  const head = ["시나리오", "조건", "라운드", "불변 조건", "결과(1라운드)", "p50", "p95", "최대", "처리량(건/초)", "락 대기(%)", "풀 대기 최대", "교착", ...extras.map((c) => c[1])];
  const lines = [header(head)];
  for (const g of keys) {
    const r = by[g];
    const ok = r.filter((d) => d.checks.invariantsOk).length;
    const kind = Object.keys(r[0].groups ?? {})[0];
    const c = (fn, d = 1) => fmt(med(r.map(fn)), d);
    const th = r.map((d) => d.checks.throughput_rps);
    lines.push(
      row([
        sc,
        kind ? `${g} (${kind})` : g,
        r.length,
        `${ok === r.length ? "✅" : "❌"} ${ok}/${r.length}`,
        outcome(r[0]),
        ms(med(r.map((d) => d.latencyMs.p50))),
        ms(med(r.map((d) => d.latencyMs.p95))),
        ms(med(r.map((d) => d.latencyMs.max))),
        th.every((v) => v == null) ? "" : `${fmt(med(th), 0)} (${rng(th, 0)})`,
        c((d) => d.checks.lock_wait_ratio_pct, 0),
        c((d) => d.checks.pool_pending_max, 0),
        c((d) => d.checks.deadlocks, 0),
        ...extras.map(([k, , dg]) => c((d) => d.checks[k], dg)),
      ]),
    );
  }
  return lines.join("\n");
}

/** 시나리오가 따로 남기는 구간별 시간(키가 Ms 로 끝나는 값)을 조건별 중앙값 표로 만든다. 없으면 빈 문자열. */
function timingTable(by) {
  const keys = sortKeys(Object.keys(by));
  const names = [];
  for (const g of keys) for (const d of by[g]) for (const k of Object.keys(d.checks)) if (/[A-Za-z_]Ms$/.test(k) && typeof d.checks[k] === "number" && !names.includes(k)) names.push(k);
  if (!names.length) return "";
  const lines = [header(["구간 (ms, 라운드 중앙값)", ...keys], ["l", ...keys.map(() => "r")])];
  for (const k of names) lines.push(row([k.replace(/Ms$/, ""), ...keys.map((g) => fmt(med(by[g].map((d) => d.checks[k])), 0))]));
  return ["", "", lines.join(String.fromCharCode(10))].join(String.fromCharCode(10));
}

function commitLine(by, runs) {
  const e = Object.values(by)[0][0].environment;
  const extra = [];
  if (runs.diag && runs.diag !== runs.measure) extra.push(`진단 실행 ${runs.diag}`);
  if (runs.lock) extra.push(`락 로그 실행 ${runs.lock}`);
  return `기준 커밋: ${e.commit}${e.dirty ? " (커밋하지 않은 수정 포함)" : ""}, 실행 번호: ${runs.measure || "-"}${extra.length ? ", " + extra.join(", ") : ""}, 커넥션 풀 ${e.poolSize}, ${e.cpus} CPU, PostgreSQL ${e.postgresVersion}`;
}

// ---------- 그래프 ----------
function lineChart(title, yLabel, series, xs) {
  const W = 680, H = 340, L = 70, R = 650, T = 56, B = 284;
  const maxY = Math.max(...series.flatMap((s) => s.values.filter((v) => v != null)));
  const nice = (v) => { const p = Math.pow(10, Math.floor(Math.log10(v))); const f = v / p; return (f <= 1 ? 1 : f <= 2 ? 2 : f <= 5 ? 5 : 10) * p; };
  const top = nice(maxY * 1.05);
  const y = (v) => B - (v / top) * (B - T);
  const x = (i) => L + ((i + 0.5) / xs.length) * (R - L);
  const colors = ["#dc2626", "#2563eb", "#059669"];
  let s = `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 ${W} ${H}" width="${W}" height="${H}" font-family="Apple SD Gothic Neo, Malgun Gothic, Noto Sans KR, sans-serif">\n<rect width="${W}" height="${H}" fill="#ffffff"/>\n`;
  s += `<text x="${L}" y="30" font-size="16" fill="#1f2430" text-anchor="start" font-weight="600">${title}</text>\n`;
  for (let k = 0; k <= 5; k++) {
    const v = (top / 5) * k, yy = y(v);
    s += `<line x1="${L}" x2="${R}" y1="${yy.toFixed(1)}" y2="${yy.toFixed(1)}" stroke="#e5e7eb"/>\n<text x="${L - 8}" y="${(yy + 4).toFixed(1)}" font-size="11" fill="#6b7280" text-anchor="end" font-weight="400">${v.toLocaleString("en-US")}</text>\n`;
  }
  s += `<text x="14" y="46" font-size="11" fill="#6b7280" text-anchor="start" font-weight="400">${yLabel}</text>\n`;
  xs.forEach((n, i) => { s += `<text x="${x(i).toFixed(1)}" y="304" font-size="12" fill="#1f2430" text-anchor="middle" font-weight="400">${n}개</text>\n`; });
  s += `<text x="360" y="330" font-size="11" fill="#6b7280" text-anchor="middle" font-weight="400">동시 요청 수 (스레드)</text>\n`;
  series.forEach((se, si) => {
    const c = colors[si % colors.length];
    const pts = se.values.map((v, i) => (v == null ? null : [x(i), y(v)])).filter(Boolean);
    s += `<polyline points="${pts.map(([px, py]) => `${px.toFixed(1)},${py.toFixed(1)}`).join(" ")}" fill="none" stroke="${c}" stroke-width="2.5" />\n`;
    pts.forEach(([px, py]) => { s += `<circle cx="${px.toFixed(1)}" cy="${py.toFixed(1)}" r="4" fill="${c}"/>\n`; });
    const ly = 70 + si * 18;
    const last = [...se.values].reverse().find((v) => v != null);
    s += `<line x1="86" x2="108" y1="${ly}" y2="${ly}" stroke="${c}" stroke-width="2.5" />\n<text x="114" y="${ly + 4}" font-size="12" fill="#1f2430" text-anchor="start" font-weight="400">${se.name}  (${xs[xs.length - 1]}개: ${fmt(last, 0)})</text>\n`;
  });
  return s + "</svg>\n";
}

const seriesOf = (by, keys, fn) => keys.map((k) => (by[k] ? med(by[k].map(fn)) : null));

// ---------- 구간 이름(계획서 ⑤ 단계와의 대응) ----------
const STAGES = [
  ["payment", "① 결제 행"],
  ["qr_code", "② QR 조건부 UPDATE"],
  ["wallet", "③ 지갑 락·차감"],
  ["wallet_transaction", "③ 지갑 원장 INSERT"],
  ["merchant", "④ 가맹점 조회"],
  ["operator_setting_schedule", "⑤-0 설정 조회"],
  ["operator_setting", "⑤-0 설정 조회"],
  ["cashback_policy", "⑤-0 정책·요율 조회"],
  ["cashback_earning", "⑤-0 기존 적립 조회, ⑤-3 적립 INSERT"],
  ["cashback_monthly_limit", "⑤-1 월 한도 락·차감, ⑤-3 남은 한도 조회"],
  ["cashback_annual_budget", "⑤-2 연 예산 확보"],
  ["cashback_monthly_budget", "⑤-2 월 예산 확보·중단 판정"],
  ["(commit)", "커밋"],
  ["(문장 사이 앱 시간)", "앱 처리(문장 사이)"],
];

// ---------- 자료 모으기 ----------
const all = harness(scenario);
if (!all.length) {
  console.error(`결과가 없다: ${dirOf(scenario)}`);
  process.exit(1);
}
const proxies = proxyFiles(scenario);
const runs = {
  measure: opt.run ?? latestRun(all, "measure"),
  lock: opt.lock ?? latestRun(all, "lock"),
};
runs.diag = opt.diag ?? (proxies.some((p) => p.run === runs.measure) ? runs.measure : proxies.length ? proxies[proxies.length - 1].run : null);

const measured = groupBy(all, "measure", runs.measure);
if (!Object.keys(measured).length) {
  console.error(`측정 실행 결과가 없다(실행 번호 ${runs.measure}). --run 으로 지정한다.`);
  process.exit(1);
}
const keys = sortKeys(Object.keys(measured)); // 모든 절의 열·행 기준
const poolSize = all[0].d.environment.poolSize;

// 규모 측정은 조건에 threads 가 없어 하네스 결과는 m100 같은 키로 묶이는데, 문장 계측 파일 이름은 항상 t1 이다.
// 이 경우 실행 시각이 가장 가까운 진단 하네스 결과(0.5초 안)의 키로 바꾸고, 짝이 없는 파일(워밍업 라운드)은 뺀다.
const toMs = (iso) => Date.parse(String(iso).replace(/(\.\d{3})\d*/, "$1"));
const diagHarness = all.filter((x) => kindOf(x.d) === "diag" && runOf(x.d) === runs.diag);
const scaleDiag = diagHarness.length > 0 && diagHarness.every((x) => x.d.conditions?.threads == null);
const diagProxies = proxies
  .filter((p) => p.run === runs.diag)
  .flatMap((p) => {
    if (!scaleDiag) return [p];
    const at = toMs(p.d.environment?.executedAt);
    const hit = diagHarness.find((x) => {
      const gap = toMs(x.d.environment?.executedAt) - at;
      return gap >= 0 && gap <= 500;
    });
    return hit ? [{ ...p, key: groupKey(hit.d) }] : [];
  });

const diagByKey = {}; // 키 -> 경로 -> [그룹]
const acquireByKey = {};
for (const p of diagProxies) {
  for (const [p0, g] of Object.entries(p.d.paths ?? {})) ((diagByKey[p.key] ??= {})[p0] ??= []).push(g);
  if (p.d.pool_acquire_ms) (acquireByKey[p.key] ??= []).push(p.d.pool_acquire_ms);
}
const hasDiag = Object.keys(diagByKey).length > 0;
const diagKeys = sortKeys(Object.keys(diagByKey));
const isFree = (p0) => p0.startsWith("(");
const lockPaths = [...new Set(diagKeys.flatMap((k) => Object.keys(diagByKey[k]).filter((p0) => !isFree(p0))))];
const cell = (k, p0, fn, d = 1) => {
  const list = diagByKey[k]?.[p0];
  return list ? fmt(med(list.map(fn)), d) : "";
};
const segNames = (p0) => new Set(diagKeys.flatMap((k) => (diagByKey[k]?.[p0] ?? []).flatMap((g) => Object.keys(g.segment_ms))));
const segP50 = (k, p0, t) => med((diagByKey[k]?.[p0] ?? []).map((g) => g.segment_ms?.[t]?.p50));
const holdP50 = (k, p0, t) => med((diagByKey[k]?.[p0] ?? []).map((g) => g.lock_hold_ms?.[t]?.p50));

/**
 * 조건 k 의 병목 락: 가장 건수가 많은 락 경로에서, 문장 시간(락 대기 포함)이 가장 큰 락 테이블.
 * 1스레드나 비교 기준이 없는 조건은 경합이 없어 병목을 정할 수 없으므로 null.
 */
function bottleneck(k) {
  if (num(k) == null || num(k) <= 1 || !diagByKey[k]) return null;
  const paths = Object.entries(diagByKey[k]).filter(([p0]) => !isFree(p0));
  if (!paths.length) return null;
  const [p0] = paths.sort((a, b) => b[1].reduce((s, g) => s + g.count, 0) - a[1].reduce((s, g) => s + g.count, 0))[0];
  let best = null;
  for (const t of p0.split(" > ")) {
    const seg = segP50(k, p0, t);
    const hold = holdP50(k, p0, t);
    if (seg != null && hold != null && (best == null || seg > best.seg)) best = { table: t, seg, hold, path: p0 };
  }
  return best;
}

// ---------- 절 ----------
const sections = [];
const add = (title, body) => sections.push({ title, body: body.trim() });
const note = (text) => `\n\n*${text}*`;

// 1. 측정 실행
{
  let body = `${opt.desc ?? `${scenario} (조건별 라운드 중앙값)`}\n\n${mainTable(scenario, measured)}\n\n표의 열: p50·p95·최대는 응답 시간(ms), 처리량은 건/초(괄호는 [최소~최대]), 락 대기(%)는 활성 세션 중 락을 기다린 세션의 비율, 풀 대기 최대는 연결을 기다린 스레드 수의 최댓값, 교착은 \`pg_stat_database.deadlocks\` 증가분이다. 커넥션 풀 크기 ${poolSize}.${timingTable(measured)}`;
  if (opt.with) {
    const wl = harness(opt.with);
    const w = groupBy(wl, "measure", latestRun(wl, "measure"));
    for (const k of Object.keys(w)) if (!measured[k]) delete w[k];
    if (Object.keys(w).length) body += `\n\n**비교: ${opt.with}** (같은 조건만)\n\n${mainTable(opt.with, w)}`;
  }
  add("응답 시간 · 처리량 · 오류율 · 불변 조건 · 풀 대기 스레드 수 · 락 대기 비율 · 교착 (측정 실행)", body);
}

// 2. 락 대기 시간
{
  const byLock = groupBy(all, "lock", runs.lock);
  const thr = Object.values(byLock)[0]?.[0].checks.lock_wait_log_threshold_ms ?? 5;
  const n2 = sections.length + 1;
  let direct = `### ${n2}-1. 직접 측정 (DB 로그)\n\nDB 가 락 대기를 서버 로그에 남기는 기능(\`log_lock_waits\`, 임계값 ${thr}ms)으로 잰 값이다. **${thr}ms 미만의 대기는 기록되지 않는다.** 락 대기 로그를 켠 별도 실행(\`-PperfLockLog=true\`)의 값이라 지연·처리량은 쓰지 않는다.\n\n`;
  direct += `${header(["조건", "대기 건수", "요청당 대기 건수", "요청당 대기 합 (ms)", "대기 1건 p50 (ms)", "대기 1건 최대 (ms)", "대기한 락 종류", "구간 시간 추정 (병목 구간, ms)"], [0, "r", "r", "r", "r", "r", 0, 0])}\n`;
  for (const k of keys) {
    const r = byLock[k];
    const n = num(k);
    const b = bottleneck(k);
    const base = b && diagByKey.t1 ? segP50("t1", Object.keys(diagByKey.t1).find((p0) => !isFree(p0)), b.table) : null;
    const est = b && base != null ? `${fmt(Math.max(0, b.seg - base))} (${short(b.table)})` : "";
    if (!r) {
      direct += `${row([k, "", "", "", "", "", "", est])}\n`;
      continue;
    }
    const cnt = med(r.map((d) => d.checks.lock_wait_log_n));
    const tot = med(r.map((d) => d.checks.lock_wait_log_total_ms));
    const kinds = {};
    for (const d of r) for (const [t, v] of Object.entries(d.checks.lock_wait_log_by_object ?? {})) kinds[t] = (kinds[t] ?? 0) + v;
    const sum = Object.values(kinds).reduce((a, b2) => a + b2, 0);
    direct += `${row([k, fmt(cnt, 0), n ? fmt(cnt / n, 1) : "", n ? fmt(tot / n, 1) : fmt(tot, 1), fmt(med(r.map((d) => d.checks.lock_wait_log_p50_ms))), fmt(med(r.map((d) => d.checks.lock_wait_log_max_ms))), sum ? Object.entries(kinds).map(([t, v]) => `${t} ${Math.round((v / sum) * 100)}%`).join(", ") : "", est])}\n`;
  }
  direct += `\n- 요청당 대기 합은 라운드의 대기 시간 총합을 요청 수로 나눈 값이다. 아래 "구간 시간 차로 추정"과 같은 자릿수면 두 방법이 서로 맞는 것이다.\n- 건수가 요청 수보다 많은 것은 한 요청이 여러 번 기다리기 때문으로 보인다(\`tuple\` 락으로 줄을 서고 \`transaction\` 락으로 앞사람의 커밋을 기다리는 두 종류가 모두 잡힌다). 이 해석은 로그의 락 종류 비율에서 추정한 것이고 요청별로 맞춰 보지는 않았다. 또한 임계값 미만의 짧은 대기는 빠져서 합이 추정보다 작을 수 있다.`;
  if (!Object.keys(byLock).length) direct += note("락 로그 실행을 하지 않아 비어 있다");

  const others = keys.filter((k) => k !== "t1");
  const canEstimate = hasDiag && diagByKey.t1;
  let est = `### ${n2}-2. 구간 시간 차로 추정 (진단 실행)\n\nN스레드 구간 시간에서 1스레드 구간 시간(p50)을 뺀 값(ms). 1스레드는 경합이 없어 대기가 0이라고 보는 추정이다.\n\n`;
  if (canEstimate) {
    for (const p0 of lockPaths) {
      const rows = STAGES.filter(([t]) => segNames(p0).has(t) && !t.startsWith("("));
      const one = (k, t) => segP50(k, p0, t);
      est += `${header(["단계", "구간(테이블)", ...others.map(label)], [0, 0, ...others.map(() => "r")])}\n`;
      for (const [t, lab] of rows) est += `${row([lab, short(t), ...others.map((k) => (diagByKey[k]?.[p0] && one("t1", t) != null && one(k, t) != null ? fmt(Math.max(0, one(k, t) - one("t1", t))) : ""))])}\n`;
      const tx = (k) => med((diagByKey[k]?.[p0] ?? []).map((g) => g.tx_ms.p50));
      est += `${row(["**트랜잭션 전체**", "", ...others.map((k) => (diagByKey[k]?.[p0] && tx("t1") != null && tx(k) != null ? `**${fmt(Math.max(0, tx(k) - tx("t1")))}**` : ""))])}\n\n`;
    }
  } else {
    est += `${header(["단계", "구간(테이블)", ...others.map(label)], [0, 0, ...others.map(() => "r")])}\n${row(["", "", ...blanks(others.length)])}\n`;
    est += note(hasDiag ? "1스레드 조건이 없어 비어 있다(-PperfThreads 에 1 을 넣어 진단 실행)" : "진단 실행을 하지 않아 비어 있다");
  }
  add("락 대기 시간", `${direct}\n\n${est.trim()}`);
}

// 3. 커넥션 풀 대기 시간
{
  let md = `\`DataSource.getConnection\` 이 걸린 시간(풀 대기 + 새 연결 생성). 풀 크기 ${poolSize}\n\n${header(["조건", "연결 획득 p50 (ms)", "연결 획득 최대 (ms)", "획득 횟수(라운드 합)"], [0, "r", "r", "r"])}\n`;
  for (const k of keys) {
    const a = acquireByKey[k];
    md += `${row(a ? [k, fmt(med(a.map((x) => x.p50)), 2), fmt(Math.max(...a.map((x) => x.max))), a.map((x) => x.n).reduce((x, y) => x + y, 0)] : [k, "", "", ""])}\n`;
  }
  md += `\n풀 대기 **스레드 수**는 1번 표의 "풀 대기 최대" 열에 있다.`;
  if (!Object.keys(acquireByKey).length) md += note("진단 실행을 하지 않아 비어 있다");
  add("커넥션 풀 대기 시간 (연결 획득, 진단 실행)", md);
}

// 4. 구간별 시간 · 트랜잭션 길이 · 쿼리 수 · 락 순서
{
  let md = "";
  if (lockPaths.length) {
    for (const p0 of lockPaths) {
      const rows = STAGES.filter(([t]) => segNames(p0).has(t));
      const unknown = [...segNames(p0)].filter((t) => !STAGES.some(([k]) => k === t));
      md += `락 순서: \`${p0.split(" > ").map(short).join(" → ")}\`\n\n구간별 시간 (ms, p50, 락 대기 포함)\n\n${header(["단계", "구간(테이블)", ...keys.map(label)], [0, 0, ...keys.map(() => "r")])}\n`;
      for (const [t, lab] of rows) md += `${row([lab, t.startsWith("(") ? "" : short(t), ...keys.map((k) => cell(k, p0, (g) => g.segment_ms[t]?.p50))])}\n`;
      for (const t of unknown) md += `${row(["", short(t), ...keys.map((k) => cell(k, p0, (g) => g.segment_ms[t]?.p50))])}\n`;
      md += `${row(["**트랜잭션 전체**", "", ...keys.map((k) => (cell(k, p0, (g) => g.tx_ms.p50) ? `**${cell(k, p0, (g) => g.tx_ms.p50)}**` : ""))])}\n`;
      md += `${row(["요청당 쿼리 수", "", ...keys.map((k) => cell(k, p0, (g) => g.stmt_per_req.p50, 0))])}\n\n`;
    }
    if (diagKeys.some((k) => diagByKey[k]?.["(락 없음)"])) md += `락 없는 트랜잭션(읽기·INSERT 등 짧은 것)도 따로 기록된다. 전체 시간은 ${diagKeys.map((k) => `${label(k)} ${cell(k, "(락 없음)", (g) => g.tx_ms.p50)}ms`).join(", ")}(p50)다.`;
  } else if (diagKeys.some((k) => diagByKey[k]?.["(락 없음)"])) {
    const p0 = "(락 없음)";
    const names = [...new Set(diagKeys.flatMap((k) => (diagByKey[k]?.[p0] ?? []).flatMap((g) => Object.keys(g.segment_ms ?? {}))))].filter((t) => !t.startsWith("("));
    md += `락 순서: (락 없음) — 행을 잠그는 문장이 없는 짧은 트랜잭션만 기록되었다.\n\n구간별 시간 (ms, p50)\n\n${header(["구간(테이블)", ...keys.map(label)], [0, ...keys.map(() => "r")])}\n`;
    for (const t of names) md += `${row([short(t), ...keys.map((k) => cell(k, p0, (g) => g.segment_ms[t]?.p50))])}\n`;
    md += `${row(["**트랜잭션 전체**", ...keys.map((k) => (cell(k, p0, (g) => g.tx_ms.p50) ? `**${cell(k, p0, (g) => g.tx_ms.p50)}**` : ""))])}\n`;
    md += `${row(["요청당 쿼리 수", ...keys.map((k) => cell(k, p0, (g) => g.stmt_per_req.p50, 0))])}`;
  } else {
    md += `락 순서: \n\n구간별 시간 (ms, p50, 락 대기 포함)\n\n${header(["단계", "구간(테이블)", ...keys.map(label)], [0, 0, ...keys.map(() => "r")])}\n${row(["", "", ...blanks(keys.length)])}\n${row(["**트랜잭션 전체**", "", ...blanks(keys.length)])}\n${row(["요청당 쿼리 수", "", ...blanks(keys.length)])}`;
    md += note("진단 실행을 하지 않아 비어 있다");
  }
  add("구간별 소요 시간 · 트랜잭션 길이 · 요청당 쿼리 수 · 경로별 락 순서 (진단 실행)", md);
}

// 5. 락 보유 시간
{
  let md = "";
  if (lockPaths.length) {
    for (const p0 of lockPaths) {
      const order = p0.split(" > ");
      md += `${lockPaths.length > 1 ? `락 순서 \`${order.map(short).join(" → ")}\`\n\n` : ""}락 보유 시간 (ms, p50) — 그 테이블을 처음 잠근 문장이 끝난 시각부터 커밋 끝까지\n\n${header(["순서", "락(테이블)", ...keys.map(label)], ["r", 0, ...keys.map(() => "r")])}\n`;
      order.forEach((t, i) => { md += `${row([i + 1, short(t), ...keys.map((k) => cell(k, p0, (g) => g.lock_hold_ms[t]?.p50))])}\n`; });
      md += "\n";
    }
  } else {
    md += `락 보유 시간 (ms, p50) — 그 테이블을 처음 잠근 문장이 끝난 시각부터 커밋 끝까지\n\n${header(["순서", "락(테이블)", ...keys.map(label)], ["r", 0, ...keys.map(() => "r")])}\n${row(["", "", ...blanks(keys.length)])}`;
    md += note("진단 실행을 하지 않아 비어 있다");
  }
  add("락 보유 시간 (진단 실행)", md);
}

// 6. 잠그는 행 수
{
  const parent = path.dirname(dirOf(scenario));
  const prefix = scenario.split("-").slice(0, -1).join("-");
  const dirs = [opt.rows, `${scenario}-locked-rows`, `${prefix}-locked-rows`].filter(Boolean).map((n) => path.join(parent, n));
  const rowsDir = dirs.find((d) => fs.existsSync(d) && fs.readdirSync(d).some((f) => f.endsWith("-rows.json")));
  let md = "";
  if (rowsDir) {
    const fl = fs.readdirSync(rowsDir).filter((f) => f.endsWith("-rows.json")).sort();
    const d = readJson(path.join(rowsDir, fl[fl.length - 1]));
    const txs = d.transactions ?? [{ lockOrder: null, lockedRows: d.lockedRows }];
    for (const tx of txs) {
      if (tx.lockOrder) md += `락 순서: \`${tx.lockOrder.split(" > ").map(short).join(" → ")}\`\n\n`;
      md += `${header(["테이블", "잠근 행 수"], [0, "r"])}\n${Object.entries(tx.lockedRows).map(([t, c]) => row([short(t), c])).join("\n")}\n\n`;
    }
    const hasLimit = txs.some((tx) => Object.keys(tx.lockedRows).includes("cashback_monthly_limit"));
    md += `${d.note}.${hasLimit ? " 월 한도 행은 이미 있는 지갑 기준이다(처음이면 행을 새로 만든다)." : ""} 도구: ${d.tool}(커밋 직전에 같은 연결로 읽음).`;
  } else {
    md += `${header(["테이블", "잠근 행 수"], [0, "r"])}\n${row(["", ""])}`;
    md += note("잠그는 행 수를 재지 않아 비어 있다(진단 실행에서 PerfObserver.recordLockedRows 로 잰다)");
  }
  add("잠그는 행 수", md);
}

// 7. 기대 한계 처리량
{
  let md = `병목 락은 가장 건수가 많은 락 경로에서 문장 시간(락 대기 포함)이 가장 큰 락 테이블이다. 모든 요청이 그 테이블의 **같은 행**을 쓸 때만 기대 한계로 읽는다.\n\n${header(["조건", "병목 락(테이블)", "락 보유 p50", "기대 한계(건/초) = 1 ÷ 보유", "측정 처리량(건/초)"], [0, 0, "r", "r", "r"])}\n`;
  for (const k of keys) {
    const b = bottleneck(k);
    const meas = med((measured[k] ?? []).map((d) => d.checks.throughput_rps));
    md += `${row([k, b ? short(b.table) : "", b ? ms(b.hold, 2) : "", b ? fmt(1000 / b.hold, 0) : "", fmt(meas, 0)])}\n`;
  }
  md += `\n진단 실행은 문장 계측 때문에 느려지므로 지연·처리량은 쓰지 않고, 락 보유 시간만 쓴다.`;
  if (!hasDiag) md += note("진단 실행을 하지 않아 병목 락과 기대 한계가 비어 있다");
  else if (!keys.some((k) => bottleneck(k))) md += note("경합이 있는 조건(2스레드 이상)의 진단 자료가 없어 비어 있다");
  add("기대 한계 처리량 대 측정 처리량", md);
}

// 8. 다른 시나리오와 락 보유 시간 비교(--compare 를 준 경우만)
if (opt.compare) {
  const cp = proxyFiles(opt.compare);
  const crun = opt["compare-run"] ?? (cp.length ? cp[cp.length - 1].run : null);
  const other = {};
  for (const p of cp.filter((p) => p.run === crun)) for (const [p0, g] of Object.entries(p.d.paths ?? {})) if (!isFree(p0)) ((other[p.key] ??= {})[p0] ??= []).push(g);
  const holdOf = (store, k, t) => med(Object.values(store[k] ?? {}).flat().map((g) => g.lock_hold_ms?.[t]?.p50));
  const mine = {};
  for (const k of diagKeys) for (const p0 of lockPaths) if (diagByKey[k][p0]) (mine[k] ??= {})[p0] = diagByKey[k][p0];
  const tables = [...new Set(lockPaths.flatMap((p0) => p0.split(" > ")))];
  const ks = keys.filter((k) => other[k] || mine[k]);
  let md = `락 보유 시간 p50 (ms): ${scenario} 대 ${opt.compare}. 같은 조건·같은 테이블끼리 나란히 놓았다.\n\n${header(["락(테이블)", ...ks.map((k) => `${label(k)} (${scenario})`), ...ks.map((k) => `${label(k)} (${opt.compare})`)], [0, ...ks.concat(ks).map(() => "r")])}\n`;
  for (const t of tables) md += `${row([short(t), ...ks.map((k) => fmt(holdOf(mine, k, t))), ...ks.map((k) => fmt(holdOf(other, k, t)))])}\n`;
  add(`${opt.compare} 와 비교`, md);
}

// 9. 읽는 법
add(
  "읽는 법",
  [
    "- **빈칸은 측정하지 않았거나 측정할 수 없는 값**이다. 해당 실행(진단 `-PperfProxy=true`, 락 로그 `-PperfLockLog=true`)을 하지 않았거나, 1스레드 기준이 없거나, 그 시나리오에 없는 지표다. 0 과 다르다.",
    "- 구간은 문장이 건드린 **테이블**로 나눈다. JPA 가 SQL 을 flush·커밋 시점에 보내서 메서드 경계로는 나눌 수 없다. 단계 열은 계획서 ⑤ 단계와의 대응이다.",
    "- 구간 시간은 그 테이블 문장의 소요 시간 합이라 **락 대기를 포함**한다. 다른 구간보다 크게 튀는 구간이 줄을 서는 곳이다.",
    "- 락 보유가 앞 락일수록 길다. 앞 락은 뒤 락을 기다리는 동안도 쥐고 있기 때문이다.",
    "- 진단 실행(문장 계측)과 락 로그 실행의 값은 지연·처리량으로 쓰지 않는다. 지연·처리량은 1번 표(측정 실행)만 쓴다.",
  ].join("\n"),
);

// ---------- 쓰기 ----------
let md = `${commitLine(measured, runs)}\n\n`;
sections.forEach((s, i) => {
  md += `## ${i + 1}. ${s.title}\n\n${s.body}\n\n`;
});
const graphs = [];
const out = path.join(outDir, scDir(positional[0]));
fs.mkdirSync(out, { recursive: true });
if (keys.every((k) => num(k) != null)) {
  const xs = keys.map(num);
  const wl = opt.with ? harness(opt.with) : null;
  const withBy = wl ? groupBy(wl, "measure", latestRun(wl, "measure")) : null;
  const series = (fn) => {
    const s = [{ name: scenario, values: seriesOf(measured, keys, fn) }];
    if (withBy) s.push({ name: opt.with, values: seriesOf(withBy, keys, fn) });
    return s;
  };
  fs.writeFileSync(path.join(out, "threads-p50.svg"), lineChart("스레드 수별 응답 시간 p50 (라운드 중앙값)", "p50 (ms)", series((d) => d.latencyMs.p50), xs));
  graphs.push("[threads-p50.svg](threads-p50.svg)");
  if (keys.some((k) => measured[k].some((d) => d.checks.throughput_rps != null))) {
    fs.writeFileSync(path.join(out, "threads-throughput.svg"), lineChart("스레드 수별 처리량 (라운드 중앙값)", "건/초", series((d) => d.checks.throughput_rps), xs));
    graphs.push("[threads-throughput.svg](threads-throughput.svg)");
  }
}
if (graphs.length) md += `그래프: ${graphs.join(", ")}${opt.with ? ` (${opt.with} 포함)` : ""}\n`;
fs.writeFileSync(path.join(out, "summary.md"), md.replace(/\n{3,}/g, "\n\n").replace(/\s+$/, "\n"));
console.log("저장:", path.join(out, "summary.md"));
