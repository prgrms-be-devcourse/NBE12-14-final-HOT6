import http from 'k6/http';
import exec from 'k6/execution';
import { prepareTokens } from '../lib/auth.js';
import { buildLimitSummary, rampStages, rampSteps, stepMetricRegistrations, stepOf } from '../lib/limit.js';
import { jsonField, jsonParams, requiredEnv, uuidv4 } from '../lib/request.js';
import { createResultCounters, record } from '../lib/tags.js';
import { TREND_STATS } from '../lib/thresholds.js';

const DOMAIN = 'merchant';
const RUN = 'R1-payment';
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
  return prepareTokens({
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
  record(pay, payRes, payRes.status === 200 && jsonField(payRes, 'data.status') === 'COMPLETED', tags);
}

export function handleSummary(data) {
  return buildLimitSummary(data, {
    run: RUN,
    description: '결제 도착률을 20/s부터 단계적으로 올려 가며 한계 TPS를 찾는 테스트(QR 생성 후 결제).',
    focus: '중점: 단계별 p99 3초, 시스템 실패 0건, 계획 도착 건수의 95% 시작을 처음 넘기는 단계.',
    apis: APIS,
    rates: RATES,
    stepSec: STEP_SEC,
    users: USERS,
    amount: FIXED_AMOUNT || AMOUNTS.join('/'),
    rounds: ROUNDS,
    outDir: `docs/perf/data/${DOMAIN}/${RUN}/limit`,
    round: ROUND,
  });
}
