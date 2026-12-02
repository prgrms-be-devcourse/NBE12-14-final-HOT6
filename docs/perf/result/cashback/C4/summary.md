# C4 운영자 동작과 결제의 경합 결과 (하네스)

reserve 60건이 들어오는 중에 운영자가 예산 행을 건드린다. "경우"의 p25 는 요청의 25%가 끝났을 때 운영자 동작이 출발한다는 뜻이다(p0 는 시작과 동시, p75 는 75%). 월 배정은 요청 20배 분량이라 자동 공지선·긴급선에 닿지 않는다. 커넥션 풀은 10개, reserve 는 풀을 한꺼번에 6건까지만 쓴다.

- C4-rate: 요율 인하 2건 동시(3% → 2%, 적용 시각 25일 0시). 1건만 성공하고 나머지는 이번 달 인하 횟수 초과(CSH-009)여야 한다. 접수 시각이 20일인 60건은 항상 3%(300원), 인하가 끝난 뒤 출발한 접수 시각 28일 20건은 2%(200원)여야 한다
- C4-transfer: 수동 이월 3건 동시(배정의 40% 씩, 다음 달로). 남은 예산으로는 2건만 가능하고 나머지는 CSH-011 이어야 한다
- C4-limit: 이용자 월 한도 변경 2건 동시(60,000 → 900). 지갑 10개에 요청이 몰리고, 변경이 끝난 뒤 새 지갑 5개가 각각 4번 요청하면 3번 적립·1번 한도 초과(RRRL)여야 한다
- C4-close: 월 마감 3건 동시(시험 달 하나만, 남은 예산 자동 이월). 1건만 마감하고 나머지는 SKIPPED, 마감이 끝난 뒤 출발한 요청 20건은 모두 거절돼야 한다

판정: ① 교착 0, 운영자 동작이 5초 안에 끝남 ② 요율은 접수 시각 기준 ③ 월·연 예산 확보액, 적립 행(PENDING), 한도 사용량이 서로 맞고 남은 예산이 음수가 되지 않음.

## C4-close

| 경우(동작 시점) | 동작 출발 때 끝난 요청 | 회차별 적립(확보) | 동작 결과(첫 회차) | 시나리오별 확인(회차별) | 불변 조건 통과 | 교착 최대 | 동작 실행 p50 / 최대 | reserve p50 / p95 | 락 대기 비율(중앙) |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| p0 | 0 | 0, 0, 0, 0, 0 | {CLOSED=1, SKIPPED=2} | 거절 60, 60, 60, 60, 60 · 이월액 360000, 360000, 360000, 360000, 360000 · 마감 뒤 거절 20, 20, 20, 20, 20/20 | 5/5 | 0 | 10.37 / 14.78ms | 289.05 / 432.7ms | 92.92% |
| p25 | 15 | 16, 16, 16, 16, 16 | {CLOSED=1, SKIPPED=2} | 거절 44, 44, 44, 44, 44 · 이월액 355200, 355200, 355200, 355200, 355200 · 마감 뒤 거절 20, 20, 20, 20, 20/20 | 5/5 | 0 | 11.03 / 18.54ms | 262.79 / 399.45ms | 88.7% |
| p50 | 30 | 31, 31, 31, 31, 31 | {CLOSED=1, SKIPPED=2} | 거절 29, 29, 29, 29, 29 · 이월액 350700, 350700, 350700, 350700, 350700 · 마감 뒤 거절 20, 20, 20, 20, 20/20 | 5/5 | 0 | 10.16 / 16.39ms | 153.67 / 382.66ms | 93.75% |
| p75 | 45 | 46, 46, 46, 46, 46 | {CLOSED=1, SKIPPED=2} | 거절 14, 14, 14, 14, 14 · 이월액 346200, 346200, 346200, 346200, 346200 · 마감 뒤 거절 20, 20, 20, 20, 20/20 | 5/5 | 0 | 9.77 / 15.95ms | 149.31 / 370.59ms | 92.16% |

## C4-limit

| 경우(동작 시점) | 동작 출발 때 끝난 요청 | 회차별 적립(확보) | 동작 결과(첫 회차) | 시나리오별 확인(회차별) | 불변 조건 통과 | 교착 최대 | 동작 실행 p50 / 최대 | reserve p50 / p95 | 락 대기 비율(중앙) |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| p0 | 0 | 30, 30, 30, 30, 30 | {SET=2} | 한도 초과 거절 30, 30, 30, 30, 30 · 새 한도 지갑 5, 5, 5, 5, 5/5 · 불일치 지갑 0, 0, 0, 0, 0 | 5/5 | 0 | 6.16 / 8.68ms | 219.81 / 254.61ms | 90.17% |
| p25 | 15 | 30, 30, 31, 30, 30 | {SET=2} | 한도 초과 거절 30, 30, 29, 30, 30 · 새 한도 지갑 5, 5, 5, 5, 5/5 · 불일치 지갑 0, 0, 0, 0, 0 | 5/5 | 0 | 5.71 / 7.89ms | 183.6 / 227.62ms | 91.3% |
| p50 | 30 | 36, 36, 36, 36, 37 | {SET=2} | 한도 초과 거절 24, 24, 24, 24, 23 · 새 한도 지갑 5, 5, 5, 5, 5/5 · 불일치 지갑 0, 0, 0, 0, 0 | 5/5 | 0 | 5.03 / 7.92ms | 149.62 / 216.19ms | 84.75% |
| p75 | 45 | 52, 51, 51, 52, 51 | {SET=2} | 한도 초과 거절 8, 9, 9, 8, 9 · 새 한도 지갑 5, 5, 5, 5, 5/5 · 불일치 지갑 0, 0, 0, 0, 0 | 5/5 | 0 | 4.99 / 7.02ms | 141.94 / 258.17ms | 92.06% |

## C4-rate

| 경우(동작 시점) | 동작 출발 때 끝난 요청 | 회차별 적립(확보) | 동작 결과(첫 회차) | 시나리오별 확인(회차별) | 불변 조건 통과 | 교착 최대 | 동작 실행 p50 / 최대 | reserve p50 / p95 | 락 대기 비율(중앙) |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| p0 | 0 | 60, 60, 60, 60, 60 | {CSH-009=1, REDUCED=1} | 요율 오적용 0, 0, 0, 0, 0 · 정책 행 1, 1, 1, 1, 1 | 5/5 | 0 | 13.06 / 19.14ms | 254.11 / 388.18ms | 93.52% |
| p25 | 15 | 60, 60, 60, 60, 60 | {CSH-009=1, REDUCED=1} | 요율 오적용 0, 0, 0, 0, 0 · 정책 행 1, 1, 1, 1, 1 | 5/5 | 0 | 11.53 / 17.17ms | 254.01 / 372.01ms | 93.88% |
| p50 | 30 | 60, 60, 60, 60, 60 | {CSH-009=1, REDUCED=1} | 요율 오적용 0, 0, 0, 0, 0 · 정책 행 1, 1, 1, 1, 1 | 5/5 | 0 | 14.71 / 16.89ms | 145.28 / 372.59ms | 91.51% |
| p75 | 45 | 60, 60, 60, 60, 60 | {CSH-009=1, REDUCED=1} | 요율 오적용 0, 0, 0, 0, 0 · 정책 행 1, 1, 1, 1, 1 | 5/5 | 0 | 11.28 / 22.86ms | 144.04 / 356.32ms | 91.92% |

## C4-transfer

| 경우(동작 시점) | 동작 출발 때 끝난 요청 | 회차별 적립(확보) | 동작 결과(첫 회차) | 시나리오별 확인(회차별) | 불변 조건 통과 | 교착 최대 | 동작 실행 p50 / 최대 | reserve p50 / p95 | 락 대기 비율(중앙) |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| p0 | 0 | 60, 60, 60, 60, 60 | {CSH-011=1, TRANSFERRED=2} | 이월 행 2, 2, 2, 2, 2 · 이월액 288000, 288000, 288000, 288000, 288000 · 이월 후 남은 예산 54000, 54000, 54000, 54000, 54000 | 5/5 | 0 | 7.75 / 9.17ms | 146.95 / 270.07ms | 90.74% |
| p25 | 15 | 60, 60, 60, 60, 60 | {CSH-011=1, TRANSFERRED=2} | 이월 행 2, 2, 2, 2, 2 · 이월액 288000, 288000, 288000, 288000, 288000 · 이월 후 남은 예산 54000, 54000, 54000, 54000, 54000 | 5/5 | 0 | 12.38 / 18.21ms | 147.11 / 272.52ms | 94.44% |
| p50 | 30 | 60, 60, 60, 60, 60 | {CSH-011=1, TRANSFERRED=2} | 이월 행 2, 2, 2, 2, 2 · 이월액 288000, 288000, 288000, 288000, 288000 · 이월 후 남은 예산 54000, 54000, 54000, 54000, 54000 | 5/5 | 0 | 12.47 / 15.92ms | 168.75 / 299.86ms | 89.23% |
| p75 | 45 | 60, 60, 60, 60, 60 | {CSH-011=1, TRANSFERRED=2} | 이월 행 2, 2, 2, 2, 2 · 이월액 288000, 288000, 288000, 288000, 288000 · 이월 후 남은 예산 54000, 54000, 54000, 54000, 54000 | 5/5 | 0 | 12.91 / 14.59ms | 149.62 / 279.94ms | 94.34% |

## A-lock-C4-close (락 대기 로그 진단)

락 대기 로그(DB 가 직접 잰 대기, 임계 5ms 이상만, 회차별 건수)

| 경우 | 대기 건수(회차별) | 합계 ms(중앙) | p50 ms | 최대 ms | 대기 대상(합) | 불변 조건 통과 |
| --- | --- | --- | --- | --- | --- | --- |
| p0 | 370, 376, 317 | 2233.9 | 5.9 | 15.2 | transaction 899, tuple 164 | 3/3 |
| p25 | 214, 369, 73 | 1222.9 | 5.6 | 12.2 | transaction 542, tuple 114 | 3/3 |
| p50 | 117, 83, 140 | 693.5 | 5.5 | 11.5 | transaction 303, tuple 37 | 3/3 |
| p75 | 22, 98, 61 | 343.4 | 5.3 | 13.9 | transaction 162, tuple 19 | 3/3 |

막은 쪽 ← 막힌 쪽(DB 표집 합산, 상위 3)
- 316회: update cashback_annual_budget cab1_0 set reserved_amount=(cab1_0.reserved_amount+$1) where cab1_0.bu <- update cashback_annual_budget cab1_0 set reserved_amount=(cab1_0.reserved_amount+$1) where cab1_0.bu
- 89회: update cashback_annual_budget cab1_0 set reserved_amount=(cab1_0.reserved_amount-$1) where cab1_0.bu <- update cashback_annual_budget cab1_0 set reserved_amount=(cab1_0.reserved_amount+$1) where cab1_0.bu
- 86회: COMMIT <- update cashback_annual_budget cab1_0 set reserved_amount=(cab1_0.reserved_amount+$1) where cab1_0.bu

## A-lock-C4-limit (락 대기 로그 진단)

락 대기 로그(DB 가 직접 잰 대기, 임계 5ms 이상만, 회차별 건수)

| 경우 | 대기 건수(회차별) | 합계 ms(중앙) | p50 ms | 최대 ms | 대기 대상(합) | 불변 조건 통과 |
| --- | --- | --- | --- | --- | --- | --- |
| p0 | 97, 102, 65 | 642.6 | 5.4 | 122.9 | transaction 234, tuple 30 | 3/3 |
| p25 | 48, 40, 37 | 317.1 | 5.4 | 84.4 | transaction 111, tuple 14 | 3/3 |
| p50 | 48, 37, 28 | 381.5 | 5.4 | 68.9 | transaction 97, tuple 16 | 3/3 |
| p75 | 32, 20, 17 | 250.3 | 5.5 | 81.2 | transaction 60, tuple 9 | 3/3 |

막은 쪽 ← 막힌 쪽(DB 표집 합산, 상위 3)
- 159회: update cashback_annual_budget cab1_0 set reserved_amount=(cab1_0.reserved_amount+$1) where cab1_0.bu <- update cashback_annual_budget cab1_0 set reserved_amount=(cab1_0.reserved_amount+$1) where cab1_0.bu
- 109회: update cashback_monthly_budget cmb1_0 set status=$1 where cmb1_0.budget_year=$2 and cmb1_0.budget_mo <- update cashback_annual_budget cab1_0 set reserved_amount=(cab1_0.reserved_amount+$1) where cab1_0.bu
- 56회: update cashback_monthly_budget cmb1_0 set status=$1,stop_scheduled_at=$2 where cmb1_0.budget_year=$3 <- update cashback_annual_budget cab1_0 set reserved_amount=(cab1_0.reserved_amount+$1) where cab1_0.bu

## A-lock-C4-rate (락 대기 로그 진단)

락 대기 로그(DB 가 직접 잰 대기, 임계 5ms 이상만, 회차별 건수)

| 경우 | 대기 건수(회차별) | 합계 ms(중앙) | p50 ms | 최대 ms | 대기 대상(합) | 불변 조건 통과 |
| --- | --- | --- | --- | --- | --- | --- |
| p0 | 45, 43, 29 | 283.5 | 5.4 | 14.2 | transaction 100, tuple 17 | 3/3 |
| p25 | 25, 64, 32 | 211.3 | 5.3 | 14.4 | transaction 103, tuple 18 | 3/3 |
| p50 | 42, 48, 7 | 254.6 | 5.4 | 13.1 | transaction 86, tuple 11 | 3/3 |
| p75 | 37, 7, 16 | 114.7 | 5.4 | 13 | transaction 48, tuple 12 | 3/3 |

막은 쪽 ← 막힌 쪽(DB 표집 합산, 상위 3)
- 258회: update cashback_monthly_budget cmb1_0 set status=$1 where cmb1_0.budget_year=$2 and cmb1_0.budget_mo <- update cashback_annual_budget cab1_0 set reserved_amount=(cab1_0.reserved_amount+$1) where cab1_0.bu
- 163회: update cashback_annual_budget cab1_0 set reserved_amount=(cab1_0.reserved_amount+$1) where cab1_0.bu <- update cashback_annual_budget cab1_0 set reserved_amount=(cab1_0.reserved_amount+$1) where cab1_0.bu
- 162회: update cashback_monthly_budget cmb1_0 set reserved_amount=(cmb1_0.reserved_amount+$1) where cmb1_0.b <- update cashback_annual_budget cab1_0 set reserved_amount=(cab1_0.reserved_amount+$1) where cab1_0.bu

## A-lock-C4-transfer (락 대기 로그 진단)

락 대기 로그(DB 가 직접 잰 대기, 임계 5ms 이상만, 회차별 건수)

| 경우 | 대기 건수(회차별) | 합계 ms(중앙) | p50 ms | 최대 ms | 대기 대상(합) | 불변 조건 통과 |
| --- | --- | --- | --- | --- | --- | --- |
| p0 | 32, 13, 6 | 86.8 | 5.3 | 9.9 | transaction 42, tuple 9 | 3/3 |
| p25 | 16, 12, 7 | 79.1 | 5.4 | 9.4 | transaction 31, tuple 4 | 3/3 |
| p50 | 14, 4, 50 | 95.5 | 6.4 | 9.7 | transaction 56, tuple 12 | 3/3 |
| p75 | 7, 8, 13 | 53.8 | 6.3 | 9.8 | transaction 27, tuple 1 | 3/3 |

막은 쪽 ← 막힌 쪽(DB 표집 합산, 상위 3)
- 126회: update cashback_monthly_budget cmb1_0 set status=$1 where cmb1_0.budget_year=$2 and cmb1_0.budget_mo <- update cashback_annual_budget cab1_0 set reserved_amount=(cab1_0.reserved_amount+$1) where cab1_0.bu
- 107회: update cashback_annual_budget cab1_0 set reserved_amount=(cab1_0.reserved_amount+$1) where cab1_0.bu <- update cashback_annual_budget cab1_0 set reserved_amount=(cab1_0.reserved_amount+$1) where cab1_0.bu
- 47회: update cashback_monthly_budget cmb1_0 set reserved_amount=(cmb1_0.reserved_amount+$1) where cmb1_0.b <- update cashback_annual_budget cab1_0 set reserved_amount=(cab1_0.reserved_amount+$1) where cab1_0.bu

## A-no-close-guard-C4-close

| 경우(동작 시점) | 동작 출발 때 끝난 요청 | 회차별 적립(확보) | 동작 결과(첫 회차) | 시나리오별 확인(회차별) | 불변 조건 통과 | 교착 최대 | 동작 실행 p50 / 최대 | reserve p50 / p95 | 락 대기 비율(중앙) |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| p0 | 0 | 0 | {CLOSED=3} | 거절 60 · 이월액 360000 · 마감 뒤 거절 20/20 | 0/1 | 0 | 14.68 / 16.95ms | 323.7 / 489.02ms | 96.03% |
| p25 | 15 | 16 | {CLOSED=3} | 거절 44 · 이월액 355200 · 마감 뒤 거절 20/20 | 0/1 | 0 | 11.59 / 18.29ms | 310.01 / 469.97ms | 92.31% |
| p50 | 30 | 31 | {CLOSED=3} | 거절 29 · 이월액 350700 · 마감 뒤 거절 20/20 | 0/1 | 0 | 11.74 / 18.39ms | 171.52 / 460.8ms | 91.79% |
| p75 | 45 | 46 | {CLOSED=3} | 거절 14 · 이월액 346200 · 마감 뒤 거절 20/20 | 0/1 | 0 | 12.33 / 14.36ms | 160.24 / 448.13ms | 82.31% |

## A-no-limit-lock-C4-limit

| 경우(동작 시점) | 동작 출발 때 끝난 요청 | 회차별 적립(확보) | 동작 결과(첫 회차) | 시나리오별 확인(회차별) | 불변 조건 통과 | 교착 최대 | 동작 실행 p50 / 최대 | reserve p50 / p95 | 락 대기 비율(중앙) |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| p0 | 0 | 34 | {SET=2} | 한도 초과 거절 26 · 새 한도 지갑 5/5 · 불일치 지갑 3 | 0/1 | 0 | 8.31 / 11.54ms | 332.83 / 397.09ms | 92.62% |
| p25 | 15 | 31 | {SET=2} | 한도 초과 거절 29 · 새 한도 지갑 5/5 · 불일치 지갑 1 | 0/1 | 0 | 6.38 / 8.34ms | 224.15 / 269.82ms | 97.26% |
| p50 | 30 | 36 | {SET=2} | 한도 초과 거절 24 · 새 한도 지갑 5/5 · 불일치 지갑 0 | 1/1 | 0 | 5.96 / 7.82ms | 180.1 / 246.17ms | 91.94% |
| p75 | 45 | 51 | {SET=2} | 한도 초과 거절 9 · 새 한도 지갑 5/5 · 불일치 지갑 0 | 1/1 | 0 | 5.58 / 7.56ms | 196.02 / 304.79ms | 93.67% |

## A-no-rate-lock-C4-rate

| 경우(동작 시점) | 동작 출발 때 끝난 요청 | 회차별 적립(확보) | 동작 결과(첫 회차) | 시나리오별 확인(회차별) | 불변 조건 통과 | 교착 최대 | 동작 실행 p50 / 최대 | reserve p50 / p95 | 락 대기 비율(중앙) |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| p0 | 0 | 60 | {REDUCED=2} | 요율 오적용 0 · 정책 행 2 | 0/1 | 0 | 17.34 / 17.86ms | 338.78 / 497.46ms | 94.81% |
| p25 | 15 | 60 | {REDUCED=2} | 요율 오적용 0 · 정책 행 2 | 0/1 | 0 | 14.2 / 15.15ms | 282.08 / 458.12ms | 95.45% |
| p50 | 30 | 60 | {REDUCED=2} | 요율 오적용 0 · 정책 행 2 | 0/1 | 0 | 13.81 / 14.37ms | 165.63 / 407.29ms | 93.75% |
| p75 | 45 | 60 | {REDUCED=2} | 요율 오적용 0 · 정책 행 2 | 0/1 | 0 | 12.07 / 12.73ms | 156.14 / 380.35ms | 84.91% |

## A-no-transfer-guard-C4-transfer

| 경우(동작 시점) | 동작 출발 때 끝난 요청 | 회차별 적립(확보) | 동작 결과(첫 회차) | 시나리오별 확인(회차별) | 불변 조건 통과 | 교착 최대 | 동작 실행 p50 / 최대 | reserve p50 / p95 | 락 대기 비율(중앙) |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| p0 | 0 | 2 | {TRANSFERRED=3} | 이월 행 3 · 이월액 432000 · 이월 후 남은 예산 -72600 | 0/1 | 0 | 29.87 / 32.67ms | 214.85 / 380.11ms | 86.08% |
| p25 | 15 | 17 | {TRANSFERRED=3} | 이월 행 3 · 이월액 432000 · 이월 후 남은 예산 -77100 | 0/1 | 0 | 11.58 / 19.85ms | 203.21 / 352.7ms | 91.18% |
| p50 | 30 | 32 | {TRANSFERRED=3} | 이월 행 3 · 이월액 432000 · 이월 후 남은 예산 -81600 | 0/1 | 0 | 11.98 / 20.27ms | 198.84 / 355.45ms | 95.59% |
| p75 | 45 | 47 | {TRANSFERRED=3} | 이월 행 3 · 이월액 432000 · 이월 후 남은 예산 -86100 | 0/1 | 0 | 18.14 / 21.11ms | 179.56 / 352.57ms | 89.47% |

## A-proxy-C4-close (문장 계측 진단)

문장 계측(진단 실행 15개 파일, 지연·처리량이 아니라 건당 문장 수와 시간의 몫을 본다)

| 잠그는 순서 | 트랜잭션 수 | 트랜잭션 p50(ms) | 건당 문장 수(p50) | 잠금 보유 p50(ms, 대상별) | 구간별 p50(ms) |
| --- | --- | --- | --- | --- | --- |
| cashback_monthly_limit > cashback_annual_budget > cashback_monthly_budget | 1200 | 30.86 | 17 | cashback_monthly_limit 26.4, cashback_annual_budget 5.04, cashback_monthly_budget 4.35 | operator_setting_schedule 0.57, operator_setting 0.54, cashback_earning 1.05, cashback_policy 1.04, cashback_monthly_budget 1.7, cashback_monthly_limit 3.01, cashback_annual_budget 19.74, (commit) 1.26, (문장 사이 앱 시간) 1.56 |
| cashback_monthly_budget | 45 | 10.65 | 3 | cashback_monthly_budget 1.27 | cashback_monthly_budget 8.61, cashback_budget_transfer 0.58, (commit) 1.22, (문장 사이 앱 시간) 0.38 |
| (락 없음) | 90 | 0.58 | 1 | - | cashback_monthly_budget 0.66, cashback_budget_transfer 0.58, cashback_earning 0.59, cashback_annual_budget 0.5, (commit) 0, (문장 사이 앱 시간) 0 |

## A-proxy-C4-limit (문장 계측 진단)

문장 계측(진단 실행 15개 파일, 지연·처리량이 아니라 건당 문장 수와 시간의 몫을 본다)

| 잠그는 순서 | 트랜잭션 수 | 트랜잭션 p50(ms) | 건당 문장 수(p50) | 잠금 보유 p50(ms, 대상별) | 구간별 p50(ms) |
| --- | --- | --- | --- | --- | --- |
| cashback_monthly_limit > cashback_annual_budget > cashback_monthly_budget | 786 | 28.39 | 15 | cashback_monthly_limit 23.16, cashback_annual_budget 4.95, cashback_monthly_budget 4.27 | operator_setting_schedule 0.56, operator_setting 0.54, cashback_earning 1.07, cashback_policy 1.05, cashback_monthly_budget 2.64, cashback_monthly_limit 1.66, cashback_annual_budget 15.74, (commit) 1.23, (문장 사이 앱 시간) 1.21 |
| cashback_monthly_limit | 414 | 6.82 | 9 | cashback_monthly_limit 2.47 | operator_setting_schedule 0.57, operator_setting 0.55, cashback_earning 1.1, cashback_policy 1.07, cashback_monthly_budget 0.54, cashback_monthly_limit 1.1, (commit) 1.15, (문장 사이 앱 시간) 0.59 |
| operator_setting | 30 | 5.41 | 4 | operator_setting 1.95 | operator_setting_schedule 1.67, operator_setting 1.17, operator_setting_history 0.61, (commit) 1.12, (문장 사이 앱 시간) 0.36 |
| (락 없음) | 105 | 0.69 | 1 | - | cashback_monthly_limit 0.74, cashback_earning 0.62, cashback_monthly_budget 0.54, cashback_annual_budget 0.47, operator_setting_schedule 0.51, operator_setting 0.49, (commit) 0, (문장 사이 앱 시간) 0 |

## A-proxy-C4-rate (문장 계측 진단)

문장 계측(진단 실행 15개 파일, 지연·처리량이 아니라 건당 문장 수와 시간의 몫을 본다)

| 잠그는 순서 | 트랜잭션 수 | 트랜잭션 p50(ms) | 건당 문장 수(p50) | 잠금 보유 p50(ms, 대상별) | 구간별 p50(ms) |
| --- | --- | --- | --- | --- | --- |
| cashback_monthly_limit > cashback_annual_budget > cashback_monthly_budget | 1200 | 26.85 | 17 | cashback_monthly_limit 22.64, cashback_annual_budget 4.72, cashback_monthly_budget 4.08 | operator_setting_schedule 0.57, operator_setting 0.51, cashback_earning 1.05, cashback_policy 0.99, cashback_monthly_budget 2.48, cashback_monthly_limit 2.5, cashback_annual_budget 15.32, (commit) 1.2, (문장 사이 앱 시간) 1.05 |
| cashback_monthly_budget | 30 | 11.79 | 9 | cashback_monthly_budget 1.96 | cashback_monthly_budget 2.43, cashback_policy 1.11, cashback_earning 0.58, operator_setting_schedule 0.52, operator_setting 0.45, cashback_policy_history 0.56, cashback_notice 0.58, (commit) 0.57, (문장 사이 앱 시간) 1.45 |
| (락 없음) | 90 | 0.56 | 1 | - | cashback_earning 0.65, cashback_policy 0.58, cashback_monthly_budget 0.5, cashback_annual_budget 0.48, (commit) 0, (문장 사이 앱 시간) 0 |

## A-proxy-C4-transfer (문장 계측 진단)

문장 계측(진단 실행 15개 파일, 지연·처리량이 아니라 건당 문장 수와 시간의 몫을 본다)

| 잠그는 순서 | 트랜잭션 수 | 트랜잭션 p50(ms) | 건당 문장 수(p50) | 잠금 보유 p50(ms, 대상별) | 구간별 p50(ms) |
| --- | --- | --- | --- | --- | --- |
| cashback_monthly_limit > cashback_annual_budget > cashback_monthly_budget | 900 | 24.2 | 17 | cashback_monthly_limit 20.33, cashback_annual_budget 4.7, cashback_monthly_budget 4.05 | operator_setting_schedule 0.56, operator_setting 0.52, cashback_earning 1.06, cashback_policy 1.04, cashback_monthly_budget 2.57, cashback_monthly_limit 2.54, cashback_annual_budget 13.48, (commit) 1.18, (문장 사이 앱 시간) 1.07 |
| cashback_monthly_budget | 45 | 9.24 | 5 | cashback_monthly_budget 2.26 | cashback_monthly_budget 7.35, cashback_budget_transfer 0.48, (commit) 1.04, (문장 사이 앱 시간) 0.42 |
| (락 없음) | 75 | 0.6 | 1 | - | cashback_monthly_budget 0.55, cashback_budget_transfer 0.6, cashback_earning 0.73, cashback_annual_budget 0.5, (commit) 0, (문장 사이 앱 시간) 0 |

지연은 참고값이다. 동작 실행 시간은 운영자 동작 호출이 시작된 뒤 끝날 때까지(요청이 끝나길 기다린 시간은 뺌) 예산 행(또는 설정 행) 잠금과 풀을 기다린 시간을 포함한다. 락 대기 비율은 DB 표집(20ms 간격)에서 잠금을 기다리는 세션 비율이며 요청이 같은 연 예산 행에 줄을 서는 평소 값도 높다.
