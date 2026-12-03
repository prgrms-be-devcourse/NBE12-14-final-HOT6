import exec from 'k6/execution';
import { APIS, checkAccount, DOMAIN, GROUP, login, requireLocal, RUN } from '../lib/login.js';
import { requiredEnv } from '../lib/request.js';
import { buildSummary } from '../lib/summary.js';
import { commonThresholds, TREND_STATS } from '../lib/thresholds.js';

// AU1: 이용자 N명이 로그인한다. 한 번의 반복 = 로그인 1번. 로컬 백엔드 전용.
const PROFILES = {
  smoke: { kind: 'users', users: 1, iterations: 1, dir: null },
  small: { kind: 'users', users: 5, iterations: 5, dir: null },
  stress: { kind: 'users', users: 100, iterations: 30, dir: 'stress' },
  measure: { kind: 'arrival', users: 100, rate: 50, durationSec: 60, dir: 'measure' },
};

const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';
const PROFILE = __ENV.PROFILE || 'smoke';
const USER_START = Number(__ENV.USER_START || 1);
const ROUND = Number(__ENV.ROUND || 1);
const ROUNDS = Number(__ENV.ROUNDS || 3);

const profile = PROFILES[PROFILE];
if (!profile) {
  throw new Error(`알 수 없는 PROFILE: ${PROFILE} (${Object.keys(PROFILES).join(', ')} 중 하나)`);
}
const isArrival = profile.kind === 'arrival';
const plannedIterations = isArrival ? profile.rate * profile.durationSec : profile.users * profile.iterations;

function scenarioOptions() {
  if (isArrival) {
    return {
      executor: 'constant-arrival-rate',
      rate: profile.rate,
      timeUnit: '1s',
      duration: `${profile.durationSec}s`,
      preAllocatedVUs: profile.users,
      maxVUs: profile.users * 2,
    };
  }
  return { executor: 'per-vu-iterations', vus: profile.users, iterations: profile.iterations, maxDuration: '15m' };
}

export const options = {
  scenarios: { login: scenarioOptions() },
  thresholds: commonThresholds(APIS, { checkDropped: isArrival }),
  summaryTrendStats: TREND_STATS,
};

export function setup() {
  requireLocal(BASE_URL);
  checkAccount(BASE_URL, USER_START, requiredEnv('LOAD_PASSWORD'));
}

export default function () {
  const index = isArrival ? exec.scenario.iterationInTest % profile.users : __VU - 1;
  login(BASE_URL, USER_START + index, __ENV.LOAD_PASSWORD);
}

function describe() {
  const common = { users: profile.users, variant: '', round: ROUND, rounds: ROUNDS };
  const what = '이용자가 이메일·비밀번호로 로그인하는 시나리오(로컬 백엔드).';
  if (isArrival) {
    return {
      label: `a${profile.rate}x${profile.durationSec}-r${ROUND}`,
      description: `${what} 로그인의 도착률을 고정하고 응답과 상관없이 새 반복을 시작하는 측정 실행.`,
      focus: '중점: 정해진 사용량에서 p99 3초 이하, 목표 반복을 모두 시작함, 시스템 실패 0건, 서버 CPU.',
      conditions: { ...common, iterations: plannedIterations, targetIterationsPerSec: profile.rate, durationSec: profile.durationSec },
      load: {
        executor: 'constant-arrival-rate',
        targetRps: profile.rate,
        durationSec: profile.durationSec,
        plannedRequests: plannedIterations,
      },
    };
  }
  return {
    label: `u${profile.users}x${profile.iterations}-r${ROUND}`,
    description: `${what} 이용자 N명이 각자 연속 반복하는 스트레스 실행.`,
    focus: '중점: 동시 이용자 수를 고정했을 때의 응답 시간(p50·p95·p99)과 시스템 실패 0건, 서버 CPU.',
    conditions: { ...common, iterations: profile.iterations },
    load: null,
  };
}

export function handleSummary(data) {
  const outDir = profile.dir ? `docs/perf/data/${DOMAIN}/${GROUP}/${RUN}/${profile.dir}` : `build/k6-practice/${RUN}`;
  return buildSummary(data, { run: RUN, apis: APIS, outDir, ...describe() });
}
