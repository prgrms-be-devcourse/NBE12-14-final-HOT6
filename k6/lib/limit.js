import { countsBlock, environmentInfo, round2, timestamp } from './report.js';
import { LIMITS } from './thresholds.js';

const MIN_ARRIVAL_RATIO = 0.95;
const INVARIANTS_NOTE = '측정하지 않음 (k6는 실행 뒤 사후 SQL과 대사로 점검)';

export function rampSteps({ start, increment, count }) {
  return Array.from({ length: count }, (_, i) => start + increment * i);
}

// 단계마다 1초 동안 목표 도착률로 올린 뒤 나머지 시간은 그 도착률을 유지한다.
export function rampStages(rates, stepSec) {
  const stages = [];
  rates.forEach((rate) => {
    stages.push({ target: rate, duration: '1s' });
    stages.push({ target: rate, duration: `${stepSec - 1}s` });
  });
  return stages;
}

export function stepOf(elapsedMs, stepSec, stepCount) {
  return Math.min(Math.floor(elapsedMs / (stepSec * 1000)), stepCount - 1);
}

function selector(metric, api, step) {
  return `${metric}{name:${api},step:${step}}`;
}

function counterSelector(api, kind, step) {
  return `${api}_${kind}{step:${step}}`;
}

// 단계별 하위 지표는 임계값에 등장해야 요약에 나온다. 항상 참인 조건으로 등록만 한다.
export function stepMetricRegistrations(apis, stepCount) {
  const thresholds = {};
  for (let step = 0; step < stepCount; step += 1) {
    apis.forEach((api) => {
      thresholds[selector('http_req_duration', api, step)] = ['max>=0'];
      ['completed', 'business_fail', 'system_fail'].forEach((kind) => {
        thresholds[counterSelector(api, kind, step)] = ['count>=0'];
      });
    });
  }
  return thresholds;
}

function value(data, key, stat) {
  const metric = data.metrics[key];
  if (!metric) {
    return undefined;
  }
  return (metric.values || metric)[stat];
}

function count(data, key) {
  return value(data, key, 'count') || 0;
}

function apiStep(data, api, step, plannedArrivals) {
  const completed = count(data, counterSelector(api, 'completed', step));
  const businessFail = count(data, counterSelector(api, 'business_fail', step));
  const systemFail = count(data, counterSelector(api, 'system_fail', step));
  const samples = completed + businessFail + systemFail;
  const key = selector('http_req_duration', api, step);
  const p99 = value(data, key, 'p(99)');
  const max = value(data, key, 'max');
  const useP99 = samples >= LIMITS.minSamplesP99 && p99 !== undefined;
  const judged = useP99 ? p99 : max;
  return {
    counts: countsBlock(completed, businessFail, systemFail),
    latencyMs: {
      n: samples,
      p99: useP99 ? round2(p99) : `측정하지 않음 (표본 부족, n=${samples})`,
      max: max === undefined ? null : round2(max),
    },
    latencyBasis: useP99 ? 'p99' : 'max',
    latencyOk: judged !== undefined && judged <= LIMITS.p99Ms,
    systemFailOk: systemFail === 0,
    arrivalOk: samples >= plannedArrivals * MIN_ARRIVAL_RATIO,
  };
}

// stepSec 는 모든 단계가 같으면 숫자, 단계마다 다르면 단계별 배열이다.
const secOf = (stepSec, step) => (Array.isArray(stepSec) ? stepSec[step] : stepSec);

// shares: 요청을 여러 API로 나눠 보내는 시험에서 API별 비율(합 1). 주면 API별 계획 건수를 비율대로 잡고, 달성 처리량은 모든 API의 완료 합으로 낸다.
export function analyzeLimit(data, { apis, rates, stepSec, shares }) {
  const steps = rates.map((rate, step) => {
    const sec = secOf(stepSec, step);
    const planned = rate * sec;
    const perApi = {};
    apis.forEach((api) => {
      perApi[api] = apiStep(data, api, step, shares ? planned * shares[api] : planned);
    });
    const ok = apis.every((api) => {
      const s = perApi[api];
      return s.latencyOk && s.systemFailOk && s.arrivalOk;
    });
    const payCompleted = shares
      ? apis.reduce((sum, api) => sum + perApi[api].counts.COMPLETED, 0)
      : perApi[apis[apis.length - 1]].counts.COMPLETED;
    return {
      step,
      targetRps: rate,
      plannedRequests: planned,
      achievedRps: round2(payCompleted / sec),
      passed: ok,
      apis: perApi,
    };
  });

  const firstFail = steps.findIndex((s) => !s.passed);
  let verdict;
  if (firstFail === -1) {
    verdict = {
      status: 'not_reached',
      limitTps: null,
      note: `측정 범위 안에서 한계에 도달하지 않음 (최고 ${rates[rates.length - 1]}/s까지 통과)`,
    };
  } else if (firstFail === 0) {
    verdict = { status: 'below_start', limitTps: null, note: `시작 단계(${rates[0]}/s)에서 이미 기준 초과` };
  } else {
    verdict = {
      status: 'reached',
      limitTps: rates[firstFail - 1],
      limitAchievedRps: steps[firstFail - 1].achievedRps,
      firstFailedTargetRps: rates[firstFail],
      note: `${rates[firstFail]}/s 단계에서 처음 기준 초과 (p99 ${LIMITS.p99Ms}ms, 시스템 실패 0건, 도착 대비 시작 ${MIN_ARRIVAL_RATIO * 100}% 이상)`,
    };
  }
  const businessFail = steps.reduce(
    (sum, s) => sum + apis.reduce((inner, api) => inner + s.apis[api].counts.BUSINESS_FAIL, 0),
    0
  );
  verdict.valid = businessFail === 0;
  verdict.businessFailTotal = businessFail;
  if (businessFail > 0) {
    verdict.note = `무효 실행: 업무 실패 ${businessFail}건(잔액 부족 등)이 있어 결제 부하가 계획보다 적었음. ${verdict.note}`;
  }
  return { steps, verdict };
}

function totals(steps, api) {
  const sum = { COMPLETED: 0, BUSINESS_FAIL: 0, SYSTEM_FAIL: 0 };
  steps.forEach((s) => {
    Object.keys(sum).forEach((key) => {
      sum[key] += s.apis[api].counts[key];
    });
  });
  return sum;
}

function renderLimit(label, run, file, rates, stepSec, analysis) {
  const { steps, verdict } = analysis;
  const lines = [`\n[${run}] 한계 TPS 측정 ${label}, ${rates[0]}~${rates[rates.length - 1]}/s, 단계당 ${Array.isArray(stepSec) ? stepSec.join("/") : stepSec}초`];
  steps.forEach((s) => {
    const parts = Object.keys(s.apis).map((api) => {
      const a = s.apis[api];
      return `${api} p99 ${a.latencyMs.p99} max ${a.latencyMs.max} 실패 ${a.counts.SYSTEM_FAIL}`;
    });
    const biz = Object.keys(s.apis).reduce((sum, api) => sum + s.apis[api].counts.BUSINESS_FAIL, 0);
    lines.push(
      `  ${String(s.targetRps).padStart(4)}/s -> 완료 ${s.achievedRps}/s ${s.passed ? '통과' : '초과'}${biz > 0 ? ` (업무 실패 ${biz})` : ''}  ${parts.join(' | ')}`
    );
  });
  if (!verdict.valid) {
    lines.push(`  경고: 업무 실패 ${verdict.businessFailTotal}건이 있어 이 실행은 무효입니다. 잔액을 확인하세요.`);
  }
  lines.push(`  판정: ${verdict.status}${verdict.limitTps === null ? '' : ` 한계 ${verdict.limitTps}/s`} (${verdict.note})`);
  lines.push(`  저장: ${file}\n`);
  return lines.join('\n');
}

// 하네스(PerfReport)와 같은 최상위 항목을 쓰고, 한계 판정(limit)과 단계별 결과(steps)를 더한다.
export function buildLimitSummary(
  data,
  { run, description, focus, apis, rates, stepSec, shares, users, amount, rounds, outDir, round: roundNo }
) {
  const analysis = analyzeLimit(data, { apis, rates, stepSec, shares });
  const groups = {};
  apis.forEach((api) => {
    groups[api] = { counts: totals(analysis.steps, api) };
  });
  const label = `ramp${rates[0]}-${rates[rates.length - 1]}-r${roundNo}`;
  const wallMs = round2((data.state && data.state.testRunDurationMs) || 0);
  const report = {
    scenario: run,
    label,
    description: description || '미기재',
    focus: focus || '미기재',
    environment: environmentInfo(),
    conditions: { users, amount, variant: '', rates, stepSec, round: roundNo, rounds },
    wallMs,
    counts: groups[apis[apis.length - 1]].counts,
    groups,
    limit: analysis.verdict,
    steps: analysis.steps,
    checks: { invariantsOk: INVARIANTS_NOTE },
  };
  const file = `${outDir}/${timestamp(new Date())}-${label}.json`;
  return {
    [file]: JSON.stringify(report, null, 2),
    stdout: renderLimit(label, run, file, rates, stepSec, analysis),
  };
}
