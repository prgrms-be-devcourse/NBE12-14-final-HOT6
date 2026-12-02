기준 커밋: a1c6293

#### 정확성 (스레드 수별, 라운드 중앙값)

| 시나리오 | 조건 | 라운드 | 불변 조건 | 결과(1라운드) | p50 | p95 | 최대 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| P2-result | t2 (pay) | 5 | ✅ 5/5 | COMPLETED 1, QR-003 1 | 64.7ms | 70.4ms | 104.7ms |
| P2-result | t10 (pay) | 5 | ✅ 5/5 | COMPLETED 1, QR-003 9 | 68.8ms | 77.2ms | 91.0ms |
| P2-result | t50 (pay) | 5 | ✅ 5/5 | COMPLETED 1, QR-003 49 | 114.9ms | 130.8ms | 144.7ms |

그래프: [threads-p50.svg](threads-p50.svg)
