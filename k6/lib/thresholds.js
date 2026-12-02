export const LIMITS = {
  p99Ms: 3000,
  minSamplesP95: 200,
  minSamplesP99: 1000,
};

export const TREND_STATS = ['min', 'med', 'p(90)', 'p(95)', 'p(99)', 'max'];

export function commonThresholds(apis) {
  const thresholds = {};
  apis.forEach((api) => {
    thresholds[`http_req_duration{name:${api}}`] = [`p(99)<${LIMITS.p99Ms}`];
    thresholds[`${api}_system_fail`] = ['count==0'];
  });
  return thresholds;
}
