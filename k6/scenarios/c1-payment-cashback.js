import http from 'k6/http';
import exec from 'k6/execution';
import { prepareCashbackTokens } from '../lib/auth-cashback.js';
import { recordEarned, withEarned } from '../lib/earned.js';
import { jsonField, jsonParams, requiredEnv, uuidv4 } from '../lib/request.js';
import { buildSummary } from '../lib/summary.js';
import { createResultCounters, record } from '../lib/tags.js';
import { commonThresholds, TREND_STATS } from '../lib/thresholds.js';

const DOMAIN = 'cashback';
const GROUP = 'C1';
const RUN = 'C1-payment-cashback';
const APIS = ['qr_create', 'pay'];

// kind 'users': 이용자 수를 고정하고 각자 연속 요청(최대 처리량을 보는 스트레스 실행)
// kind 'arrival': 도착률을 고정하고 응답과 상관없이 새 요청을 시작(정해진 사용량에서 합격 여부를 보는 측정 실행)
const PROFILES = {
  smoke: { kind: 'users', users: 1, iterations: 1, dir: null },
  small: { kind: 'users', users: 5, iterations: 5, dir: null },
  stress: { kind: 'users', users: 100, iterations: 30, dir: 'stress' },
  measure: { kind: 'arrival', users: 100, rate: 50, durationSec: 60, dir: 'measure' },
};
const AMOUNTS = [1000, 2000, 3000, 5000];

const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';
const PROFILE = __ENV.PROFILE || 'smoke';
const OWNERS = Number(__ENV.OWNERS || 20);
const USER_START = Number(__ENV.USER_START || 1);
const OWNER_START = Number(__ENV.OWNER_START || 1);
const FIXED_AMOUNT = __ENV.AMOUNT ? Number(__ENV.AMOUNT) : null;
const ROUND = Number(__ENV.ROUND || 1);
const ROUNDS = Number(__ENV.ROUNDS || 3);
const PIN = requiredEnv('LOAD_PIN');

const profile = PROFILES[PROFILE];
if (!profile) {
  throw new Error(`알 수 없는 PROFILE: ${PROFILE} (${Object.keys(PROFILES).join(', ')} 중 하나)`);
}
const isArrival = profile.kind === 'arrival';
const plannedRequests = isArrival ? profile.rate * profile.durationSec : profile.users * profile.iterations;

const qr = createResultCounters('qr_create');
const pay = createResultCounters('pay');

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
  scenarios: { payment: scenarioOptions() },
  thresholds: commonThresholds(APIS, { checkDropped: isArrival }),
  summaryTrendStats: TREND_STATS,
  setupTimeout: '180s',
};

export function setup() {
  return prepareCashbackTokens({
    baseUrl: BASE_URL,
    userCount: profile.users,
    userStart: USER_START,
    ownerStart: OWNER_START,
    ownerCount: Math.min(OWNERS, profile.users),
    password: requiredEnv('LOAD_PASSWORD'),
  });
}

// 이용자 고정 방식은 VU 번호로, 도착률 방식은 반복 순번으로 이용자를 돌려 가며 고른다(VU와 이용자가 짝이 아니기 때문).
function pick(tokens) {
  if (isArrival) {
    const seq = exec.scenario.iterationInTest;
    return { seq, user: tokens.users[seq % tokens.users.length], owner: tokens.owners[seq % tokens.owners.length] };
  }
  return {
    seq: __ITER,
    user: tokens.users[__VU - 1],
    owner: tokens.owners[(__VU - 1) % tokens.owners.length],
  };
}

export default function (tokens) {
  const { seq, user, owner } = pick(tokens);
  const amount = FIXED_AMOUNT || AMOUNTS[seq % AMOUNTS.length];

  const qrRes = http.post(
    `${BASE_URL}/api/merchants/me/qr/dynamic`,
    JSON.stringify({ amount }),
    jsonParams('qr_create', owner)
  );
  const qrToken = qrRes.status === 201 ? jsonField(qrRes, 'data.token') : null;
  record(qr, qrRes, qrToken !== null);
  if (qrToken === null) {
    return;
  }

  const payRes = http.post(
    `${BASE_URL}/api/payments`,
    JSON.stringify({ qrToken, cashbackUsed: 0, pin: PIN }),
    jsonParams('pay', user, { 'Idempotency-Key': uuidv4() })
  );
  const completed = payRes.status === 200 && jsonField(payRes, 'data.status') === 'COMPLETED';
  record(pay, payRes, completed);
  recordEarned(payRes, completed);
}

function describe() {
  if (isArrival) {
    return {
      label: `a${profile.rate}x${profile.durationSec}-r${ROUND}`,
      description: '결제 도착률을 고정하고(QR 생성 후 결제) 응답과 상관없이 새 요청을 계속 보내는 측정 실행.',
      focus: '중점: 정해진 사용량에서 p99 3초 이하, 목표 건수를 모두 시작함(시작하지 못한 요청 0건), 시스템 실패 0건.',
      conditions: {
        users: profile.users,
        requests: plannedRequests,
        targetRps: profile.rate,
        durationSec: profile.durationSec,
        amount: FIXED_AMOUNT || AMOUNTS.join('/'),
        variant: '',
        round: ROUND,
        rounds: ROUNDS,
      },
      load: {
        executor: 'constant-arrival-rate',
        targetRps: profile.rate,
        durationSec: profile.durationSec,
        plannedRequests,
      },
    };
  }
  return {
    label: `u${profile.users}x${profile.iterations}-r${ROUND}`,
    description: '점주가 QR을 만들고 이용자가 결제하는 흐름을 이용자 N명이 각자 연속 반복하는 스트레스 실행.',
    focus: '중점: 동시 이용자 수를 고정했을 때의 최대 처리량과 그때의 응답 시간(p50·p95·p99), 시스템 실패 0건.',
    conditions: {
      users: profile.users,
      iterations: profile.iterations,
      amount: FIXED_AMOUNT || AMOUNTS.join('/'),
      variant: '',
      round: ROUND,
      rounds: ROUNDS,
    },
    load: null,
  };
}

export function handleSummary(data) {
  const outDir = profile.dir
    ? `docs/perf/data/${DOMAIN}/${GROUP}/${RUN}/${profile.dir}`
    : `build/k6-practice/${RUN}`;
  return withEarned(buildSummary(data, { run: RUN, apis: APIS, outDir, ...describe() }), data);
}
