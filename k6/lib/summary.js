import { counterValue, countsBlock, environmentInfo, latencyBlock, round2, timestamp } from './report.js';
import { LIMITS } from './thresholds.js';

const INVARIANTS_NOTE = '측정하지 않음 (k6는 실행 뒤 사후 SQL과 대사로 점검)';

function groupSummary(data, api, durationSec) {
  const completed = counterValue(data, `${api}_completed`);
  const businessFail = counterValue(data, `${api}_business_fail`);
  const systemFail = counterValue(data, `${api}_system_fail`);
  const samples = completed + businessFail + systemFail;
  const latency = latencyBlock(data, api, samples);
  const basis = typeof latency.p99 === 'number' ? 'p99' : 'max';
  const judged = typeof latency.p99 === 'number' ? latency.p99 : latency.max;
  return {
    counts: countsBlock(completed, businessFail, systemFail),
    latencyMs: latency,
    throughputRps: durationSec > 0 ? round2(completed / durationSec) : null,
    systemFailRatePct: samples === 0 ? null : round2((systemFail / samples) * 100),
    businessFailRatePct: samples === 0 ? null : round2((businessFail / samples) * 100),
    verdict: {
      latencyBasis: basis,
      latencyOk: judged !== null && judged <= LIMITS.p99Ms,
      systemFailOk: systemFail === 0,
    },
  };
}

function render(label, run, file, groups, wallMs) {
  const lines = [`\n[${run}] ${label}, ${round2(wallMs / 1000)}초`];
  Object.keys(groups).forEach((api) => {
    const g = groups[api];
    const l = g.latencyMs;
    lines.push(
      `  ${api}: n=${l.n} 완료 ${g.counts.COMPLETED} / 업무 실패 ${g.counts.BUSINESS_FAIL} / 시스템 실패 ${g.counts.SYSTEM_FAIL}`,
      `    p50 ${l.p50}  p95 ${l.p95}  p99 ${l.p99}  max ${l.max} (ms)`,
      `    시스템 실패율 ${g.systemFailRatePct}%  처리량 ${g.throughputRps}/s  지연 판정(${g.verdict.latencyBasis}) ${g.verdict.latencyOk ? '통과' : '초과'}  시스템 실패 ${g.verdict.systemFailOk ? '없음' : '있음'}`
    );
  });
  lines.push(`  저장: ${file}\n`);
  return lines.join('\n');
}

// 하네스(PerfReport)와 같은 최상위 항목을 쓴다. 최상위 counts, latencyMs는 마지막 API(결제) 값이다.
export function buildSummary(
  data,
  { run, description, focus, users, iterations, amount, rounds, apis, outDir, round: roundNo }
) {
  const wallMs = round2((data.state && data.state.testRunDurationMs) || 0);
  const durationSec = wallMs / 1000;
  const groups = {};
  apis.forEach((api) => {
    groups[api] = groupSummary(data, api, durationSec);
  });
  const main = groups[apis[apis.length - 1]];
  const label = `u${users}x${iterations}-r${roundNo}`;
  const report = {
    scenario: run,
    label,
    description: description || '미기재',
    focus: focus || '미기재',
    environment: environmentInfo(),
    conditions: { users, iterations, amount, variant: '', round: roundNo, rounds },
    wallMs,
    counts: main.counts,
    latencyMs: main.latencyMs,
    groups,
    checks: { invariantsOk: INVARIANTS_NOTE },
  };
  const file = `${outDir}/${timestamp(new Date())}-${label}.json`;
  return {
    [file]: JSON.stringify(report, null, 2),
    stdout: render(label, run, file, groups, wallMs),
  };
}
