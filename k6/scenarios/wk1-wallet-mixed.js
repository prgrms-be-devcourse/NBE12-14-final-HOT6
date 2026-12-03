import { walletScenario } from '../lib/wallet.js';

// WK1: 이용자 N명이 각자 자기 지갑으로 조회 → 충전 1,000원 → 환불 1,000원을 반복한다(평소 사용량의 HTTP 지연과 오류).
const scenario = walletScenario({
  run: 'WK1-wallet-mixed',
  hot: false,
  defaultAmount: 1000,
  description: '이용자마다 자기 지갑을 쓰는 지갑 조회·충전·환불 혼합.',
});

export const options = scenario.options;
export const setup = scenario.setup;
export default scenario.iteration;
export const handleSummary = scenario.handleSummary;
