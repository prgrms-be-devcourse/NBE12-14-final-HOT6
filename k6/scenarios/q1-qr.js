import http from 'k6/http';
import exec from 'k6/execution';
import { prepareTokens } from '../lib/auth.js';
import { jsonField, jsonParams, requiredEnv } from '../lib/request.js';
import { buildSummary } from '../lib/summary.js';
import { createResultCounters, record } from '../lib/tags.js';
import { commonThresholds, TREND_STATS } from '../lib/thresholds.js';

const DOMAIN = 'qr';
const NUMBER = 'Q1';
const RUN = 'Q1-qr';
const APIS = ['qr_create', 'qr_scan', 'qr_status'];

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
const FIXED_AMOUNT = __ENV.AMOUNT ? Number(__ENV.AMOUNT) : null;
const POLLS = Number(__ENV.POLLS || 3);
const ROUND = Number(__ENV.ROUND || 1);
const ROUNDS = Number(__ENV.ROUNDS || 3);

const profile = PROFILES[PROFILE];
if (!profile) {
  throw new Error(`알 수 없는 PROFILE: ${PROFILE} (${Object.keys(PROFILES).join(', ')} 중 하나)`);
}
const isArrival = profile.kind === 'arrival';
const rate = Number(__ENV.RATE || profile.rate || 0);
const plannedRequests = isArrival ? rate * profile.durationSec : profile.users * profile.iterations;

const create = createResultCounters('qr_create');
const scan = createResultCounters('qr_scan');
const status = createResultCounters('qr_status');

function scenarioOptions() {
  if (isArrival) {
    return {
      executor: 'constant-arrival-rate',
      rate,
      timeUnit: '1s',
      duration: `${profile.durationSec}s`,
      preAllocatedVUs: profile.users,
      maxVUs: profile.users * 2,
    };
  }
  return { executor: 'per-vu-iterations', vus: profile.users, iterations: profile.iterations, maxDuration: '15m' };
}

export const options = {
  scenarios: { qr: scenarioOptions() },
  thresholds: commonThresholds(APIS, { checkDropped: isArrival }),
  summaryTrendStats: TREND_STATS,
  setupTimeout: '180s',
};

export function setup() {
  return prepareTokens({
    baseUrl: BASE_URL,
    userCount: profile.users,
    userStart: USER_START,
    ownerCount: Math.min(OWNERS, profile.users),
    password: requiredEnv('LOAD_PASSWORD'),
  });
}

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

// 점주가 QR 을 만들고, 이용자가 스캔하고, 점주 화면이 결제 진행 여부를 주기적으로 확인하는 흐름이다. 결제는 하지 않는다.
export default function (tokens) {
  const { seq, user, owner } = pick(tokens);
  const amount = FIXED_AMOUNT || AMOUNTS[seq % AMOUNTS.length];

  const createRes = http.post(
    `${BASE_URL}/api/merchants/me/qr/dynamic`,
    JSON.stringify({ amount }),
    jsonParams('qr_create', owner)
  );
  const token = createRes.status === 201 ? jsonField(createRes, 'data.token') : null;
  record(create, createRes, token !== null);
  if (token === null) {
    return;
  }

  const scanRes = http.get(`${BASE_URL}/api/qr/${token}`, jsonParams('qr_scan', user));
  record(scan, scanRes, scanRes.status === 200);

  for (let i = 0; i < POLLS; i++) {
    const statusRes = http.get(`${BASE_URL}/api/qr/${token}/status`, jsonParams('qr_status', owner));
    record(status, statusRes, statusRes.status === 200 && jsonField(statusRes, 'data.status') === 'WAITING');
  }
}

function describe() {
  const flow = `QR 생성 → 스캔 → 상태 조회 ${POLLS}회`;
  if (isArrival) {
    return {
      label: `a${rate}x${profile.durationSec}-r${ROUND}`,
      description: `${flow}를 도착률 고정으로 보내는 측정 실행. 결제는 하지 않는다.`,
      focus: '중점: 정해진 사용량에서 API별 p99 3초 이하, 목표 건수를 모두 시작함(시작하지 못한 요청 0건), 시스템 실패 0건.',
      conditions: {
        users: profile.users,
        requests: plannedRequests,
        targetRps: rate,
        durationSec: profile.durationSec,
        polls: POLLS,
        amount: FIXED_AMOUNT || AMOUNTS.join('/'),
        variant: '',
        round: ROUND,
        rounds: ROUNDS,
      },
      load: { executor: 'constant-arrival-rate', targetRps: rate, durationSec: profile.durationSec, plannedRequests },
    };
  }
  return {
    label: `u${profile.users}x${profile.iterations}-r${ROUND}`,
    description: `${flow}를 이용자 N명이 각자 연속 반복하는 스트레스 실행. 결제는 하지 않는다.`,
    focus: '중점: 동시 이용자 수를 고정했을 때 API별 최대 처리량과 응답 시간(p50·p95·p99), 시스템 실패 0건.',
    conditions: {
      users: profile.users,
      iterations: profile.iterations,
      polls: POLLS,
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
    ? `docs/perf/data/${DOMAIN}/${NUMBER}/${RUN}/${profile.dir}`
    : `build/k6-practice/${RUN}`;
  return buildSummary(data, { run: RUN, apis: APIS, outDir, ...describe() });
}
