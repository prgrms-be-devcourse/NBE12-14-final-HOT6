import http from 'k6/http';
import { Counter } from 'k6/metrics';
import { prepareCashbackTokens } from '../lib/auth-cashback.js';
import { environmentInfo, round2, timestamp } from '../lib/report.js';
import { requiredEnv } from '../lib/request.js';

// 배포 서버 SSE 연결 유지 시험(S3). 연결을 N개까지 늘려 일정 시간 붙들고 있다가 끊는다. 쓰기 없음.
// k6 의 http.get 은 응답이 끝나야 돌아오므로, 유지 시간만큼 timeout 을 걸고 "시간 초과로 끝남 = 끝까지 붙들고 있었음"으로 센다.
// 서버가 먼저 끊으면(5분 제한 등) 200 으로 끝나므로 유지 시간보다 짧게 끝난 연결은 끊김으로 센다.
// SSE 응답 시간은 연결 유지 시간이라 p99 3초 기준을 적용하지 않는다. 연결 성공·끊김·거절만 본다.
const DOMAIN = 'cashback';
const GROUP = 'D3';
const RUN = 'D3-deploy-sse';
const MAX_CONNECTIONS = 200;

const BASE_URL = requiredEnv('BASE_URL');
const USERS = Number(__ENV.USERS || 10);
const USER_START = Number(__ENV.USER_START || 1);
const CONNECTIONS = Number(__ENV.CONNECTIONS || 50);
const RAMP_SEC = Number(__ENV.RAMP_SEC || 60);
const HOLD_SEC = Number(__ENV.HOLD_SEC || 120);
const CYCLE_SEC = Number(__ENV.CYCLE_SEC || 60);
if (CONNECTIONS > MAX_CONNECTIONS) {
  throw new Error(`연결 수 상한(${MAX_CONNECTIONS})을 넘습니다.`);
}

const held = new Counter('sse_held');
const dropped = new Counter('sse_dropped');
const rejected = new Counter('sse_rejected');
const failed = new Counter('sse_connect_fail');

export const options = {
  scenarios: {
    hold: {
      executor: 'ramping-vus',
      startVUs: 0,
      stages: [
        { target: CONNECTIONS, duration: `${RAMP_SEC}s` },
        { target: CONNECTIONS, duration: `${HOLD_SEC}s` },
        { target: 0, duration: '5s' },
      ],
      gracefulRampDown: `${CYCLE_SEC + 10}s`,
      gracefulStop: `${CYCLE_SEC + 10}s`,
    },
  },
  thresholds: {
    sse_rejected: [{ threshold: 'count==0', abortOnFail: true }],
    sse_connect_fail: [{ threshold: 'count==0', abortOnFail: true }],
  },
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

// 한 번의 반복 = 연결 하나를 CYCLE_SEC 동안 붙들기. 끝나면 같은 VU가 다시 연결한다(연결 수는 VU 수로 유지).
export default function (tokens) {
  const token = tokens.users[(__VU - 1) % tokens.users.length];
  const started = Date.now();
  const res = http.get(`${BASE_URL}/api/cashback/status/stream`, {
    headers: { Accept: 'text/event-stream', Authorization: `Bearer ${token}` },
    timeout: `${CYCLE_SEC}s`,
    tags: { name: 'sse' },
  });
  const heldMs = Date.now() - started;
  if (res.status === 0 && res.error_code === 1050) {
    held.add(1);
  } else if (res.status === 200 && heldMs >= CYCLE_SEC * 1000 - 500) {
    held.add(1);
  } else if (res.status === 200) {
    dropped.add(1);
  } else if (res.status >= 400 && res.status < 500) {
    rejected.add(1);
  } else {
    failed.add(1);
  }
}

function count(data, name) {
  const m = data.metrics[name];
  return m ? (m.values || m).count || 0 : 0;
}

export function handleSummary(data) {
  const report = {
    scenario: RUN,
    label: `sse-c${CONNECTIONS}`,
    description: `배포 서버 SSE 시험(S3): 연결 ${CONNECTIONS}개를 ${RAMP_SEC}초에 걸쳐 늘리고 ${HOLD_SEC}초 유지, 연결 1회 ${CYCLE_SEC}초씩 붙들기.`,
    focus: '중점: 연결 거절·연결 실패 0건, 끊김(서버가 먼저 끊은 연결) 수. 응답 시간 기준은 적용하지 않음.',
    environment: environmentInfo(),
    conditions: { users: USERS, connections: CONNECTIONS, rampSec: RAMP_SEC, holdSec: HOLD_SEC, cycleSec: CYCLE_SEC },
    wallMs: round2((data.state && data.state.testRunDurationMs) || 0),
    counts: {
      HELD: count(data, 'sse_held'),
      DROPPED: count(data, 'sse_dropped'),
      REJECTED: count(data, 'sse_rejected'),
      CONNECT_FAIL: count(data, 'sse_connect_fail'),
    },
  };
  const file = `${__ENV.OUT_DIR || `build/k6-practice/${RUN}`}/${timestamp(new Date())}-${report.label}.json`;
  return {
    [file]: JSON.stringify(report, null, 2),
    stdout: `\n[${RUN}] 연결 ${CONNECTIONS}개: 유지 ${report.counts.HELD} / 끊김 ${report.counts.DROPPED} / 거절 ${report.counts.REJECTED} / 연결 실패 ${report.counts.CONNECT_FAIL}\n  저장: ${file}\n`,
  };
}
