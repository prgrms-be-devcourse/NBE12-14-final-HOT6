import http from 'k6/http';
import exec from 'k6/execution';
import { Gauge } from 'k6/metrics';
import { prepareTokens } from '../lib/auth.js';
import { jsonParams, requiredEnv } from '../lib/request.js';
import { buildSummary } from '../lib/summary.js';
import { createResultCounters, record } from '../lib/tags.js';
import { LIMITS, TREND_STATS } from '../lib/thresholds.js';

// AU2: 메일 서버가 느릴 때 지갑 조회와 '인증번호 받기'(가입)의 응답 시간. 로컬 백엔드 + 가짜 메일 서버 전용.
//
// 1) 가짜 메일 서버: python3 k6/fake-smtp.py --delay 5      (비교용 빠른 메일은 --delay 0)
// 2) 백엔드는 가짜 메일 서버를 보게 띄운다. 명령행 값이 .env 보다 우선해 실제 계정을 쓰지 않는다.
//    ./gradlew bootRun --args='--spring.mail.host=127.0.0.1 --spring.mail.port=2525
//      --spring.mail.username=w7@load.local --spring.mail.password=dummy
//      --spring.mail.properties.mail.smtp.starttls.enable=false
//      --spring.mail.properties.mail.smtp.starttls.required=false'
// 3) 끝난 뒤 정리: delete from signup_email_code where email like 'w7-%@load.local';
const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';
const SMTP_STATS_URL = __ENV.SMTP_STATS_URL || 'http://127.0.0.1:2526/stats';
const PROFILE = __ENV.PROFILE || 'smoke';
const USER_START = Number(__ENV.USER_START || 1);
const ROUND = Number(__ENV.ROUND || 1);
const ROUNDS = Number(__ENV.ROUNDS || 3);
const VARIANT = __ENV.VARIANT || ''; // 백엔드 설정을 바꿔 재는 비교 실행의 이름(예: osiv-off)

const PROFILES = {
  smoke: { users: 1, walletRate: 1, mailRate: 1, durationSec: 5, dir: null },
  measure: { users: 100, walletRate: 50, mailRate: 5, durationSec: 60, dir: 'measure' },
};
const profile = PROFILES[PROFILE];
if (!profile) {
  throw new Error(`알 수 없는 PROFILE: ${PROFILE} (${Object.keys(PROFILES).join(', ')} 중 하나)`);
}
const WALLET_RATE = Number(__ENV.WALLET_RATE || profile.walletRate);
const MAIL_RATE = Number(__ENV.MAIL_RATE || profile.mailRate);
const DURATION_SEC = profile.durationSec;

const DOMAIN = 'auth';
const GROUP = 'AU';
const RUN = 'AU2-mail-slow';
const MAIL = 'signup_code';
const WALLET = 'wallet';
const APIS = [MAIL, WALLET]; // 마지막 항목(wallet)이 결과 JSON 의 최상위 counts·latencyMs 가 된다

const counters = { [MAIL]: createResultCounters(MAIL), [WALLET]: createResultCounters(WALLET) };
const mailDelay = new Gauge('mail_delay_sec'); // 가짜 메일 서버의 지연. 결과 파일에 적는다

function arrival(rate, vus, fn) {
  return {
    executor: 'constant-arrival-rate',
    rate,
    timeUnit: '1s',
    duration: `${DURATION_SEC}s`,
    preAllocatedVUs: vus,
    maxVUs: vus * 4,
    exec: fn,
  };
}

export const options = {
  scenarios: {
    wallet: arrival(WALLET_RATE, 100, 'readWallet'),
    mail: arrival(MAIL_RATE, 50, 'requestCode'),
  },
  // 합격 기준: 지갑 조회 p99 3초와 두 API 의 시스템 실패 0건. 인증번호 받기의 응답 시간은 메일 지연을 포함하므로 기록만 한다.
  thresholds: {
    [`http_req_duration{name:${WALLET}}`]: [`p(99)<${LIMITS.p99Ms}`],
    [`http_req_duration{name:${MAIL}}`]: ['max>=0'], // 결과에 값이 나오게 등록만 한다
    [`${WALLET}_system_fail`]: ['count==0'],
    [`${MAIL}_system_fail`]: ['count==0'],
    dropped_iterations: ['count==0'],
  },
  summaryTrendStats: TREND_STATS,
  setupTimeout: '180s',
};

function requireLocal(url) {
  if (!/^http:\/\/(localhost|127\.0\.0\.1|\[::1\])(:\d+)?(\/.*)?$/.test(url)) {
    throw new Error(`로컬에서만 실행합니다: ${url}`);
  }
}

function smtpStats() {
  const res = http.get(SMTP_STATS_URL, { tags: { name: 'smtp_stats' }, timeout: '3s' });
  if (res.status !== 200) {
    throw new Error(`가짜 메일 서버(${SMTP_STATS_URL})가 없습니다. python3 k6/fake-smtp.py 를 먼저 실행하세요.`);
  }
  return res.json();
}

function sendCode(email, name) {
  return http.post(`${BASE_URL}/api/users/signup/code`, JSON.stringify({ email }), jsonParams(name, null, null));
}

export function setup() {
  requireLocal(BASE_URL);
  requireLocal(SMTP_STATS_URL);
  const before = smtpStats();
  mailDelay.add(before.delaySeconds);
  const runId = Date.now().toString(36);
  // 백엔드가 가짜 메일 서버를 보는지 한 통으로 확인한다. 아니면 부하를 시작하지 않는다.
  const res = sendCode(`w7-${runId}-check@load.local`, 'precheck');
  const after = smtpStats();
  if (res.status !== 200 || after.received <= before.received) {
    throw new Error(`백엔드의 메일이 가짜 메일 서버로 오지 않았습니다(응답 ${res.status}). 백엔드 실행 옵션을 확인하세요.`);
  }
  const tokens = prepareTokens({
    baseUrl: BASE_URL,
    userCount: profile.users,
    userStart: USER_START,
    ownerCount: 0,
    password: requiredEnv('LOAD_PASSWORD'),
  });
  return { users: tokens.users, runId };
}

export function readWallet(data) {
  const token = data.users[exec.scenario.iterationInTest % data.users.length];
  const res = http.get(`${BASE_URL}/api/wallet`, jsonParams(WALLET, token));
  record(counters[WALLET], res, res.status === 200);
}

// 요청마다 새 이메일을 써서 1분 재요청 제한(AUTH-012)에 걸리지 않게 한다.
export function requestCode(data) {
  const res = sendCode(`w7-${data.runId}-${exec.scenario.iterationInTest}@load.local`, MAIL);
  record(counters[MAIL], res, res.status === 200);
}

export function handleSummary(data) {
  const gauge = data.metrics.mail_delay_sec;
  const delay = gauge ? (gauge.values || gauge).value : '미기록';
  const outDir = profile.dir ? `docs/perf/data/${DOMAIN}/${GROUP}/${RUN}/${profile.dir}` : `build/k6-practice/${RUN}`;
  const planned = (WALLET_RATE + MAIL_RATE) * DURATION_SEC;
  return withoutMailLatency(buildSummary(data, {
    run: RUN,
    apis: APIS,
    outDir,
    label: `d${delay}${VARIANT ? `-${VARIANT}` : ''}-w${WALLET_RATE}-m${MAIL_RATE}x${DURATION_SEC}-r${ROUND}`,
    description: `메일 한 통에 ${delay}초가 걸리는 가짜 메일 서버에서, 지갑 조회와 가입 인증번호 받기를 함께 보내는 측정 실행.`,
    focus: '중점: 지갑 조회 p99 3초 이하, 두 API 의 시스템 실패 0건. 인증번호 받기의 응답 시간은 메일 지연을 포함해 기록만 한다.',
    conditions: {
      users: profile.users,
      variant: `메일 지연 ${delay}초${VARIANT ? `, ${VARIANT}` : ''}`,
      walletRps: WALLET_RATE,
      mailRps: MAIL_RATE,
      durationSec: DURATION_SEC,
      round: ROUND,
      rounds: ROUNDS,
    },
    load: {
      executor: 'constant-arrival-rate',
      targetRps: WALLET_RATE + MAIL_RATE,
      durationSec: DURATION_SEC,
      plannedRequests: planned,
    },
  }));
}

// 공통 요약은 모든 API 에 p99 3초를 적용한다. 인증번호 받기의 응답 시간은 메일 지연이 들어가므로 합격 판정을 다시 한다.
function withoutMailLatency(output) {
  const file = Object.keys(output).find((key) => key !== 'stdout');
  if (!file) {
    return output;
  }
  const report = JSON.parse(output[file]);
  const wallet = report.groups[WALLET].verdict;
  const mail = report.groups[MAIL].verdict;
  const passed = wallet.latencyOk && wallet.systemFailOk && mail.systemFailOk && report.load.targetMet;
  report.verdict = { passed, note: '인증번호 받기의 응답 시간은 합격 기준에서 뺐다' };
  output[file] = JSON.stringify(report, null, 2);
  output.stdout = output.stdout.replace(/합격 판정: \S+/, `합격 판정(인증번호 받기 응답 시간 제외): ${passed ? '합격' : '불합격'}`);
  return output;
}
