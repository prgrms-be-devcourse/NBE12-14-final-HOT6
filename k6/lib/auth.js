import http from 'k6/http';
import { jsonField, jsonParams } from './request.js';

const CHUNK = 20;

export function userEmail(i) {
  return `load-user${i}@load.local`;
}

export function ownerEmail(i) {
  return `load-owner${i}@load.local`;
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
    const responses = http.batch(requests);
    responses.forEach((res, offset) => {
      const token = res.status === 200 ? jsonField(res, 'data.accessToken') : null;
      if (!token) {
        throw new Error(`로그인 실패 ${emails[start + offset]}: ${res.status}`);
      }
      tokens.push(token);
    });
  }
  return tokens;
}

export function prepareTokens({ baseUrl, userCount, ownerCount, password, userStart = 1 }) {
  const users = Array.from({ length: userCount }, (_, i) => userEmail(userStart + i));
  const owners = Array.from({ length: ownerCount }, (_, i) => ownerEmail(i + 1));
  return {
    users: loginAll(baseUrl, '/api/auth/login', users, password),
    owners: loginAll(baseUrl, '/api/auth/owner/login', owners, password),
  };
}
