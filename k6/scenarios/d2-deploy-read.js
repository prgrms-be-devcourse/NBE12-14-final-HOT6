import http from 'k6/http';
import exec from 'k6/execution';
import { prepareCashbackTokens } from '../lib/auth-cashback.js';
import { buildLimitSummary, rampStages, rampSteps, stepMetricRegistrations, stepOf } from '../lib/limit.js';
import { jsonField, jsonParams, requiredEnv } from '../lib/request.js';
import { createResultCounters, record } from '../lib/tags.js';
import { LIMITS, TREND_STATS } from '../lib/thresholds.js';

// 배포 서버 조회 시험(S2). 쓰기는 하지 않고(로그인 제외), 합의한 상한(초당 60건 이하, 1시간 이하) 안에서 돈다.
// 요청 비율(10건 중): 이번 달 요약 4, 월 한도 2, 적립 내역 2, 홈 공지 1, 적립 규칙 1.
const DOMAIN = 'cashback';
const GROUP = 'D2';
const RUN = 'D2-deploy-read';
const MAX_RATE = 60;
const MAX_MINUTES = 60;
// 마지막 항목이 결과의 대표 값(최상위 counts)이 된다.
const APIS = ['rules', 'notices_home', 'earnings', 'monthly_limit', 'summary'];
const MIX = ['summary', 'summary', 'summary', 'summary', 'monthly_limit', 'monthly_limit', 'earnings', 'earnings', 'notices_home', 'rules'];
const SHARES = {};
APIS.forEach((api) => {
  SHARES[api] = MIX.filter((m) => m === api).length / MIX.length;
});
const PATHS = {
  summary: '/api/cashback/summary',
  monthly_limit: '/api/cashback/monthly-limit',
  earnings: '/api/cashback/earnings?page=0&size=20',
  notices_home: '/api/notices/home',
  rules: '/api/cashback/rules',
};

const BASE_URL = requiredEnv('BASE_URL');
const USERS = Number(__ENV.USERS || 10);
const USER_START = Number(__ENV.USER_START || 1);
const STEP_SEC = Number(__ENV.STEP_SEC || 120);
const RATES = rampSteps({
  start: Number(__ENV.RAMP_START || 10),
  increment: Number(__ENV.RAMP_STEP || 10),
  count: Number(__ENV.RAMP_COUNT || 6),
});
if (Math.max(...RATES) > MAX_RATE || RATES.length * STEP_SEC > MAX_MINUTES * 60) {
  throw new Error(`합의한 상한을 넘습니다: 최고 ${Math.max(...RATES)}/s(상한 ${MAX_RATE}), ${RATES.length * STEP_SEC}초(상한 ${MAX_MINUTES * 60})`);
}

const counters = {};
APIS.forEach((api) => {
  counters[api] = createResultCounters(api);
});

const thresholds = { };
APIS.forEach((api) => {
  thresholds[`${api}_system_fail`] = [{ threshold: 'count==0', abortOnFail: true }];
  thresholds[`${api}_business_fail`] = [{ threshold: 'count==0', abortOnFail: true }];
  thresholds[`http_req_duration{name:${api}}`] = [{ threshold: `p(99)<${LIMITS.p99Ms}`, abortOnFail: true, delayAbortEval: '30s' }];
});

export const options = {
  scenarios: {
    ramp: {
      executor: 'ramping-arrival-rate',
      startRate: RATES[0],
      timeUnit: '1s',
      preAllocatedVUs: 30,
      maxVUs: 120,
      stages: rampStages(RATES, STEP_SEC),
    },
  },
  thresholds: Object.assign(thresholds, stepMetricRegistrations(APIS, RATES.length)),
  summaryTrendStats: TREND_STATS,
  setupTimeout: '120s',
};

export function setup() {
  return prepareCashbackTokens({
    baseUrl: BASE_URL,
    userCount: USERS,
    userStart: USER_START,
    ownerCount: 0,
    password: requiredEnv('LOAD_PASSWORD'),
  });
}

export default function (tokens) {
  const seq = exec.scenario.iterationInTest;
  const api = MIX[seq % MIX.length];
  const step = String(stepOf(Date.now() - exec.scenario.startTime, STEP_SEC, RATES.length));
  const tags = { step };
  const token = tokens.users[seq % tokens.users.length];
  const res = http.get(`${BASE_URL}${PATHS[api]}`, jsonParams(api, token, null, tags));
  record(counters[api], res, res.status === 200 && jsonField(res, 'success') === true, tags);
}

export function handleSummary(data) {
  return buildLimitSummary(data, {
    run: RUN,
    description: `배포 서버 조회 시험(S2): 도착률 ${RATES[0]}~${RATES[RATES.length - 1]}건/초, 단계 ${STEP_SEC}초. 요약:월 한도:적립 내역:공지:규칙 = 4:2:2:1:1.`,
    focus: '중점: 업무 실패·시스템 실패 0건, 단계별 p99 3초. 쓰기 없음.',
    apis: APIS,
    rates: RATES,
    stepSec: STEP_SEC,
    shares: SHARES,
    users: USERS,
    amount: 0,
    rounds: 1,
    outDir: __ENV.OUT_DIR || `build/k6-practice/${RUN}`,
    round: Number(__ENV.ROUND || 1),
  });
}
