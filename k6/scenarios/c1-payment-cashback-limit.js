import http from 'k6/http';
import exec from 'k6/execution';
import { prepareCashbackTokens } from '../lib/auth-cashback.js';
import { recordEarned, withEarned } from '../lib/earned.js';
import { buildLimitSummary, rampStages, rampSteps, stepMetricRegistrations, stepOf } from '../lib/limit.js';
import { jsonField, jsonParams, requiredEnv, uuidv4 } from '../lib/request.js';
import { createResultCounters, record } from '../lib/tags.js';
import { TREND_STATS } from '../lib/thresholds.js';

// r1-payment-limit.js 와 같은 단계 구성이고, 적립 대상 점주(load-cb-owner*)와 예산이 준비된 상태에서 건다.
// 예산이 중간에 바닥나면 이후 결제는 적립 없이 끝나 한계가 달라 보이므로 월 배정을 넉넉하게 둔다(cashback_seed.py --monthly).
const DOMAIN = 'cashback';
const GROUP = 'C1';
const RUN = 'C1-payment-cashback';
const APIS = ['qr_create', 'pay'];
const AMOUNTS = [1000, 2000, 3000, 5000];

const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';
const USERS = Number(__ENV.USERS || 500);
const USER_START = Number(__ENV.USER_START || 101);
const OWNERS = Number(__ENV.OWNERS || 20);
const ROUND = Number(__ENV.ROUND || 1);
const ROUNDS = Number(__ENV.ROUNDS || 3);
const STEP_SEC = Number(__ENV.STEP_SEC || 30);
const RATES = rampSteps({
  start: Number(__ENV.RAMP_START || 20),
  increment: Number(__ENV.RAMP_STEP || 20),
  count: Number(__ENV.RAMP_COUNT || 10),
});
const FIXED_AMOUNT = __ENV.AMOUNT ? Number(__ENV.AMOUNT) : null;
const PIN = requiredEnv('LOAD_PIN');

const qr = createResultCounters('qr_create');
const pay = createResultCounters('pay');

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
  thresholds: Object.assign(
    {
      qr_create_system_fail: [{ threshold: 'count==0', abortOnFail: true }],
      pay_system_fail: [{ threshold: 'count==0', abortOnFail: true }],
    },
    stepMetricRegistrations(APIS, RATES.length)
  ),
  summaryTrendStats: TREND_STATS,
  setupTimeout: '300s',
};

export function setup() {
  return prepareCashbackTokens({
    baseUrl: BASE_URL,
    userCount: USERS,
    userStart: USER_START,
    ownerCount: OWNERS,
    password: requiredEnv('LOAD_PASSWORD'),
  });
}

export default function (tokens) {
  const seq = exec.scenario.iterationInTest;
  const step = String(stepOf(Date.now() - exec.scenario.startTime, STEP_SEC, RATES.length));
  const tags = { step };
  const userToken = tokens.users[seq % tokens.users.length];
  const ownerToken = tokens.owners[seq % tokens.owners.length];
  const amount = FIXED_AMOUNT || AMOUNTS[seq % AMOUNTS.length];

  const qrRes = http.post(
    `${BASE_URL}/api/merchants/me/qr/dynamic`,
    JSON.stringify({ amount }),
    jsonParams('qr_create', ownerToken, null, tags)
  );
  const qrToken = qrRes.status === 201 ? jsonField(qrRes, 'data.token') : null;
  record(qr, qrRes, qrToken !== null, tags);
  if (qrToken === null) {
    return;
  }

  const payRes = http.post(
    `${BASE_URL}/api/payments`,
    JSON.stringify({ qrToken, cashbackUsed: 0, pin: PIN }),
    jsonParams('pay', userToken, { 'Idempotency-Key': uuidv4() }, tags)
  );
  const completed = payRes.status === 200 && jsonField(payRes, 'data.status') === 'COMPLETED';
  record(pay, payRes, completed, tags);
  recordEarned(payRes, completed);
}

export function handleSummary(data) {
  return withEarned(
    buildLimitSummary(data, {
      run: RUN,
      description: '적립 대상 가맹점의 결제 도착률을 20/s부터 단계적으로 올려 한계 TPS를 찾는 테스트(적립·예산 갱신 포함).',
      focus: '중점: 단계별 p99 3초, 시스템 실패 0건, 계획 도착 건수의 95% 시작을 처음 넘기는 단계. 적립 건수 병기.',
      apis: APIS,
      rates: RATES,
      stepSec: STEP_SEC,
      users: USERS,
      amount: FIXED_AMOUNT || AMOUNTS.join('/'),
      rounds: ROUNDS,
      outDir: `docs/perf/data/${DOMAIN}/${GROUP}/${RUN}/limit`,
      round: ROUND,
    }),
    data
  );
}
