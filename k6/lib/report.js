import { LIMITS } from './thresholds.js';

const UNRECORDED = '미기록';

export function round2(value) {
  return Math.round(value * 100) / 100;
}

// 하네스(LocalDateTime)와 같이 시간대 표기 없이 로컬 시각으로 적는다.
function localIso(now) {
  const pad = (n, w) => String(n).padStart(w || 2, '0');
  return (
    `${now.getFullYear()}-${pad(now.getMonth() + 1)}-${pad(now.getDate())}T` +
    `${pad(now.getHours())}:${pad(now.getMinutes())}:${pad(now.getSeconds())}.${pad(now.getMilliseconds(), 3)}`
  );
}

// 환경 값은 k6가 알 수 없어서 k6/run.sh가 환경 변수로 넘긴다. 넘기지 않았으면 미기록으로 남긴다.
export function environmentInfo() {
  const numberOrText = (value) => (value !== undefined && value !== '' && !isNaN(Number(value)) ? Number(value) : value || UNRECORDED);
  return {
    commit: __ENV.COMMIT || UNRECORDED,
    dirty: __ENV.DIRTY === undefined ? UNRECORDED : __ENV.DIRTY === 'true',
    postgresVersion: __ENV.PG_VERSION || UNRECORDED,
    poolSize: numberOrText(__ENV.POOL_SIZE),
    executedAt: localIso(new Date()),
    javaVersion: __ENV.JAVA_VERSION || UNRECORDED,
    cpus: numberOrText(__ENV.CPUS),
  };
}

export function counterValue(data, name) {
  const metric = data.metrics[name];
  if (!metric) {
    return 0;
  }
  return (metric.values || metric).count || 0;
}

function trendValues(data, api) {
  const metric = data.metrics[`http_req_duration{name:${api}}`];
  return metric ? metric.values || metric : {};
}

function percentile(values, key, samples, minSamples) {
  if (samples < minSamples) {
    return `측정하지 않음 (표본 부족, n=${samples})`;
  }
  const value = key === 'p(50)' ? (values['p(50)'] !== undefined ? values['p(50)'] : values.med) : values[key];
  return value === undefined ? '측정하지 않음 (값 없음)' : round2(value);
}

export function countsBlock(completed, businessFail, systemFail) {
  return { COMPLETED: completed, BUSINESS_FAIL: businessFail, SYSTEM_FAIL: systemFail };
}

export function latencyBlock(data, api, samples) {
  const trend = trendValues(data, api);
  return {
    n: samples,
    min: trend.min === undefined ? null : round2(trend.min),
    p50: percentile(trend, 'p(50)', samples, 30),
    p95: percentile(trend, 'p(95)', samples, LIMITS.minSamplesP95),
    p99: percentile(trend, 'p(99)', samples, LIMITS.minSamplesP99),
    max: trend.max === undefined ? null : round2(trend.max),
  };
}

export function timestamp(now) {
  const pad = (n, w) => String(n).padStart(w || 2, '0');
  return (
    `${now.getFullYear()}${pad(now.getMonth() + 1)}${pad(now.getDate())}-` +
    `${pad(now.getHours())}${pad(now.getMinutes())}${pad(now.getSeconds())}-${pad(now.getMilliseconds(), 3)}`
  );
}
