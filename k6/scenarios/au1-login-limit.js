import exec from 'k6/execution';
import { buildLimitSummary, rampStages, rampSteps, stepMetricRegistrations, stepOf } from '../lib/limit.js';
import { APIS, checkAccount, DOMAIN, GROUP, login, requireLocal, RUN } from '../lib/login.js';
import { requiredEnv } from '../lib/request.js';
import { TREND_STATS } from '../lib/thresholds.js';

// AU1 한계 TPS: 로그인의 도착률을 단계적으로 올린다. 한 번의 반복 = 로그인 1번. 로컬 백엔드 전용.
const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';
const USERS = Number(__ENV.USERS || 100);
const USER_START = Number(__ENV.USER_START || 1);
const ROUND = Number(__ENV.ROUND || 1);
const ROUNDS = Number(__ENV.ROUNDS || 3);
const STEP_SEC = Number(__ENV.STEP_SEC || 30);
const RATES = rampSteps({
  start: Number(__ENV.RAMP_START || 20),
  increment: Number(__ENV.RAMP_STEP || 20),
  count: Number(__ENV.RAMP_COUNT || 10),
});

const systemFailAbort = {};
APIS.forEach((api) => {
  systemFailAbort[`${api}_system_fail`] = [{ threshold: 'count==0', abortOnFail: true }];
});

export const options = {
  scenarios: {
    ramp: {
      executor: 'ramping-arrival-rate',
      startRate: RATES[0],
      timeUnit: '1s',
      preAllocatedVUs: 200,
      maxVUs: 800,
      stages: rampStages(RATES, STEP_SEC),
    },
  },
  thresholds: Object.assign(systemFailAbort, stepMetricRegistrations(APIS, RATES.length)),
  summaryTrendStats: TREND_STATS,
};

export function setup() {
  requireLocal(BASE_URL);
  checkAccount(BASE_URL, USER_START, requiredEnv('LOAD_PASSWORD'));
}

export default function () {
  const seq = exec.scenario.iterationInTest;
  const step = String(stepOf(Date.now() - exec.scenario.startTime, STEP_SEC, RATES.length));
  login(BASE_URL, USER_START + (seq % USERS), __ENV.LOAD_PASSWORD, { step });
}

export function handleSummary(data) {
  return buildLimitSummary(data, {
    run: RUN,
    description: '로그인의 도착률을 단계적으로 올려 가며 한계 TPS 를 찾는 테스트(로컬 백엔드).',
    focus: '중점: 단계별 p99 3초, 시스템 실패 0건, 계획 도착 건수의 95% 시작을 처음 넘기는 단계, 서버 CPU.',
    apis: APIS,
    rates: RATES,
    stepSec: STEP_SEC,
    users: USERS,
    amount: null,
    rounds: ROUNDS,
    outDir: `docs/perf/data/${DOMAIN}/${GROUP}/${RUN}/limit`,
    round: ROUND,
  });
}
