import http from 'k6/http';
import { jsonField, jsonParams } from './request.js';

// 원장 대사: 실행 전후에 이용자마다 잔액(데브머니)과 완료된 결제 수를 서버 기록(API)으로 읽어,
// "잔액이 줄어든 만큼 = 새로 완료된 결제 수 × 금액"인지 확인한다. k6가 본 완료 수와 서버가 센 완료 수가 같은지도 본다.
// 이 이용자들이 실행 중에 다른 곳에서 결제하거나 충전하지 않는다는 전제다(부하용 계정 전용).

const CHUNK = 20;

// 이용자마다 { balance, completed } 를 읽는다. 결과 순서는 tokens 와 같다.
export function snapshotUsers(baseUrl, tokens) {
  const snapshots = [];
  for (let start = 0; start < tokens.length; start += CHUNK) {
    const slice = tokens.slice(start, start + CHUNK);
    const requests = [];
    slice.forEach((token) => {
      requests.push(['GET', `${baseUrl}/api/wallet`, null, jsonParams('snapshot_wallet', token)]);
      requests.push([
        'GET',
        `${baseUrl}/api/payments?status=COMPLETED&size=1`,
        null,
        jsonParams('snapshot_payments', token),
      ]);
    });
    const responses = http.batch(requests);
    slice.forEach((_, i) => {
      const balance = jsonField(responses[2 * i], 'data.devMoney');
      const completed = jsonField(responses[2 * i + 1], 'data.payments.totalElements');
      if (typeof balance !== 'number' || typeof completed !== 'number') {
        throw new Error(`지갑 또는 결제 내역을 읽지 못했습니다 (이용자 ${start + i + 1}번)`);
      }
      snapshots.push({ balance, completed });
    });
  }
  return snapshots;
}

// 시작 전 값(before)과 지금 값을 비교한다. 잔액이 맞지 않는 이용자 수와 서버가 센 완료 수 합계를 돌려준다.
export function reconcile(baseUrl, tokens, before, amount) {
  const after = snapshotUsers(baseUrl, tokens);
  let serverCompleted = 0;
  let mismatchedUsers = 0;
  after.forEach((now, i) => {
    const completedDelta = now.completed - before[i].completed;
    serverCompleted += completedDelta;
    if (before[i].balance - now.balance !== completedDelta * amount) {
      mismatchedUsers += 1;
    }
  });
  return { mismatchedUsers, serverCompleted };
}

// 지표가 없으면(대사가 실행되지 않았으면) null, 있으면 개수
export function optionalCount(data, name) {
  const metric = data.metrics[name];
  if (!metric) {
    return null;
  }
  return (metric.values || metric).count || 0;
}

// 팀 공통 buildSummary 가 만든 결과(파일 경로 → JSON 문자열)에 이 시나리오 항목을 더한다.
// 공통 라이브러리는 건드리지 않고, 조건(conditions)에 항목을 덧붙이고 checks 를 대사 결과로 바꾸고 콘솔 요약에 한 줄을 더한다.
export function addToReport(output, { conditions, checks, consoleLine }) {
  const result = {};
  Object.keys(output).forEach((key) => {
    if (key === 'stdout') {
      result[key] = `${output[key].replace(/\n+$/, '')}\n${consoleLine}\n`;
      return;
    }
    const report = JSON.parse(output[key]);
    report.conditions = Object.assign({}, report.conditions, conditions);
    report.checks = checks;
    result[key] = JSON.stringify(report, null, 2);
  });
  return result;
}
