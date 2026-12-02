import { Counter } from 'k6/metrics';

export function createResultCounters(api) {
  return {
    api,
    completed: new Counter(`${api}_completed`),
    businessFail: new Counter(`${api}_business_fail`),
    systemFail: new Counter(`${api}_system_fail`),
  };
}

// 완료: 기대한 성공 응답. 시스템 실패: 5xx와 시간 초과(status 0). 그 밖의 거절은 업무 실패로 센다.
export function record(counters, res, succeeded, tags) {
  if (res.status === 0 || res.status >= 500) {
    counters.systemFail.add(1, tags);
  } else if (succeeded) {
    counters.completed.add(1, tags);
  } else {
    counters.businessFail.add(1, tags);
  }
}
