import http from 'k6/http';
import exec from 'k6/execution';
import { Counter } from 'k6/metrics';
import { prepareTokens } from './auth.js';
import { jsonField, jsonParams, requiredEnv, uuidv4 } from './request.js';
import { buildSummary } from './summary.js';
import { createResultCounters, record } from './tags.js';
import { commonThresholds, TREND_STATS } from './thresholds.js';

// 지갑 시나리오 공통 틀. 한 번의 반복 = 지갑 조회 → 충전 → 환불(충전이 성공했을 때만).
// 충전과 환불 금액이 같아 지갑 잔액은 반복 전후로 그대로다. 같은 틀로 이용자를 나누는 방식(WK1)과 한 지갑에 몰리는 방식(WK2)을 만든다.
//
// 시스템 실패: 5xx, 시간 초과(status 0), 그리고 지갑이 트랜잭션 3초 초과로 돌려주는 408(WAL-011).
// 락 대기 초과 503(WAL-010)과 408(WAL-011)은 건수를 따로 세어 결과 JSON의 timeouts 에 남긴다.
// 월 충전 한도(1,000,000원)는 환불해도 복원되지 않으므로 반복마다 충전하는 금액 합계가 한도 안에 들어야 한다.

const DOMAIN = 'wallet';
const GROUP = 'WK';
const APIS = ['wallet_get', 'charge', 'refund'];
const PROFILES = {
  smoke: { kind: 'users', users: 1, iterations: 1, dir: null },
  small: { kind: 'users', users: 5, iterations: 5, dir: null },
  stress: { kind: 'users', users: 100, iterations: 30, dir: 'stress' },
  measure: { kind: 'arrival', users: 100, rate: 50, durationSec: 60, dir: 'measure' },
};

const lockTimeouts = new Counter('wal010_lock_timeout');
const txTimeouts = new Counter('wal011_tx_timeout');

function recordWallet(counters, res, succeeded) {
  const code = jsonField(res, 'code');
  if (res.status === 503 && code === 'WAL-010') {
    lockTimeouts.add(1);
  }
  if (res.status === 408) {
    if (code === 'WAL-011') {
      txTimeouts.add(1);
    }
    counters.systemFail.add(1);
    return;
  }
  record(counters, res, succeeded);
}

export function walletScenario({ run, hot, defaultAmount, description }) {
  const baseUrl = __ENV.BASE_URL || 'http://localhost:8080';
  const profileName = __ENV.PROFILE || 'smoke';
  const userStart = Number(__ENV.USER_START || 1);
  const amount = Number(__ENV.AMOUNT || defaultAmount);
  const round = Number(__ENV.ROUND || 1);
  const rounds = Number(__ENV.ROUNDS || 3);
  const profile = PROFILES[profileName];
  if (!profile) {
    throw new Error(`알 수 없는 PROFILE: ${profileName} (${Object.keys(PROFILES).join(', ')} 중 하나)`);
  }
  const isArrival = profile.kind === 'arrival';
  // 몰림 방식은 이용자 1명(한 지갑)의 토큰만 쓴다. VU(동시 요청 수)는 프로필 그대로다.
  const tokenUsers = hot ? 1 : profile.users;
  const plannedIterations = isArrival ? profile.rate * profile.durationSec : profile.users * profile.iterations;
  const counters = {
    wallet_get: createResultCounters('wallet_get'),
    charge: createResultCounters('charge'),
    refund: createResultCounters('refund'),
  };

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

  const options = {
    scenarios: { wallet: scenarioOptions() },
    thresholds: commonThresholds(APIS, { checkDropped: isArrival }),
    summaryTrendStats: TREND_STATS,
    setupTimeout: '180s',
  };

  function setup() {
    return prepareTokens({
      baseUrl,
      userCount: tokenUsers,
      userStart,
      ownerCount: 0,
      password: requiredEnv('LOAD_PASSWORD'),
    });
  }

  function pickToken(tokens) {
    if (hot) {
      return tokens.users[0];
    }
    return isArrival ? tokens.users[exec.scenario.iterationInTest % tokens.users.length] : tokens.users[__VU - 1];
  }

  function iteration(tokens) {
    const token = pickToken(tokens);

    const got = http.get(`${baseUrl}/api/wallet`, jsonParams('wallet_get', token));
    recordWallet(counters.wallet_get, got, got.status === 200);

    const charged = http.post(
      `${baseUrl}/api/wallet/charges`,
      JSON.stringify({ amount }),
      jsonParams('charge', token, { 'Idempotency-Key': uuidv4() })
    );
    const chargeOk = charged.status === 200;
    recordWallet(counters.charge, charged, chargeOk);
    if (!chargeOk) {
      return;
    }

    const refunded = http.post(
      `${baseUrl}/api/wallet/refunds`,
      JSON.stringify({ amount }),
      jsonParams('refund', token, { 'Idempotency-Key': uuidv4() })
    );
    recordWallet(counters.refund, refunded, refunded.status === 200);
  }

  function describe() {
    const common = { users: profile.users, tokenUsers, amount, variant: '', round, rounds };
    if (isArrival) {
      return {
        label: `a${profile.rate}x${profile.durationSec}-r${round}`,
        description: `${description} 반복(조회·충전·환불)의 도착률을 고정하고 응답과 상관없이 새 반복을 시작하는 측정 실행.`,
        focus: '중점: 정해진 사용량에서 p99 3초 이하, 목표 반복을 모두 시작함(시작하지 못한 요청 0건), 시스템 실패(5xx·408) 0건.',
        conditions: { ...common, iterations: plannedIterations, targetIterationsPerSec: profile.rate, durationSec: profile.durationSec },
        load: {
          executor: 'constant-arrival-rate',
          targetRps: profile.rate,
          durationSec: profile.durationSec,
          plannedRequests: plannedIterations,
        },
      };
    }
    return {
      label: `u${profile.users}x${profile.iterations}-r${round}`,
      description: `${description} 이용자(VU) N명이 각자 반복(조회·충전·환불)을 연속으로 보내는 스트레스 실행.`,
      focus: '중점: 동시 요청 수를 고정했을 때의 응답 시간(p50·p95·p99)과 시스템 실패(5xx·408), WAL-010·011 건수.',
      conditions: { ...common, iterations: profile.iterations },
      load: null,
    };
  }

  function handleSummary(data) {
    const outDir = profile.dir ? `docs/perf/data/${DOMAIN}/${GROUP}/${run}/${profile.dir}` : `build/k6-practice/${run}`;
    const result = buildSummary(data, { run, apis: APIS, outDir, ...describe() });
    const file = Object.keys(result).find((k) => k !== 'stdout');
    if (file) {
      const report = JSON.parse(result[file]);
      report.timeouts = {
        'WAL-010': data.metrics.wal010_lock_timeout ? data.metrics.wal010_lock_timeout.values.count : 0,
        'WAL-011': data.metrics.wal011_tx_timeout ? data.metrics.wal011_tx_timeout.values.count : 0,
      };
      result[file] = JSON.stringify(report, null, 2);
      result.stdout += `  지갑 시간 초과: WAL-010(락 대기) ${report.timeouts['WAL-010']}건, WAL-011(트랜잭션) ${report.timeouts['WAL-011']}건\n`;
    }
    return result;
  }

  return { options, setup, iteration, handleSummary };
}
