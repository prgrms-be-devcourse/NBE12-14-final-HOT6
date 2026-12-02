import http from 'k6/http';
import { prepareCashbackTokens } from '../lib/auth-cashback.js';
import { recordEarned, withEarned } from '../lib/earned.js';
import { jsonField, jsonParams, requiredEnv, uuidv4 } from '../lib/request.js';
import { buildSummary } from '../lib/summary.js';
import { createResultCounters, record } from '../lib/tags.js';
import { commonThresholds, TREND_STATS } from '../lib/thresholds.js';

// r1-payment.js 와 같은 흐름이고, 적립 대상 점주(load-cb-owner*)와 예산이 준비된 상태에서 건다. 준비: scripts/load-seed/cashback_seed.py
const DOMAIN = 'cashback';
const GROUP = 'C1';
const RUN = 'C1-payment-cashback';
const APIS = ['qr_create', 'pay'];
const PROFILES = {
  smoke: { users: 1, iterations: 1 },
  small: { users: 5, iterations: 5 },
  full: { users: 100, iterations: 30 },
};
const AMOUNTS = [1000, 2000, 3000, 5000];

const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';
const PROFILE = __ENV.PROFILE || 'smoke';
const OWNERS = Number(__ENV.OWNERS || 20);
const ROUND = Number(__ENV.ROUND || 1);
const ROUNDS = Number(__ENV.ROUNDS || 3);
const PIN = requiredEnv('LOAD_PIN');

const profile = PROFILES[PROFILE];
if (!profile) {
  throw new Error(`알 수 없는 PROFILE: ${PROFILE} (smoke, small, full 중 하나)`);
}

const qr = createResultCounters('qr_create');
const pay = createResultCounters('pay');

export const options = {
  scenarios: {
    payment: {
      executor: 'per-vu-iterations',
      vus: profile.users,
      iterations: profile.iterations,
      maxDuration: '15m',
    },
  },
  thresholds: commonThresholds(APIS),
  summaryTrendStats: TREND_STATS,
  setupTimeout: '180s',
};

export function setup() {
  return prepareCashbackTokens({
    baseUrl: BASE_URL,
    userCount: profile.users,
    ownerCount: Math.min(OWNERS, profile.users),
    password: requiredEnv('LOAD_PASSWORD'),
  });
}

export default function (tokens) {
  const userToken = tokens.users[__VU - 1];
  const ownerToken = tokens.owners[(__VU - 1) % tokens.owners.length];
  const amount = AMOUNTS[__ITER % AMOUNTS.length];

  const qrRes = http.post(
    `${BASE_URL}/api/merchants/me/qr/dynamic`,
    JSON.stringify({ amount }),
    jsonParams('qr_create', ownerToken)
  );
  const qrToken = qrRes.status === 201 ? jsonField(qrRes, 'data.token') : null;
  record(qr, qrRes, qrToken !== null);
  if (qrToken === null) {
    return;
  }

  const payRes = http.post(
    `${BASE_URL}/api/payments`,
    JSON.stringify({ qrToken, cashbackUsed: 0, pin: PIN }),
    jsonParams('pay', userToken, { 'Idempotency-Key': uuidv4() })
  );
  const completed = payRes.status === 200 && jsonField(payRes, 'data.status') === 'COMPLETED';
  record(pay, payRes, completed);
  recordEarned(payRes, completed);
}

export function handleSummary(data) {
  return withEarned(
    buildSummary(data, {
      run: RUN,
      description: '적립 대상 가맹점에서 QR 생성 후 결제하는 흐름을 이용자 N명이 각자 연속 반복하는 테스트(적립·예산 갱신 포함).',
      focus: '중점: 적립 구간(연·월 예산 행 잠금)을 거칠 때의 응답 시간(p50·p95·p99)과 지속 처리량, 시스템 실패 0건.',
      users: profile.users,
      iterations: profile.iterations,
      amount: AMOUNTS.join('/'),
      rounds: ROUNDS,
      apis: APIS,
      outDir: `docs/perf/data/${DOMAIN}/${GROUP}/${RUN}/measure`,
      round: ROUND,
    }),
    data
  );
}
