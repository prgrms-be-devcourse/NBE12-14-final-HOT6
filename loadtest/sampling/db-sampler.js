#!/usr/bin/env node
/**
 * DB 쪽 표집기: 락 대기 비율과 데드락 횟수를 잰다. 부하를 만들지는 않으므로 하네스·k6 를 돌리는 같은 시각에 함께 실행한다.
 *
 * 사용 (측정 전용 DB 에서만):
 *   node loadtest/sampling/db-sampler.js --run 20261202-01 --db devpay_load --out docs/perf/data/<시나리오>/db-<run>.json
 *   (Ctrl+C 로 끝내거나 --duration <초> 로 자동 종료)
 *
 * 재는 것
 *   lock_wait_ratio_pct  표집한 활성 세션 중 wait_event_type = 'Lock' 인 세션의 비율(세션 단위)
 *   lock_wait_sample_pct 활성 세션이 있던 표집 중 락 대기가 하나라도 있던 표집의 비율
 *   top_blockers         막은 쪽 쿼리와 기다린 쪽 쿼리 쌍의 빈도 상위 3개(어느 행인지는 pg_locks 로 따로 본다)
 *   deadlocks            시작·끝의 pg_stat_database.deadlocks 와 차이
 *
 * 한계: 표집이라 표집 간격(기본 200ms)보다 짧은 대기는 놓칠 수 있다. 앱의 락 대기와 실행을 구분하는 도구가 아니라 DB 가 본 대기다.
 * 개발 DB(devpay)에는 쓰지 않는다. 측정 전용 DB 이름을 직접 넘긴다.
 */
const { spawn, execFileSync } = require("node:child_process");
const fs = require("node:fs");
const path = require("node:path");

function parseArgs(argv) {
  const opts = { container: "devpay-db", user: "devpay", db: null, interval: 200, duration: null, run: null, out: null };
  for (let i = 0; i < argv.length; i += 2) {
    const key = argv[i].replace(/^--/, "");
    if (!(key in opts)) fail(`알 수 없는 옵션: ${argv[i]}`);
    opts[key] = argv[i + 1];
  }
  opts.interval = Number(opts.interval);
  opts.duration = opts.duration == null ? null : Number(opts.duration);
  if (!opts.db) fail("--db 를 넘겨야 합니다(측정 전용 DB 이름)");
  if (opts.db === "devpay") fail("개발 DB(devpay)에는 쓰지 않습니다. 측정 전용 DB 를 지정하세요");
  if (!/^[A-Za-z0-9_]+$/.test(opts.db)) fail("--db 는 영문·숫자·밑줄만 허용합니다");
  if (!(opts.interval >= 50)) fail("--interval 은 50ms 이상이어야 합니다");
  return opts;
}

function fail(message) {
  console.error(message);
  process.exit(2);
}

function psqlArgs(opts) {
  return ["exec", "-i", opts.container, "psql", "-U", opts.user, "-d", opts.db, "-X", "-q", "-At", "-F", "|"];
}

function deadlockCount(opts) {
  const sql = `select deadlocks from pg_stat_database where datname = '${opts.db}'`;
  const out = execFileSync("docker", [...psqlArgs(opts), "-c", sql], { encoding: "utf8" }).trim();
  const n = Number(out);
  if (Number.isNaN(n)) fail(`deadlocks 를 읽지 못했습니다: ${out}`);
  return n;
}

// 한 표집 = 한 줄: 활성 세션 수 | 락 대기 세션 수 | 트랜잭션 중 유휴 세션 수 | 대기 상세(JSON)
const SAMPLE_SQL = `select
  count(*) filter (where state = 'active'),
  count(*) filter (where state = 'active' and wait_event_type = 'Lock'),
  count(*) filter (where state = 'idle in transaction'),
  coalesce((select json_agg(json_build_object(
      'waiting', left(regexp_replace(w.query, '\\s+', ' ', 'g'), 100),
      'blocker', (select left(regexp_replace(b.query, '\\s+', ' ', 'g'), 100)
                    from pg_stat_activity b where b.pid = (pg_blocking_pids(w.pid))[1])))
     from pg_stat_activity w
     where w.datname = current_database() and w.wait_event_type = 'Lock' and w.pid <> pg_backend_pid()), '[]')
from pg_stat_activity
where datname = current_database() and backend_type = 'client backend' and pid <> pg_backend_pid();`.replace(/\n\s*/g, " ");

function main() {
  const opts = parseArgs(process.argv.slice(2));
  const startedAt = new Date();
  const deadlocksBefore = deadlockCount(opts);

  const psql = spawn("docker", psqlArgs(opts), { stdio: ["pipe", "pipe", "inherit"] });
  const samples = [];
  const pairs = new Map();
  let buffer = "";
  let stopping = false;

  psql.stdout.on("data", (chunk) => {
    buffer += chunk;
    let nl;
    while ((nl = buffer.indexOf("\n")) >= 0) {
      const line = buffer.slice(0, nl).trim();
      buffer = buffer.slice(nl + 1);
      if (line) record(line);
    }
  });

  function record(line) {
    const parts = [];
    let rest = line;
    for (let i = 0; i < 3; i++) {
      const idx = rest.indexOf("|");
      parts.push(rest.slice(0, idx));
      rest = rest.slice(idx + 1);
    }
    const [active, lockWaiting, idleTx] = parts.map(Number);
    let waiters = [];
    try {
      waiters = JSON.parse(rest);
    } catch (e) {
      // 상세를 못 읽어도 개수 표집은 유지한다
    }
    samples.push({ active, lockWaiting, idleTx });
    for (const w of waiters) {
      const key = `${w.blocker ?? "(알 수 없음)"} ⟵ ${w.waiting}`;
      pairs.set(key, (pairs.get(key) ?? 0) + 1);
    }
  }

  const timer = setInterval(() => {
    if (!stopping) psql.stdin.write(SAMPLE_SQL + "\n");
  }, opts.interval);

  function finish() {
    if (stopping) return;
    stopping = true;
    clearInterval(timer);
    psql.stdin.end();
  }

  psql.on("close", () => {
    const deadlocksAfter = deadlockCount(opts);
    const endedAt = new Date();
    const activeTotal = samples.reduce((s, x) => s + x.active, 0);
    const waitTotal = samples.reduce((s, x) => s + x.lockWaiting, 0);
    const activeSamples = samples.filter((x) => x.active > 0);
    const waitSamples = activeSamples.filter((x) => x.lockWaiting > 0);
    const pct = (a, b) => (b === 0 ? null : Math.round((a / b) * 10000) / 100);
    const result = {
      run: opts.run,
      db: opts.db,
      startedAt: startedAt.toISOString(),
      endedAt: endedAt.toISOString(),
      intervalMs: opts.interval,
      samples: samples.length,
      activeSamples: activeSamples.length,
      active_avg: samples.length === 0 ? null : Math.round((activeTotal / samples.length) * 100) / 100,
      lock_wait_ratio_pct: pct(waitTotal, activeTotal),
      lock_wait_sample_pct: pct(waitSamples.length, activeSamples.length),
      idle_in_transaction_max: samples.reduce((m, x) => Math.max(m, x.idleTx), 0),
      top_blockers: [...pairs.entries()]
        .sort((a, b) => b[1] - a[1])
        .slice(0, 3)
        .map(([pair, count]) => ({ pair, count })),
      deadlocks: { before: deadlocksBefore, after: deadlocksAfter, delta: deadlocksAfter - deadlocksBefore },
    };
    const json = JSON.stringify(result, null, 2);
    if (opts.out) {
      fs.mkdirSync(path.dirname(opts.out), { recursive: true });
      fs.writeFileSync(opts.out, json + "\n");
      console.error(`저장: ${opts.out}`);
    }
    console.log(json);
  });

  process.on("SIGINT", finish);
  process.on("SIGTERM", finish);
  if (opts.duration != null) setTimeout(finish, opts.duration * 1000);
}

main();
