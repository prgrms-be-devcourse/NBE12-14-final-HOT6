import http from 'k6/http';
import { jsonField, jsonParams, requiredEnv } from '../lib/request.js';
import { environmentInfo, timestamp } from '../lib/report.js';

// 부하 측정(M1-payment) 뒤에 k6/sql/r4-shift.sql 로 결제 시각을 하루 앞으로 당긴 다음 실행한다.
// 운영자로 어제까지 일 정산을 실행하고, 어제를 대사해서 11종이 모두 일치하는지 본다.
// 부하 속에서 이용자 잔액·캐시백·점주 계좌 잔액이 원장과 맞는지는 대사 1~3번이 확인한다.
const RUN = 'R4-consistency';
const DOMAIN = 'reconciliation';
const NUMBER = 'R4';
const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';
const ADMIN_EMAIL = __ENV.ADMIN_EMAIL || 'admin@devpay.local';
const ROUND = Number(__ENV.ROUND || 1);

export const options = {
  scenarios: { verify: { executor: 'shared-iterations', vus: 1, iterations: 1, maxDuration: '10m' } },
};

function yesterday() {
  const now = new Date(Date.now() - 24 * 60 * 60 * 1000);
  const pad = (n) => String(n).padStart(2, '0');
  return `${now.getFullYear()}-${pad(now.getMonth() + 1)}-${pad(now.getDate())}`;
}

export default function () {}

// 결과 파일은 handleSummary 에서만 쓸 수 있고, VU 의 변수는 거기서 보이지 않는다. 그래서 확인 요청도 handleSummary 안에서 보낸다.
function verify() {
  const date = yesterday();
  const login = http.post(
    `${BASE_URL}/api/auth/login`,
    JSON.stringify({ email: ADMIN_EMAIL, password: requiredEnv('ADMIN_PASSWORD') }),
    jsonParams('admin_login')
  );
  const token = login.status === 200 ? jsonField(login, 'data.accessToken') : null;
  if (!token) {
    throw new Error(`운영자 로그인 실패: ${login.status}`);
  }

  const settle = http.post(`${BASE_URL}/api/admin/settlements/daily/run?date=${date}`, null, jsonParams('settle_run', token));
  const settleData = settle.status === 200 ? jsonField(settle, 'data') : null;

  const recon = http.post(
    `${BASE_URL}/api/admin/settlements/reconciliation/run?date=${date}`,
    null,
    jsonParams('recon_run', token)
  );
  const results = recon.status === 200 ? jsonField(recon, 'data') || [] : [];
  const notMatched = results.filter((r) => r.status !== 'MATCHED').map((r) => `${r.type}:${r.status}:${r.mismatchCount}`);

  const ok = settle.status === 200 && settleData && settleData.failed === 0 && results.length === 11 && notMatched.length === 0;
  const report = {
    scenario: RUN,
    label: `after-r${ROUND}`,
    description: '부하 측정 뒤 결제 시각을 어제로 당기고 일 정산과 대사 11종을 실행한 사후 정합성 확인.',
    focus: '중점: 부하 직후의 잔액·원장·정산이 대사 11종 모두 일치.',
    environment: environmentInfo(),
    conditions: { targetDate: date, round: ROUND },
    checks: {
      invariantsOk: ok,
      settleStatus: settle.status,
      settle: settleData,
      reconciliationTypes: results.length,
      reconciliationNotMatched: notMatched,
    },
  };
  return {
    report,
    line: `\n[${RUN}] ${date} 일 정산 ${JSON.stringify(settleData)}, 대사 ${results.length}종, 불일치 ${JSON.stringify(notMatched)} => ${ok ? '일치' : '불일치'}\n`,
  };
}

export function handleSummary() {
  const { report, line } = verify();
  const file = `docs/perf/data/${DOMAIN}/${NUMBER}/${RUN}/after/${timestamp(new Date())}-${report.label}.json`;
  return { [file]: JSON.stringify(report, null, 2), stdout: line };
}
