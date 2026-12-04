import exec from 'k6/execution';
import { prepareTokens } from '../lib/auth.js';
import { buildLimitSummary, rampStages, rampSteps, stepMetricRegistrations, stepOf } from '../lib/limit.js';
import { requiredEnv } from '../lib/request.js';
import { TREND_STATS } from '../lib/thresholds.js';
import { APIS, DOMAIN, GROUP, openWalletHome, RUN } from '../lib/wallet-home.js';

// WK3 한계 TPS: 지갑 홈 열기의 도착률을 단계적으로 올린다. 한 번의 반복 = 조회 4개라 초당 요청 수는 도착률의 4배다.
const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';
const USERS = Number(__ENV.USERS || 100);
const USER_START = Number(__ENV.USER_START || 1);
const ROUND = Number(__ENV.ROUND || 1);
const ROUNDS = Number(__ENV.ROUNDS || 3);
const STEP_SEC = Number(__ENV.STEP_SEC || 30);
const RATES = rampSteps({
  start: Number(__ENV.RAMP_START || 50),
  increment: Number(__ENV.RAMP_STEP || 50),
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
  setupTimeout: '300s',
};

export function setup() {
  return prepareTokens({
    baseUrl: BASE_URL,
    userCount: USERS,
    userStart: USER_START,
    ownerCount: 0,
    password: requiredEnv('LOAD_PASSWORD'),
  });
}

export default function (tokens) {
  const seq = exec.scenario.iterationInTest;
  const step = String(stepOf(Date.now() - exec.scenario.startTime, STEP_SEC, RATES.length));
  openWalletHome(BASE_URL, tokens.users[seq % tokens.users.length], { step });
}

export function handleSummary(data) {
  return buildLimitSummary(data, {
    run: RUN,
    description: '지갑 홈 열기(조회 4개)의 도착률을 단계적으로 올려 가며 한계 TPS 를 찾는 테스트.',
    focus: '중점: 단계별 p99 3초, 시스템 실패 0건, 계획 도착 건수의 95% 시작을 처음 넘기는 단계.',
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
