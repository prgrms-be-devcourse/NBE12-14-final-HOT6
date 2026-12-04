import { walletScenario } from '../lib/wallet.js';

// WK2: 모든 VU가 이용자 1명의 토큰으로 같은 지갑에 조회 → 충전 100원 → 환불 100원을 반복한다.
// 월 충전 한도(환불해도 복원되지 않음)에 걸리지 않도록 금액을 작게 둔다(3,000회 × 100원 = 300,000원).
const scenario = walletScenario({
  run: 'WK2-wallet-hot',
  hot: true,
  defaultAmount: 100,
  description: '모든 요청이 한 지갑에 몰리는 지갑 조회·충전·환불 혼합.',
});

export const options = scenario.options;
export const setup = scenario.setup;
export default scenario.iteration;
export const handleSummary = scenario.handleSummary;
