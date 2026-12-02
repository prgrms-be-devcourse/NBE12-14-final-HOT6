export const LIMITS = {
  p99Ms: 3000,
  minSamplesP95: 200,
  minSamplesP99: 1000,
};

export const TREND_STATS = ['min', 'med', 'p(90)', 'p(95)', 'p(99)', 'max'];

// checkDropped: 도착률 고정 실행에서 목표 건수를 다 시작하지 못한 요청(dropped_iterations)이 없어야 합격으로 본다.
export function commonThresholds(apis, { checkDropped = false } = {}) {
  const thresholds = {};
  apis.forEach((api) => {
    thresholds[`http_req_duration{name:${api}}`] = [`p(99)<${LIMITS.p99Ms}`];
    thresholds[`${api}_system_fail`] = ['count==0'];
  });
  if (checkDropped) {
    thresholds.dropped_iterations = ['count==0'];
  }
  return thresholds;
}
