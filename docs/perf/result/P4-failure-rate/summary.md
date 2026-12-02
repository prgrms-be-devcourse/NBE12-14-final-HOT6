기준 커밋: a1c6293

#### 정확성 (스레드 수별, 라운드 중앙값)

| 시나리오 | 조건 | 라운드 | 불변 조건 | 결과(1라운드) | p50 | p95 | 최대 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| P4-failure-rate | t2 (cancel) | 5 | ✅ 5/5 | CANCELED 2 | 21.4ms | 24.4ms | 37.8ms |
| P4-failure-rate | t10 (cancel) | 5 | ✅ 5/5 | CANCELED 10 | 24.9ms | 30.2ms | 33.6ms |
| P4-failure-rate | t50 (cancel) | 5 | ✅ 5/5 | CANCELED 50 | 48.2ms | 74.1ms | 86.5ms |

그래프: [threads-p50.svg](threads-p50.svg)
