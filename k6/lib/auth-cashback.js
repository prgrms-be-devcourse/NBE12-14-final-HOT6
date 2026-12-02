import http from 'k6/http';
import { userEmail } from './auth.js';
import { jsonField, jsonParams } from './request.js';

// 적립 대상 점주(load-cb-owner*)와 기존 이용자(load-user*)를 로그인한다. 기존 auth.js 는 점주 계정이 고정이라 따로 둔다.
const CHUNK = 20;

export function cashbackOwnerEmail(i) {
  return `load-cb-owner${i}@load.local`;
}

function loginAll(baseUrl, path, emails, password) {
  const tokens = [];
  for (let start = 0; start < emails.length; start += CHUNK) {
    const requests = emails.slice(start, start + CHUNK).map((email) => [
      'POST',
      `${baseUrl}${path}`,
      JSON.stringify({ email, password }),
      jsonParams('login'),
    ]);
    http.batch(requests).forEach((res, offset) => {
      const token = res.status === 200 ? jsonField(res, 'data.accessToken') : null;
      if (!token) {
        throw new Error(`로그인 실패 ${emails[start + offset]}: ${res.status}`);
      }
      tokens.push(token);
    });
  }
  return tokens;
}

export function prepareCashbackTokens({ baseUrl, userCount, ownerCount, password, userStart = 1, ownerStart = 1 }) {
  const users = Array.from({ length: userCount }, (_, i) => userEmail(userStart + i));
  const owners = Array.from({ length: ownerCount }, (_, i) => cashbackOwnerEmail(ownerStart + i));
  return {
    users: loginAll(baseUrl, '/api/auth/login', users, password),
    owners: loginAll(baseUrl, '/api/auth/owner/login', owners, password),
  };
}
