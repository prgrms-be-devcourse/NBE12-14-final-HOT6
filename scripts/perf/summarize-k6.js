#!/usr/bin/env node
// k6 측정 결과(docs/perf/data/<도메인>/<run>/measure|limit)를 사람이 읽는 요약으로 만든다. 외부 패키지 없이 Node 만 쓴다.
//
//   node scripts/perf/summarize-k6.js <run 또는 도메인/run> [--data <폴더>] [--out <폴더>]
//   예) node scripts/perf/summarize-k6.js cashback/C1/C1-payment-cashback
//
// 결과: docs/perf/result/<도메인>/<run>/summary.md
// 하네스 결과(summarize.js)와 같은 규칙을 쓴다: 측정하지 않았거나 잴 수 없는 값은 빈칸으로 두고 이유를 한 줄 적는다.
const fs = require("fs");
const path = require("path");

const args = process.argv.slice(2);
const opt = {};
const positional = [];
for (let i = 0; i < args.length; i++) {
  if (args[i].startsWith("--")) opt[args[i].slice(2)] = args[++i];
  else positional.push(args[i]);
}
if (!positional[0]) {
  console.error("사용: node scripts/perf/summarize-k6.js <run 또는 도메인/run> [--data 폴더] [--out 폴더]");
  process.exit(1);
}
const root = path.join(__dirname, "..", "..");
const dataDir = path.resolve(root, opt.data ?? "docs/perf/data");
const outDir = path.resolve(root, opt.out ?? "docs/perf/result");

// run 폴더를 찾는다. 이름만 줘도 data/<이름>, data/<도메인>/<이름>, data/<도메인>/<묶음>/<이름> 순으로 찾는다.
function runDir(name) {
  const subdirs = (rel) => {
    const p = path.join(dataDir, rel);
    return fs.existsSync(p) ? fs.readdirSync(p, { withFileTypes: true }).filter((e) => e.isDirectory()).map((e) => path.posix.join(rel, e.name)) : [];
  };
  const candidates = [name, ...subdirs("").map((d) => path.posix.join(d, name)), ...subdirs("").flatMap(subdirs).map((d) => path.posix.join(d, name))];
  return candidates.find((c) => fs.existsSync(path.join(dataDir, c, "measure")) || fs.existsSync(path.join(dataDir, c, "limit"))) ?? candidates.find((c) => fs.existsSync(path.join(dataDir, c))) ?? name;
}
const rel = runDir(positional[0]);
const base = path.join(dataDir, rel);

const readAll = (kind) => {
  const dir = path.join(base, kind);
  if (!fs.existsSync(dir)) return [];
  return fs.readdirSync(dir).filter((f) => f.endsWith(".json")).sort().map((f) => JSON.parse(fs.readFileSync(path.join(dir, f), "utf8")));
};
const measure = readAll("measure");
const limit = readAll("limit");
if (!measure.length && !limit.length) {
  console.error(`결과가 없다: ${base}`);
  process.exit(1);
}

const isNum = (x) => typeof x === "number" && !Number.isNaN(x);
const nums = (a) => a.filter(isNum).sort((x, y) => x - y);
const med = (a) => {
  const v = nums(a);
  return v.length ? v[Math.floor((v.length - 1) / 2)] : null;
};
const fmt = (x, d = 1) => (x == null ? "" : Number(x).toFixed(d).replace(/\.0+$/, "").replace(/(\.\d*[1-9])0+$/, "$1"));
// 중앙값 [최소~최대]. 숫자가 하나도 없으면(표본 부족 등) 빈칸이다.
const mr = (a, unit = "", d = 1) => {
  const v = nums(a);
  return v.length ? `${fmt(med(v), d)}${unit}${v.length > 1 && v[0] !== v[v.length - 1] ? ` [${fmt(v[0], d)}~${fmt(v[v.length - 1], d)}]` : ""}` : "";
};
const row = (cells) => `| ${cells.join(" | ")} |`;
const table = (cols, rows) => [row(cols), row(cols.map(() => "---")), ...rows.map(row)].join("\n");

const sections = [];
const add = (title, body) => sections.push(`## ${sections.length + 1}. ${title}\n\n${body.trim()}`);
const note = (t) => `\n\n*${t}*`;

const first = (measure[0] ?? limit[0]);
const env = first.environment ?? {};
const head = [
  `기준 커밋: ${env.commit ?? ""}`,
  `실행 환경: PostgreSQL ${env.postgresVersion ?? ""}, 풀 ${env.poolSize ?? ""}, CPU ${env.cpus ?? ""}코어 (k6 는 이 PC 에서 백엔드·DB 와 함께 실행)`,
  `실행 횟수: 본 측정 ${measure.length}회, 한계 TPS ${limit.length}회 (같은 조건끼리 묶어 중앙값 [최소~최대])`,
].join("\n\n");
add("측정 조건", `${first.description}\n\n${head}${note("환경 값이 \"미기록\"이면 run.sh 를 거치지 않고 실행한 것이다. 숫자 열에서는 빈칸으로 둔다.")}`);

// 같은 조건(label 에서 회차를 뺀 것)끼리만 묶는다. 조건이 다른 실행(smoke 와 full 등)을 한 표에 섞지 않는다.
const byLabel = (list) => {
  const by = {};
  for (const d of list) (by[String(d.label).replace(/-r\d+$/, "")] ??= []).push(d);
  return by;
};

// 2. 응답 시간·처리량
const measureGroups = byLabel(measure);
if (measure.length) {
  const body = Object.entries(measureGroups)
    .map(([lab, list]) => {
      const apis = Object.keys(list[0].groups ?? {});
      const rows = apis.map((api) => {
        const g = list.map((d) => d.groups[api]);
        return [
          api,
          fmt(med(g.map((x) => x.latencyMs?.n))),
          fmt(med(g.map((x) => x.counts.COMPLETED))),
          fmt(med(g.map((x) => x.counts.BUSINESS_FAIL))),
          fmt(med(g.map((x) => x.counts.SYSTEM_FAIL))),
          mr(g.map((x) => x.latencyMs?.p50), "ms"),
          mr(g.map((x) => x.latencyMs?.p95), "ms"),
          mr(g.map((x) => x.latencyMs?.p99), "ms"),
          mr(g.map((x) => x.latencyMs?.max), "ms"),
          mr(g.map((x) => x.throughputRps), "", 1),
        ];
      });
      return `**${lab}** (${list.length}회)

` + table(["API", "표본", "완료", "업무 실패", "시스템 실패", "p50", "p95", "p99", "최대", "처리량(건/초)"], rows);
    })
    .join("\n\n");
  const blank = measure.some((d) => Object.values(d.groups).some((g) => ["p95", "p99"].some((k) => !isNum(g.latencyMs?.[k]))));
  add("응답 시간과 지속 처리량 (본 측정)", body + (blank ? note("p95·p99 가 빈칸이면 표본이 모자라 측정하지 않은 것이다(p95 200건, p99 1,000건 미만).") : ""));
}

// 3. 한계 TPS
if (limit.length) {
  const body = Object.entries(byLabel(limit))
    .map(([lab, list]) => {
      const steps = list[0].steps ?? [];
      const rows = steps.map((s, i) => {
        const at = list.map((d) => d.steps?.[i]).filter(Boolean);
        const pass = at.filter((x) => x.passed).length;
        const pay = Object.keys(s.apis).pop();
        return [
          s.targetRps,
          mr(at.map((x) => x.achievedRps)),
          mr(at.map((x) => ((x.apis[pay].counts.COMPLETED + x.apis[pay].counts.BUSINESS_FAIL + x.apis[pay].counts.SYSTEM_FAIL) / x.plannedRequests) * 100), "", 1),
          mr(at.map((x) => x.apis[pay].latencyMs.p99), "ms"),
          mr(at.map((x) => x.apis[pay].latencyMs.max), "ms"),
          `${pass}/${at.length}회 통과`,
        ];
      });
      const numeric = list.map((d) => d.limit?.limitTps).filter(isNum);
      const verdict = numeric.length
        ? `한계 TPS: **${mr(numeric, "", 0)}**/s (회차별 ${list.map((d) => d.limit?.limitTps ?? d.limit?.status).join(", ")})`
        : `한계 TPS: 구하지 못함 — ${[...new Set(list.map((d) => d.limit?.note ?? d.limit?.status))].join(" / ")}`;
      return `**${lab}** (${list.length}회)

${verdict}. 판정 기준: 단계별 p99 3초 이하, 시스템 실패 0건, 계획 도착 건수의 95% 이상 시작.

` +
        table(["목표 도착률", "완료 처리량(건/초)", "도착 대비 시작(%)", "pay p99", "pay 최대", "판정"], rows);
    })
    .join("\n\n");
  add("한계 TPS", body + note("pay p99 가 빈칸이면 그 단계의 표본이 1,000건 미만이라 p99 를 측정하지 않은 것이다(판정은 최대값 기준). 업무 실패가 있으면 그 회차는 무효다."));
}

// 4. 적립 여부
{
  const all = [...measure, ...limit].filter((d) => d.checks?.cashbackEarned);
  const cells = (label, list) =>
    list.length
      ? [label, mr(list.map((d) => d.checks.cashbackEarned.earned), "", 0), mr(list.map((d) => d.checks.cashbackEarned.notEarned), "", 0), mr(list.map((d) => d.checks.cashbackEarned.earnedRatePct), "%", 1)]
      : [label, "", "", ""];
  add(
    "결제가 적립을 탔는지",
    table(["실행", "적립한 결제", "적립 없는 결제", "적립 비율"], [cells("본 측정", measure.filter((d) => d.checks?.cashbackEarned)), cells("한계 TPS", limit.filter((d) => d.checks?.cashbackEarned))]) +
      note(all.length ? "적립 비율이 100%가 아니면 예산 소진·한도 초과·적립 대상 아님이 섞인 측정이다. 예산 행을 거친 결과로만 읽는다." : "이 결과는 적립 여부를 기록하지 않은 시나리오다(적립을 타지 않았을 수 있다).")
  );
}

// 5. 재지 않은 항목
add(
  "측정하지 않은 항목",
  table(
    ["지표", "값", "이유"],
    ["락 대기 시간·비율", "커넥션 풀 대기", "데드락 횟수", "구간별 시간·락 보유·락 순서·요청당 쿼리 수", "잠그는 행 수", "정확성(불변 조건)"].map((m) => [
      m,
      "",
      m === "정확성(불변 조건)" ? "k6 는 재지 않음. 실행 뒤 사후 SQL 과 대사로 확인" : "k6 는 재지 않음. 같은 조건의 하네스 진단 실행(-PperfProxy, -PperfLockLog)으로 잰다",
    ])
  )
);

const out = path.join(outDir, rel, "summary.md");
fs.mkdirSync(path.dirname(out), { recursive: true });
fs.writeFileSync(out, `# ${path.basename(rel)} 측정 요약 (k6)\n\n${sections.join("\n\n")}\n`);
console.log(`저장: ${path.relative(root, out)}`);
