import { Counter } from 'k6/metrics';
import { counterValue } from './report.js';

// 결제가 실제로 적립을 탔는지 센다. 적립 대상이 아니거나 예산이 없으면 적립액이 0이라 예산 행을 거치지 않은 측정이 된다.
export const earnedCounter = new Counter('pay_earned');
export const notEarnedCounter = new Counter('pay_not_earned');

export function recordEarned(payRes, completed) {
  if (!completed) {
    return;
  }
  let earned = 0;
  try {
    earned = payRes.json('data.cashbackEarnedAmount') || 0;
  } catch (e) {
    earned = 0;
  }
  if (earned > 0) {
    earnedCounter.add(1);
  } else {
    notEarnedCounter.add(1);
  }
}

// 기존 요약(buildSummary, buildLimitSummary)이 만든 결과 JSON에 적립 여부를 덧붙인다. 적립한 결제가 하나도 없으면 경고한다.
export function withEarned(result, data) {
  const earned = counterValue(data, 'pay_earned');
  const notEarned = counterValue(data, 'pay_not_earned');
  const total = earned + notEarned;
  const block = {
    earned,
    notEarned,
    earnedRatePct: total === 0 ? null : Math.round((earned / total) * 10000) / 100,
  };
  const out = {};
  Object.keys(result).forEach((key) => {
    if (key === 'stdout') {
      const warn = earned === 0 ? '\n  경고: 적립된 결제가 0건입니다. 적립 대상 점주·예산 준비(cashback_seed.py)를 확인하세요.' : '';
      out[key] = `${result[key]}  적립 ${earned}건 / 적립 없음 ${notEarned}건${warn}\n`;
      return;
    }
    const report = JSON.parse(result[key]);
    report.checks = Object.assign({}, report.checks, { cashbackEarned: block });
    out[key] = JSON.stringify(report, null, 2);
  });
  return out;
}
