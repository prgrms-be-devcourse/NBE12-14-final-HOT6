import http from 'k6/http';
import { userEmail } from './auth.js';
import { jsonField, jsonParams } from './request.js';
import { createResultCounters, record } from './tags.js';

export const DOMAIN = 'auth';
export const GROUP = 'AU';
export const RUN = 'AU1-login';
export const API = 'login';
export const APIS = [API];

const counters = createResultCounters(API);

// 로그인은 BCrypt 비교로 서버 CPU 를 많이 쓴다. 배포 서버에 부하를 주지 않도록 이 PC 의 백엔드만 허용한다.
export function requireLocal(baseUrl) {
  if (!/^http:\/\/(localhost|127\.0\.0\.1|\[::1\])(:\d+)?$/.test(baseUrl)) {
    throw new Error(`로그인 부하는 로컬 백엔드에서만 실행합니다: ${baseUrl}`);
  }
}

function postLogin(baseUrl, index, password, name, tags) {
  return http.post(
    `${baseUrl}/api/auth/login`,
    JSON.stringify({ email: userEmail(index), password }),
    jsonParams(name, null, null, tags)
  );
}

// 부하 전에 한 번 로그인해 본다. 비밀번호가 틀린 채 전체 실행이 도는 것을 막는다.
export function checkAccount(baseUrl, index, password) {
  const res = postLogin(baseUrl, index, password, 'precheck');
  if (res.status !== 200) {
    throw new Error(`로그인 확인 실패 ${userEmail(index)}: ${res.status}`);
  }
}

// k6 는 반복이 끝날 때마다 쿠키를 비운다. 그래서 매번 리프레시 쿠키가 없는 새 로그인이다.
export function login(baseUrl, index, password, tags) {
  const res = postLogin(baseUrl, index, password, API, tags);
  record(counters, res, res.status === 200 && Boolean(jsonField(res, 'data.accessToken')), tags);
}
