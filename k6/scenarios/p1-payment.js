import http from 'k6/http';
import { Counter } from 'k6/metrics';
import { prepareTokens } from '../lib/auth.js';
import { addToReport, optionalCount, reconcile, snapshotUsers } from '../lib/ledger.js';
import { counterValue } from '../lib/report.js';
import { jsonField, jsonParams, requiredEnv, uuidv4 } from '../lib/request.js';
import { buildSummary } from '../lib/summary.js';
import { createResultCounters, record } from '../lib/tags.js';
import { commonThresholds, TREND_STATS } from '../lib/thresholds.js';

// P1-throughput (결제 도메인): 점주가 QR을 만들고 이용자가 결제하는 흐름을 이용자 N명이 각자 연속 반복한다.
// 팀 공통 구조(R1-payment)와 같은 라이브러리를 쓰고, 결제 담당 쪽의 차이는 아래 세 가지다.
//   1) 점주·가맹점 1곳(OWNERS 기본 1)과 결제 금액 1,000원 고정: 개선 전후를 같은 조건으로 비교한다
//   2) 실행 뒤 이용자별 원장 대사(lib/ledger.js)로 checks.invariantsOk 를 채운다
//   3) 결과는 docs/perf/data/payment/P1-throughput/measure/ 에 저장한다
//
// 실행(저장소 루트, 로컬 서버·로컬 DB 전용). 계정은 README 의 시드 스크립트로 먼저 만든다.
//   bash k6/run.sh k6/scenarios/p1-payment.js -e PROFILE=full -e ROUND=1     (예열은 -e ROUND=0)
const DOMAIN = 'payment';
const RUN = 'P1-throughput';
const APIS = ['qr_create', 'pay'];
const PROFILES = {
  smoke: { users: 1, iterations: 1 },
  small: { users: 5, iterations: 5 },
  full: { users: 100, iterations: 30 },
};

const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';
const PROFILE = __ENV.PROFILE || 'smoke';
const AMOUNT = Number(__ENV.AMOUNT || 1000);
const OWNERS = Number(__ENV.OWNERS || 1);
const ROUND = Number(__ENV.ROUND || 1);
const ROUNDS = Number(__ENV.ROUNDS || 3);
const PIN = requiredEnv('LOAD_PIN');

const profile = PROFILES[PROFILE];
if (!profile) {
  throw new Error(`알 수 없는 PROFILE: ${PROFILE} (smoke, small, full 중 하나)`);
}
const ownerCount = Math.min(OWNERS, profile.users);

const qr = createResultCounters('qr_create');
const pay = createResultCounters('pay');
// 원장 대사 결과. teardown 에서 채운다
const ledgerMismatch = new Counter('ledger_mismatch_users');
const serverCompleted = new Counter('server_completed_total');

export const options = {
  scenarios: {
    payment: {
      executor: 'per-vu-iterations',
      vus: profile.users,
      iterations: profile.iterations,
      maxDuration: '20m',
    },
  },
  thresholds: Object.assign({}, commonThresholds(APIS), { ledger_mismatch_users: ['count==0'] }),
  summaryTrendStats: TREND_STATS,
  setupTimeout: '300s',
  teardownTimeout: '120s',
};

export function setup() {
  const tokens = prepareTokens({
    baseUrl: BASE_URL,
    userCount: profile.users,
    ownerCount,
    password: requiredEnv('LOAD_PASSWORD'),
  });
  // 대사의 시작 값. 잔액이 모자라면 잔액 부족 응답이 업무 실패로 섞이므로 시작 전에 멈춘다
  const before = snapshotUsers(BASE_URL, tokens.users);
  const needed = profile.iterations * AMOUNT;
  const short = before.findIndex((s) => s.balance < needed);
  if (short >= 0) {
    throw new Error(
      `이용자 ${short + 1}번 잔액 ${before[short].balance}원이 필요한 ${needed}원보다 적습니다. 시드 스크립트로 계정을 새로 만드세요.`
    );
  }
  return Object.assign({}, tokens, { before });
}

export default function (data) {
  const userToken = data.users[__VU - 1];
  const ownerToken = data.owners[(__VU - 1) % data.owners.length];

  // 1) 점주가 QR을 만든다(3분 안에 결제해야 하므로 결제 직전에 만든다)
  const qrRes = http.post(
    `${BASE_URL}/api/merchants/me/qr/dynamic`,
    JSON.stringify({ amount: AMOUNT }),
    jsonParams('qr_create', ownerToken)
  );
  const qrToken = qrRes.status === 201 ? jsonField(qrRes, 'data.token') : null;
  record(qr, qrRes, qrToken !== null);
  if (qrToken === null) {
    return;
  }

  // 2) 이용자가 결제한다(요청마다 새 멱등키)
  const payRes = http.post(
    `${BASE_URL}/api/payments`,
    JSON.stringify({ qrToken, cashbackUsed: 0, pin: PIN }),
    jsonParams('pay', userToken, { 'Idempotency-Key': uuidv4() })
  );
  record(pay, payRes, payRes.status === 200 && jsonField(payRes, 'data.status') === 'COMPLETED');
}

// 원장 대사: 부하가 끝난 뒤 서버 기록을 다시 읽어 시작 값과 비교한다
export function teardown(data) {
  const result = reconcile(BASE_URL, data.users, data.before, AMOUNT);
  ledgerMismatch.add(result.mismatchedUsers);
  serverCompleted.add(result.serverCompleted);
}

export function handleSummary(data) {
  const mismatched = optionalCount(data, 'ledger_mismatch_users');
  const server = optionalCount(data, 'server_completed_total');
  const client = counterValue(data, 'pay_completed');
  const reconciled = mismatched !== null && server !== null;
  const invariantsOk = reconciled
    ? mismatched === 0 && server === client
    : '측정하지 않음 (원장 대사가 실행되지 않음)';

  const output = buildSummary(data, {
    run: RUN,
    description:
      `점주 ${ownerCount}명(가맹점 ${ownerCount}곳)이 QR을 만들고 이용자가 결제하는 흐름을 이용자 N명이 각자 연속 반복하는 테스트. ` +
      `결제 금액 ${AMOUNT}원 고정.`,
    focus:
      '중점: 부하 속 응답 시간(p50·p95·p99)과 지속 처리량, 시스템 실패 0건, 그리고 끝난 뒤 이용자별 원장 대사(잔액 감소 = 완료 결제 수 × 금액).',
    users: profile.users,
    iterations: profile.iterations,
    amount: AMOUNT,
    rounds: ROUNDS,
    apis: APIS,
    outDir: `docs/perf/data/${DOMAIN}/${RUN}/measure`,
    round: ROUND,
  });

  return addToReport(output, {
    conditions: { owners: ownerCount },
    checks: {
      invariantsOk,
      ledgerMismatchUsers: mismatched,
      serverCompletedTotal: server,
      clientCompletedTotal: client,
    },
    consoleLine: reconciled
      ? `  원장 대사: 잔액 불일치 이용자 ${mismatched}명, 서버 완료 ${server} / 클라이언트 완료 ${client} → ${invariantsOk ? '일치' : '불일치'}`
      : '  원장 대사: 실행되지 않음',
  });
}
