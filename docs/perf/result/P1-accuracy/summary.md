기준 커밋: a1c6293

#### 정확성 (스레드 수별, 라운드 중앙값)

| 시나리오 | 조건 | 라운드 | 불변 조건 | 결과(1라운드) | p50 | p95 | 최대 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| P1-accuracy | t2 (pay) | 5 | ✅ 5/5 | COM-004 1, COMPLETED 1 | 16.4ms | 68.4ms | 97.5ms |
| P1-accuracy | t10 (pay) | 5 | ✅ 5/5 | COM-004 9, COMPLETED 1 | 29.2ms | 76.2ms | 86.8ms |
| P1-accuracy | t50 (pay) | 5 | ✅ 5/5 | COM-004 49, COMPLETED 1 | 66.0ms | 97.9ms | 218.1ms |

그래프: [threads-p50.svg](threads-p50.svg)
