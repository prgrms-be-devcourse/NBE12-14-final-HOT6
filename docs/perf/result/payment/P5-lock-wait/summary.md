기준 커밋: a1c6293

#### 기타 조건 (장애 등, 라운드 중앙값)

| 시나리오 | 조건 | 라운드 | 불변 조건 | 결과(1라운드) | p50 | p95 | 최대 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| P5-lock-wait | hold1s (pay) | 3 | ✅ 3/3 | COMPLETED 5 | 949.1ms | 1,016.3ms | 1,092.0ms |
| P5-lock-wait | hold5s (pay) | 3 | ✅ 3/3 | COMPLETED 5 | 4,985.7ms | 5,062.8ms | 5,118.0ms |
| P5-lock-wait | hold30s (pay) | 1 | ✅ 1/1 | COMPLETED 5 | 30,006.9ms | 30,084.4ms | 30,084.4ms |

그래프: [other-p50.svg](other-p50.svg)
