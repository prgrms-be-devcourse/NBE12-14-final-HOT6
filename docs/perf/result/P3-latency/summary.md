기준 커밋: a1c6293

#### 정확성 (스레드 수별, 라운드 중앙값)

| 시나리오 | 조건 | 라운드 | 불변 조건 | 결과(1라운드) | p50 | p95 | 최대 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| P3-latency | t2 (pay) | 5 | ✅ 5/5 | COMPLETED 1, WAL-004 1 | 50.9ms | 58.1ms | 71.1ms |
| P3-latency | t10 (pay) | 5 | ✅ 5/5 | COMPLETED 5, WAL-004 5 | 173.4ms | 190.2ms | 252.2ms |
| P3-latency | t50 (pay) | 5 | ✅ 5/5 | COMPLETED 25, WAL-004 25 | 539.6ms | 603.0ms | 741.1ms |

그래프: [threads-p50.svg](threads-p50.svg)
