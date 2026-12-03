import http from 'k6/http';
import { jsonParams } from './request.js';
import { createResultCounters, record } from './tags.js';

// 지갑 홈 화면이 열릴 때 부르는 조회 4개. 브라우저처럼 한꺼번에 보낸다.
// 마지막 항목(wallet)이 결과 JSON 의 최상위 counts·latencyMs 가 된다.
const CALLS = [
  { name: 'notices_home', path: '/api/notices/home' },
  { name: 'monthly_limit', path: '/api/cashback/monthly-limit' },
  { name: 'cashback_summary', path: '/api/cashback/summary' },
  { name: 'wallet', path: '/api/wallet' },
];

export const DOMAIN = 'wallet';
export const GROUP = 'WK';
export const RUN = 'WK3-wallet-home';
export const APIS = CALLS.map((call) => call.name);

const counters = {};
APIS.forEach((name) => {
  counters[name] = createResultCounters(name);
});

export function openWalletHome(baseUrl, token, tags) {
  const responses = http.batch(
    CALLS.map((call) => ['GET', `${baseUrl}${call.path}`, null, jsonParams(call.name, token, null, tags)])
  );
  responses.forEach((res, i) => {
    record(counters[CALLS[i].name], res, res.status === 200, tags);
  });
}
