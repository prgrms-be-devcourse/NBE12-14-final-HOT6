import http from 'k6/http';
import exec from 'k6/execution';
import { prepareCashbackTokens } from '../lib/auth-cashback.js';
import { recordEarned, withEarned } from '../lib/earned.js';
import { buildLimitSummary, stepMetricRegistrations, stepOf } from '../lib/limit.js';
import { jsonField, jsonParams, requiredEnv, uuidv4 } from '../lib/request.js';
import { createResultCounters, record } from '../lib/tags.js';
import { LIMITS, TREND_STATS } from '../lib/thresholds.js';

// 배포 서버 결제 시험(S1). 서버 담당자와 합의한 상한 안에서만 돈다.
//   결제 요청 300건 이하(실패 포함), 초당 5건 이하, 20분 이하, 결제 금액 합계 30만 원 이하.
// 계획한 요청 수와 금액이 상한을 넘으면 시작 전에 멈추고, 업무 실패·시스템 실패가 한 건이라도 나오거나 p99가 3초를 넘으면 중단한다.
const DOMAIN = 'cashback';
const GROUP = 'D1';
const RUN = 'D1-deploy-payment';
const APIS = ['qr_create', 'pay'];

const MAX_PAYMENTS = 300;
const MAX_RATE = 5;
const MAX_MINUTES = 20;
const MAX_TOTAL_AMOUNT = 300_000;

const BASE_URL = requiredEnv('BASE_URL');
const USERS = Number(__ENV.USERS || 10);
const USER_START = Number(__ENV.USER_START || 1);
const OWNERS = Number(__ENV.OWNERS || 2);
const OWNER_START = Number(__ENV.OWNER_START || 1);
const AMOUNT = Number(__ENV.AMOUNT || 1000);
// 단계: 목표 도착률(건/초)과 단계 길이(초). 기본 1,2,3,5건/초를 60,30,20,12초씩 = 60+60+60+60 = 240건
const RATES = (__ENV.RATES || '1,2,3,5').split(',').map(Number);
const STEP_SECS = (__ENV.STEP_SECS || '60,30,20,12').split(',').map(Number);
const PIN = requiredEnv('LOAD_PIN');

const planned = RATES.reduce((sum, rate, i) => sum + rate * STEP_SECS[i], 0);
const totalSec = STEP_SECS.reduce((sum, s) => sum + s, 0);
if (RATES.length !== STEP_SECS.length) {
  throw new Error('RATES 와 STEP_SECS 의 개수가 같아야 합니다.');
}
if (planned > MAX_PAYMENTS || Math.max(...RATES) > MAX_RATE || totalSec > MAX_MINUTES * 60 || planned * AMOUNT > MAX_TOTAL_AMOUNT) {
  throw new Error(
    `합의한 상한을 넘습니다: 계획 ${planned}건(상한 ${MAX_PAYMENTS}), 최고 ${Math.max(...RATES)}/s(상한 ${MAX_RATE}), ${totalSec}초(상한 ${MAX_MINUTES * 60}), 금액 ${planned * AMOUNT}원(상한 ${MAX_TOTAL_AMOUNT})`
  );
}

const qr = createResultCounters('qr_create');
const pay = createResultCounters('pay');

// 단계마다 1초 안에 목표 도착률로 올리고 단계 길이 동안 유지한다.
function stages() {
  const out = [];
  RATES.forEach((rate, i) => {
    out.push({ target: rate, duration: '1s' });
    out.push({ target: rate, duration: `${STEP_SECS[i] - 1}s` });
  });
  return out;
}

const stepBounds = STEP_SECS.reduce((acc, s) => acc.concat(acc.length ? acc[acc.length - 1] + s : s), []);
function currentStep() {
  const elapsedSec = (Date.now() - exec.scenario.startTime) / 1000;
  const idx = stepBounds.findIndex((end) => elapsedSec < end);
  return String(idx === -1 ? RATES.length - 1 : idx);
}

export const options = {
  scenarios: {
    ramp: {
      executor: 'ramping-arrival-rate',
      startRate: RATES[0],
      timeUnit: '1s',
      preAllocatedVUs: 10,
      maxVUs: 30,
      stages: stages(),
    },
  },
  thresholds: Object.assign(
    {
      qr_create_system_fail: [{ threshold: 'count==0', abortOnFail: true }],
      pay_system_fail: [{ threshold: 'count==0', abortOnFail: true }],
      qr_create_business_fail: [{ threshold: 'count==0', abortOnFail: true }],
      pay_business_fail: [{ threshold: 'count==0', abortOnFail: true }],
      'http_req_duration{name:pay}': [{ threshold: `p(99)<${LIMITS.p99Ms}`, abortOnFail: true, delayAbortEval: '20s' }],
    },
    stepMetricRegistrations(APIS, RATES.length)
  ),
  summaryTrendStats: TREND_STATS,
  setupTimeout: '120s',
};

export function setup() {
  return prepareCashbackTokens({
    baseUrl: BASE_URL,
    userCount: USERS,
    userStart: USER_START,
    ownerCount: OWNERS,
    ownerStart: OWNER_START,
    password: requiredEnv('LOAD_PASSWORD'),
  });
}

export default function (tokens) {
  const seq = exec.scenario.iterationInTest;
  const tags = { step: currentStep() };
  const userToken = tokens.users[seq % tokens.users.length];
  const ownerToken = tokens.owners[seq % tokens.owners.length];

  const qrRes = http.post(
    `${BASE_URL}/api/merchants/me/qr/dynamic`,
    JSON.stringify({ amount: AMOUNT }),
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
      description: `배포 서버 결제 시험(S1): 도착률 ${RATES.join('/')}건/초를 ${STEP_SECS.join('/')}초씩, 계획 결제 ${planned}건, 건당 ${AMOUNT}원.`,
      focus: '중점: 업무 실패·시스템 실패 0건, 단계별 p99 3초, 상한(300건·5/s·20분·30만 원) 준수. 결과 수치는 점검 뒤 담당자 대사와 함께 해석.',
      apis: APIS,
      rates: RATES,
      stepSec: STEP_SECS,
      users: USERS,
      amount: AMOUNT,
      rounds: 1,
      outDir: __ENV.OUT_DIR || `build/k6-practice/${RUN}`,
      round: Number(__ENV.ROUND || 1),
    }),
    data
  );
}
