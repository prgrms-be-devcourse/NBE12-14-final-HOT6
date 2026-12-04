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

// 도착률 고정 실행: 목표 건수 중 시작하지 못하고 버려진 건수(dropped_iterations)로 목표 달성 여부를 본다.
function loadSummary(data, load) {
  if (!load) {
    return null;
  }
  const dropped = counterValue(data, 'dropped_iterations');
  const started = counterValue(data, 'iterations');
  return { ...load, startedIterations: started, droppedIterations: dropped, targetMet: dropped === 0 };
}

function render(label, run, file, groups, wallMs, load, passed) {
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
  if (load) {
    lines.push(
      `  도착률 ${load.targetRps}/s x ${load.durationSec}초: 목표 ${load.plannedRequests}건, 시작 ${load.startedIterations}건, 시작하지 못한 요청 ${load.droppedIterations}건 (${load.targetMet ? '목표 달성' : '목표 미달'})`
    );
  }
  lines.push(`  합격 판정: ${passed ? '합격' : '불합격'}`, `  저장: ${file}\n`);
  return lines.join('\n');
}

// 하네스(PerfReport)와 같은 최상위 항목을 쓴다. 최상위 counts, latencyMs는 마지막 API(결제) 값이다.
// verdict(합격 판정)와 load(도착률 고정 실행의 목표 달성)는 k6에서 더한 항목이다.
export function buildSummary(data, { run, description, focus, label, conditions, load, apis, outDir }) {
  const wallMs = round2((data.state && data.state.testRunDurationMs) || 0);
  const durationSec = wallMs / 1000;
  const groups = {};
  apis.forEach((api) => {
    groups[api] = groupSummary(data, api, durationSec);
  });
  const totalSamples = apis.reduce((sum, api) => sum + groups[api].latencyMs.n, 0);
  if (totalSamples === 0) {
    return {
      stdout: `\n[${run}] ${label}: 요청이 한 건도 실행되지 않았습니다(setup 실패 등). 결과 파일을 저장하지 않습니다.\n`,
    };
  }
  const main = groups[apis[apis.length - 1]];
  const loadInfo = loadSummary(data, load);
  const passed =
    apis.every((api) => groups[api].verdict.latencyOk && groups[api].verdict.systemFailOk) &&
    (loadInfo ? loadInfo.targetMet : true);
  const report = {
    scenario: run,
    label,
    description: description || '미기재',
    focus: focus || '미기재',
    environment: environmentInfo(),
    conditions,
    wallMs,
    counts: main.counts,
    latencyMs: main.latencyMs,
    groups,
    ...(loadInfo ? { load: loadInfo } : {}),
    verdict: { passed },
    checks: { invariantsOk: INVARIANTS_NOTE },
  };
  const file = `${outDir}/${timestamp(new Date())}-${label}.json`;
  return {
    [file]: JSON.stringify(report, null, 2),
    stdout: render(label, run, file, groups, wallMs, loadInfo, passed),
  };
}
