import http from 'k6/http';
import exec from 'k6/execution';
import { Counter } from 'k6/metrics';
import { prepareTokens } from '../lib/auth.js';
import { addToReport, optionalCount, reconcile, snapshotUsers } from '../lib/ledger.js';
import { counterValue } from '../lib/report.js';
import { jsonField, jsonParams, requiredEnv, uuidv4 } from '../lib/request.js';
import { buildSummary } from '../lib/summary.js';
import { createResultCounters, record } from '../lib/tags.js';
import { commonThresholds, TREND_STATS } from '../lib/thresholds.js';

// P1-throughput (결제 도메인): 점주가 QR을 만들고 이용자가 결제하는 흐름이다.
// 팀 공통 구조(R1-payment)와 같은 라이브러리를 쓰고, 결제 담당 쪽의 차이는 아래 세 가지다.
//   1) 점주·가맹점 1곳(OWNERS 기본 1)과 결제 금액 1,000원 고정: 개선 전후를 같은 조건으로 비교한다
//   2) 실행 뒤 이용자별 원장 대사(lib/ledger.js)로 checks.invariantsOk 를 채우고 합격 판정(verdict)에 더한다
//   3) 서버의 시간 제한 응답(PAY-004, PAY-005)을 코드로 따로 센다(checks.payTimeouts)
//
// 프로필(r1-payment.js 와 같은 구분)
//   smoke, small  동작 확인. 이용자마다 응답을 받으면 바로 다음 요청을 보낸다(닫힌 모델).
//                 결과는 저장소에 올리지 않는 build/k6-practice/ 에 남는다
//   measure       측정 실행. 응답과 상관없이 정해진 속도(50건/초, 60초, 총 3,000건)로 새 요청을 시작한다(열린 모델).
//                 서버가 느려지면 요청이 밀려 지연이 늘거나 시작하지 못한 요청(dropped_iterations)으로 드러난다.
//                 결과는 docs/perf/data/payment/P1-throughput/measure/
//   stress        스트레스 실행. 이용자 100명이 쉬지 않고 30건씩(닫힌 모델). 동시 100명일 때의 최대 처리량을 본다.
//                 결과는 docs/perf/data/payment/P1-throughput/stress/
//
// 실행(저장소 루트, 로컬 서버·로컬 DB 전용). 계정은 README 의 시드 스크립트로 먼저 만든다.
//   bash k6/run.sh k6/scenarios/p1-payment.js -e PROFILE=measure -e ROUND=1     (예열은 -e ROUND=0)
const DOMAIN = 'payment';
const RUN = 'P1-throughput';
const APIS = ['qr_create', 'pay'];
// dir: 결과 폴더(null 이면 연습 실행 폴더)
const PROFILES = {
  smoke: { users: 1, iterations: 1, dir: null },
  small: { users: 5, iterations: 5, dir: null },
  measure: { users: 100, arrivalRate: 50, durationSec: 60, dir: 'measure' },
  stress: { users: 100, iterations: 30, dir: 'stress' },
};

const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';
const PROFILE = __ENV.PROFILE || 'smoke';
const AMOUNT = Number(__ENV.AMOUNT || 1000);
const OWNERS = Number(__ENV.OWNERS || 1);
const USER_START = Number(__ENV.USER_START || 1);
const ROUND = Number(__ENV.ROUND || 1);
const ROUNDS = Number(__ENV.ROUNDS || 3);
const PIN = requiredEnv('LOAD_PIN');

const profile = PROFILES[PROFILE];
if (!profile) {
  throw new Error(`알 수 없는 PROFILE: ${PROFILE} (smoke, small, measure, stress 중 하나)`);
}

// measure 만 열린 모델이다. 정식 측정은 기본값으로 하고, 아래 환경 변수는 동작 확인용이다(바꾼 값은 결과 conditions 에 남는다)
const open = profile.arrivalRate !== undefined;
const users = open ? Number(__ENV.USERS || profile.users) : profile.users;
const arrivalRate = open ? Number(__ENV.ARRIVAL_RATE || profile.arrivalRate) : null;
const durationSec = open ? Number(__ENV.DURATION_SEC || profile.durationSec) : null;
// 요청을 보내는 데 쓸 수 있는 최대 VU(기본은 r1-payment.js 와 같은 이용자 수의 2배).
// 서버가 느려져 이 수를 넘기면 시작하지 못한 요청(dropped_iterations)이 생긴다
const maxVus = open ? Number(__ENV.MAX_VUS || users * 2) : null;
const plannedIterations = open ? arrivalRate * durationSec : users * profile.iterations;
const perUser = Math.ceil(plannedIterations / users);
const ownerCount = Math.min(OWNERS, users);

const qr = createResultCounters('qr_create');
const pay = createResultCounters('pay');
// 원장 대사 결과. teardown 에서 채운다
const ledgerMismatch = new Counter('ledger_mismatch_users');
const serverCompleted = new Counter('server_completed_total');
// 서버가 시간 제한으로 끊은 결제 응답을 코드로 따로 센다. 팀 공통 분류(tags.js)는 5xx 만 시스템 실패로 세므로
// 락 대기 초과(PAY-005, 503)는 시스템 실패에, 처리 시간 초과(PAY-004, 408)는 업무 실패에 섞여 들어간다
const payLockTimeout = new Counter('pay_lock_timeout');
const payTxTimeout = new Counter('pay_tx_timeout');

function countTimeout(res) {
  if (res.status === 200) {
    return;
  }
  const code = jsonField(res, 'code');
  if (code === 'PAY-005') {
    payLockTimeout.add(1);
  } else if (code === 'PAY-004') {
    payTxTimeout.add(1);
  }
}

export const options = {
  scenarios: {
    payment: open
      ? {
          executor: 'constant-arrival-rate',
          rate: arrivalRate,
          timeUnit: '1s',
          duration: `${durationSec}s`,
          preAllocatedVUs: users,
          maxVUs: maxVus,
        }
      : {
          executor: 'per-vu-iterations',
          vus: users,
          iterations: profile.iterations,
          maxDuration: '20m',
        },
  },
  // 열린 모델은 시작하지 못한 요청(dropped_iterations)이 0건이어야 한다. 원장 잔액이 어긋난 이용자도 0명이어야 한다
  thresholds: Object.assign({}, commonThresholds(APIS, { checkDropped: open }), {
    ledger_mismatch_users: ['count==0'],
  }),
  summaryTrendStats: TREND_STATS,
  setupTimeout: '300s',
  teardownTimeout: '120s',
};

export function setup() {
  const tokens = prepareTokens({
    baseUrl: BASE_URL,
    userCount: users,
    userStart: USER_START,
    ownerCount,
    password: requiredEnv('LOAD_PASSWORD'),
  });
  // 대사의 시작 값. 잔액이 모자라면 잔액 부족 응답이 업무 실패로 섞이므로 시작 전에 멈춘다
  const before = snapshotUsers(BASE_URL, tokens.users);
  const needed = perUser * AMOUNT;
  const short = before.findIndex((s) => s.balance < needed);
  if (short >= 0) {
    throw new Error(
      `이용자 ${short + 1}번 잔액 ${before[short].balance}원이 필요한 ${needed}원보다 적습니다. 시드 스크립트로 계정을 새로 만드세요.`
    );
  }
  return Object.assign({}, tokens, { before });
}

export default function (data) {
  // 닫힌 모델은 VU 하나가 이용자 한 명이다. 열린 모델은 VU 와 무관하게 요청 순번대로 이용자가 돌아가며 결제한다
  const seq = exec.scenario.iterationInTest;
  const userToken = open ? data.users[seq % data.users.length] : data.users[__VU - 1];
  const ownerToken = open ? data.owners[seq % data.owners.length] : data.owners[(__VU - 1) % data.owners.length];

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
  countTimeout(payRes);
}

// 원장 대사: 부하가 끝난 뒤 서버 기록을 다시 읽어 시작 값과 비교한다
export function teardown(data) {
  const result = reconcile(BASE_URL, data.users, data.before, AMOUNT);
  ledgerMismatch.add(result.mismatchedUsers);
  serverCompleted.add(result.serverCompleted);
}

// 결과 파일의 label·설명·조건. 형식은 r1-payment.js 와 같고 결제 담당 쪽 항목(owners, profile, maxVUs)을 더한다
function describe() {
  const owners = `점주 ${ownerCount}명(가맹점 ${ownerCount}곳)`;
  if (open) {
    return {
      label: `a${arrivalRate}x${durationSec}-r${ROUND}`,
      description:
        `${owners}이 QR을 만들고 이용자가 결제하는 흐름을, 응답과 상관없이 초당 ${arrivalRate}건의 속도로 ${durationSec}초 동안 시작하는 테스트(이용자 ${users}명이 돌아가며 요청). ` +
        `결제 금액 ${AMOUNT}원 고정.`,
      focus:
        '중점: 정해진 속도로 요청이 들어올 때의 응답 시간(p50·p95·p99), 시작하지 못한 요청(dropped_iterations) 0건, 시스템 실패 0건, 그리고 끝난 뒤 이용자별 원장 대사(잔액 감소 = 완료 결제 수 × 금액).',
      conditions: {
        users,
        requests: plannedIterations,
        targetRps: arrivalRate,
        durationSec,
        maxVUs: maxVus,
        amount: AMOUNT,
        variant: '',
        round: ROUND,
        rounds: ROUNDS,
        owners: ownerCount,
        profile: PROFILE,
      },
      load: {
        executor: 'constant-arrival-rate',
        targetRps: arrivalRate,
        durationSec,
        plannedRequests: plannedIterations,
      },
    };
  }
  return {
    label: `u${users}x${profile.iterations}-r${ROUND}`,
    description:
      `${owners}이 QR을 만들고 이용자가 결제하는 흐름을 이용자 N명이 각자 연속 반복하는 테스트. ` +
      `결제 금액 ${AMOUNT}원 고정.`,
    focus:
      '중점: 부하 속 응답 시간(p50·p95·p99)과 지속 처리량, 시스템 실패 0건, 그리고 끝난 뒤 이용자별 원장 대사(잔액 감소 = 완료 결제 수 × 금액).',
    conditions: {
      users,
      iterations: profile.iterations,
      amount: AMOUNT,
      variant: '',
      round: ROUND,
      rounds: ROUNDS,
      owners: ownerCount,
      profile: PROFILE,
    },
    load: null,
  };
}

export function handleSummary(data) {
  const mismatched = optionalCount(data, 'ledger_mismatch_users');
  const server = optionalCount(data, 'server_completed_total');
  const client = counterValue(data, 'pay_completed');
  const reconciled = mismatched !== null && server !== null;
  const invariantsOk = reconciled
    ? mismatched === 0 && server === client
    : '측정하지 않음 (원장 대사가 실행되지 않음)';
  const lockTimeouts = counterValue(data, 'pay_lock_timeout');
  const txTimeouts = counterValue(data, 'pay_tx_timeout');
  const outDir = profile.dir ? `docs/perf/data/${DOMAIN}/${RUN}/${profile.dir}` : `build/k6-practice/${RUN}`;

  const output = buildSummary(data, { run: RUN, apis: APIS, outDir, ...describe() });

  return addToReport(output, (report) => {
    const groups = Object.keys(report.groups).map((api) => report.groups[api]);
    const latencyOk = groups.every((g) => g.verdict.latencyOk);
    const systemFailOk = groups.every((g) => g.verdict.systemFailOk);
    // 시작하지 못한 요청은 공통 라이브러리가 report.load 에 센다. 닫힌 모델은 요청을 건너뛰지 않으므로 해당 없음이다
    const allStartedOk = report.load ? report.load.targetMet : null;
    const ledgerOk = invariantsOk === true;
    // 공통 verdict.passed(지연, 시스템 실패, 시작 못 한 요청)에 원장 대사를 더해 종합을 다시 정한다
    const passed = report.verdict.passed && ledgerOk;

    return {
      checks: {
        invariantsOk,
        ledgerMismatchUsers: mismatched,
        serverCompletedTotal: server,
        clientCompletedTotal: client,
        // 서버의 시간 제한 응답. 락 대기 초과는 시스템 실패에, 처리 시간 초과는 업무 실패에 이미 포함된 건수다(시간 제한이 없던 개선 전은 0)
        payTimeouts: { lockWaitExceeded503: lockTimeouts, txTimeExceeded408: txTimeouts },
      },
      // 합격 판정: 응답 시간(p99, 표본이 모자라면 최대), 시스템 실패 0건, (열린 모델) 시작하지 못한 요청 0건, 원장 대사 일치
      verdict: {
        passed,
        latencyOk,
        systemFailOk,
        allStartedOk: allStartedOk === null ? '해당 없음' : allStartedOk,
        ledgerOk,
      },
      consoleLines: [
        `  서버 시간 제한 응답: 락 대기 초과(PAY-005, 시스템 실패에 포함) ${lockTimeouts}건, 처리 시간 초과(PAY-004, 업무 실패에 포함) ${txTimeouts}건`,
        reconciled
          ? `  원장 대사: 잔액 불일치 이용자 ${mismatched}명, 서버 완료 ${server} / 클라이언트 완료 ${client} → ${invariantsOk ? '일치' : '불일치'}`
          : '  원장 대사: 실행되지 않음',
        `  합격 판정: ${passed ? '합격' : '불합격'} (지연 ${latencyOk ? '통과' : '초과'}, 시스템 실패 ${systemFailOk ? '없음' : '있음'}, 시작 ${allStartedOk === null ? '해당 없음' : allStartedOk ? '전부' : '누락'}, 원장 ${ledgerOk ? '일치' : '불일치'})`,
      ],
    };
  });
}
