기준 커밋: a1c6293

#### 기타 조건 (장애 등, 라운드 중앙값)

| 시나리오 | 조건 | 라운드 | 불변 조건 | 결과(1라운드) | p50 | p95 | 최대 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| P6-pool-wait | hold3s (pay) | 3 | ✅ 3/3 | COMPLETED 3 | 2,949.0ms | 2,987.1ms | 3,084.2ms |
| P6-pool-wait | hold3s (read) | 3 | ✅ 3/3 | OK 5 | 2,667.9ms | 2,683.8ms | 2,778.0ms |
| P6-pool-wait | reads-only (read) | 3 | ✅ 3/3 | OK 5 | 20.4ms | 28.2ms | 31.0ms |

그래프: [other-p50.svg](other-p50.svg)
