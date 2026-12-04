# C19 요율 경계 직후 몰림 결과 (하네스)

요율은 접수 시각(requestedAt) 기준이다. 경계 시각 앞뒤로 접수된 결제가 한꺼번에 들어와도 각자 그 시각의 요율로 적립되는지, 예산이 초과되지 않는지, 공지선·긴급선이 한 번씩만 일어나는지 본다. 달 중에는 요율을 인하만 할 수 있어서 요율 인상은 새 달의 월 기본 요율로만 일어난다. 호출은 `reserve` 이고 결제 전체 경로는 세지 않는다. 커넥션 풀은 10개다.

- C19-new-month: 새 달 1일 0시에 기본 요율이 3% → 5% 로 오른 직후. 호출 10번에 1번(ref 는 5번에 1번)은 경계 앞(앞 달) 접수라 옛 요율(3%)이어야 한다. 월 배정은 새 달 요청이 공지선·긴급선에 닿도록 잡았다(chain: 요청의 약 70%에서 긴급선, notice: 요청을 모두 받고도 공지선과 긴급선 사이)
- C19-rate-cut: 예고해 둔 요율 인하(3% → 2%)의 적용 시각 직후. 경계 앞 접수는 3%, 뒤 접수는 2%여야 한다
- 수준: team = 100명이 한 명당 30번(팀 기준, p99 3초 이내), ref = 5 TPS 로 100건(참고 기준, p99 1초 이내)

판정: ① 요율 오적용 0 ② 월·연 예산 확보 합계 = 적립 예정 합계, 예산 초과 0 ③ 공지선·긴급선은 모델이 계산한 건수에서 한 번씩만 일어나고(상태 이력 일치) 그 뒤 요청은 적립 0 ④ 월 한도 사용량 = 확보 합계 ⑤ 결제 실패 0 ⑥ 교착 0 ⑦ 호출 p99 가 수준별 한도 안. A- 로 시작하는 폴더는 진단 실행(락 대기 로그 lock, 문장 계측 proxy)이나 코드를 임시로 바꾼 실험이며 지연·처리량은 쓰지 않는다.

## C19-new-month

| 경우 | 수준 | 경계 | 새 요율 적립 / 기대(회차별) | 새 요율 거절 | 경계 앞 접수 적립 | 요율 오적용 | 최종 상태와 이력 | 불변 조건 통과 | 교착 | 호출 p50 / p95 / p99 / 최대(ms) | 처리량(건/초) |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| new-chain-team | team (100명 × 30) | 같은 해 | 1891, 1891, 1891 / 기대 1891 | 809, 809, 809 | 300, 300, 300 | 0, 0, 0 | STOPPED [ACTIVE>NOTICED:AUTO_NOTICE_LINE, NOTICED>STOPPED:AUTO_EMERGENCY_LINE] | 3/3 | 0, 0, 0 | 325.91 / 1319.91 / 2146.37 / 4661.13 | 210.91 |
| new-notice-team | team (100명 × 30) | 같은 해 | 2700, 2700, 2700 / 기대 2700 | 0, 0, 0 | 300, 300, 300 | 0, 0, 0 | NOTICED [ACTIVE>NOTICED:AUTO_NOTICE_LINE] | 3/3 | 0, 0, 0 | 451.36 / 1692.7 / 2566.69 / 5046.47 | 168.22 |
| new-chain-team-cross-year | team (100명 × 30) | 해를 넘김 | 1891, 1891, 1891 / 기대 1891 | 809, 809, 809 | 300, 300, 300 | 0, 0, 0 | STOPPED [ACTIVE>NOTICED:AUTO_NOTICE_LINE, NOTICED>STOPPED:AUTO_EMERGENCY_LINE] | 3/3 | 0, 0, 0 | 425.42 / 1657.98 / 2545.24 / 5138.82 | 172.17 |
| new-chain-ref | ref (20명 × 5, 200ms 간격) | 같은 해 | 57, 57, 57 / 기대 57 | 23, 23, 23 | 20, 20, 20 | 0, 0, 0 | STOPPED [ACTIVE>NOTICED:AUTO_NOTICE_LINE, NOTICED>STOPPED:AUTO_EMERGENCY_LINE] | 3/3 | 0, 0, 0 | 12.02 / 13.86 / 20.82 / 235.16 | 5.05 |

## C19-rate-cut

| 경우 | 수준 | 경계 | 새 요율 적립 / 기대(회차별) | 새 요율 거절 | 경계 앞 접수 적립 | 요율 오적용 | 최종 상태와 이력 | 불변 조건 통과 | 교착 | 호출 p50 / p95 / p99 / 최대(ms) | 처리량(건/초) |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| cut-team | team (100명 × 30) | 같은 해 | 2700, 2700, 2700 / 기대 2700 | 0, 0, 0 | 300, 300, 300 | 0, 0, 0 | ACTIVE [] | 3/3 | 0, 0, 0 | 449.73 / 1068.75 / 1704.08 / 3478.68 | 201.47 |
| cut-ref | ref (20명 × 5, 200ms 간격) | 같은 해 | 80, 80, 80 / 기대 80 | 0, 0, 0 | 20, 20, 20 | 0, 0, 0 | ACTIVE [] | 3/3 | 0, 0, 0 | 9.57 / 11 / 35.62 / 292.85 | 5.05 |

## A-exp-noeval-C19-new-month

| 경우 | 수준 | 경계 | 새 요율 적립 / 기대(회차별) | 새 요율 거절 | 경계 앞 접수 적립 | 요율 오적용 | 최종 상태와 이력 | 불변 조건 통과 | 교착 | 호출 p50 / p95 / p99 / 최대(ms) | 처리량(건/초) |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| new-chain-team | team (100명 × 30) | 같은 해 | 1989 / 기대 1891 | 711 | 300 | 0 | ACTIVE [] | 0/1 | 0 | 153.14 / 1096.01 / 1675.64 / 3525.28 | 280.6 |
| new-notice-team | team (100명 × 30) | 같은 해 | 2700 / 기대 2700 | 0 | 300 | 0 | ACTIVE [] | 0/1 | 0 | 72.03 / 1065.78 / 1608.67 / 3438.29 | 338.65 |
| new-chain-team-cross-year | team (100명 × 30) | 해를 넘김 | 1989 / 기대 1891 | 711 | 300 | 0 | ACTIVE [] | 0/1 | 0 | 56.08 / 1035.43 / 1681.34 / 3129.09 | 322.41 |
| new-chain-ref | ref (20명 × 5, 200ms 간격) | 같은 해 | 59 / 기대 57 | 21 | 20 | 0 | ACTIVE [] | 0/1 | 0 | 9.13 / 10.61 / 10.91 / 10.97 | 5.05 |

## A-exp-noeval-C19-rate-cut

| 경우 | 수준 | 경계 | 새 요율 적립 / 기대(회차별) | 새 요율 거절 | 경계 앞 접수 적립 | 요율 오적용 | 최종 상태와 이력 | 불변 조건 통과 | 교착 | 호출 p50 / p95 / p99 / 최대(ms) | 처리량(건/초) |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| cut-team | team (100명 × 30) | 같은 해 | 2700 / 기대 2700 | 0 | 300 | 0 | ACTIVE [] | 1/1 | 0 | 289.12 / 558.02 / 616.31 / 897.77 | 328.75 |
| cut-ref | ref (20명 × 5, 200ms 간격) | 같은 해 | 80 / 기대 80 | 0 | 20 | 0 | ACTIVE [] | 1/1 | 0 | 7.8 / 9.23 / 9.67 / 12.01 | 5.05 |

## A-exp-now-C19-new-month

| 경우 | 수준 | 경계 | 새 요율 적립 / 기대(회차별) | 새 요율 거절 | 경계 앞 접수 적립 | 요율 오적용 | 최종 상태와 이력 | 불변 조건 통과 | 교착 | 호출 p50 / p95 / p99 / 최대(ms) | 처리량(건/초) |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| new-chain-team | team (100명 × 30) | 같은 해 | 0 / 기대 1891 | 2700 | 0 | 0 | ACTIVE [] | 0/1 | 0 | 7.89 / 307.37 / 568.76 / 1044.54 | 1312.77 |
| new-notice-team | team (100명 × 30) | 같은 해 | 0 / 기대 2700 | 2700 | 0 | 0 | ACTIVE [] | 0/1 | 0 | 7.34 / 318.27 / 590.22 / 1157.13 | 1342.31 |
| new-chain-team-cross-year | team (100명 × 30) | 해를 넘김 | 0 / 기대 1891 | 2700 | 0 | 0 | ACTIVE [] | 0/1 | 0 | 7.31 / 355.58 / 622.62 / 1671.04 | 1344.86 |
| new-chain-ref | ref (20명 × 5, 200ms 간격) | 같은 해 | 0 / 기대 57 | 80 | 0 | 0 | ACTIVE [] | 0/1 | 0 | 5.88 / 6.46 / 6.98 / 9.09 | 5.05 |

## A-exp-now-C19-rate-cut

| 경우 | 수준 | 경계 | 새 요율 적립 / 기대(회차별) | 새 요율 거절 | 경계 앞 접수 적립 | 요율 오적용 | 최종 상태와 이력 | 불변 조건 통과 | 교착 | 호출 p50 / p95 / p99 / 최대(ms) | 처리량(건/초) |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| cut-team | team (100명 × 30) | 같은 해 | 2700 / 기대 2700 | 0 | 300 | 2700 | ACTIVE [] | 0/1 | 0 | 452.7 / 586.1 / 913.01 / 1342.39 | 213.66 |
| cut-ref | ref (20명 × 5, 200ms 간격) | 같은 해 | 80 / 기대 80 | 0 | 20 | 80 | ACTIVE [] | 0/1 | 0 | 10.55 / 12.19 / 13.7 / 14.42 | 5.05 |

## A-lock-C19-new-month (락 대기 로그 진단)

락 대기 로그(DB 가 직접 잰 대기, 임계 5ms 이상만)

| 경우 | 대기 건수(회차별) | 합계 ms(중앙) | p50 ms(중앙) | 최대 ms | 대기 대상(합) | 교착(회차별) | 불변 조건 통과 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| new-chain-team | 23887, 23935 | 146160.18 | 6.08 | 25.77 | transaction 44237, tuple 3585 | 0, 0 | 2/2 |
| new-notice-team | 23891, 23919 | 146601.13 | 6.05 | 249.41 | transaction 44257, tuple 3553 | 0, 0 | 2/2 |
| new-chain-team-cross-year | 20899, 20858 | 126276.05 | 5.97 | 40.7 | transaction 38624, tuple 3133 | 0, 0 | 1/2 |
| new-chain-ref | 0, 0 | 0 | 0 | 0 | - | 0, 0 | 2/2 |

막은 쪽 ← 막힌 쪽(DB 표집 합산, 상위 3)
- 12305회: COMMIT <- update cashback_annual_budget cab1_0 set reserved_amount=(cab1_0.reserved_amount+$1) where cab1_0.bu
- 7732회: update cashback_annual_budget cab1_0 set reserved_amount=(cab1_0.reserved_amount+$1) where cab1_0.bu <- update cashback_annual_budget cab1_0 set reserved_amount=(cab1_0.reserved_amount+$1) where cab1_0.bu
- 6144회: update cashback_monthly_budget cmb1_0 set status=$1 where cmb1_0.budget_year=$2 and cmb1_0.budget_mo <- update cashback_annual_budget cab1_0 set reserved_amount=(cab1_0.reserved_amount+$1) where cab1_0.bu

## A-lock-C19-rate-cut (락 대기 로그 진단)

락 대기 로그(DB 가 직접 잰 대기, 임계 5ms 이상만)

| 경우 | 대기 건수(회차별) | 합계 ms(중앙) | p50 ms(중앙) | 최대 ms | 대기 대상(합) | 교착(회차별) | 불변 조건 통과 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| cut-team | 23950, 23929 | 149611.59 | 6.22 | 25.24 | transaction 44649, tuple 3230 | 0, 0 | 2/2 |
| cut-ref | 0, 0 | 0 | 0 | 0 | - | 0, 0 | 2/2 |

막은 쪽 ← 막힌 쪽(DB 표집 합산, 상위 3)
- 4020회: COMMIT <- update cashback_annual_budget cab1_0 set reserved_amount=(cab1_0.reserved_amount+$1) where cab1_0.bu
- 3020회: update cashback_annual_budget cab1_0 set reserved_amount=(cab1_0.reserved_amount+$1) where cab1_0.bu <- update cashback_annual_budget cab1_0 set reserved_amount=(cab1_0.reserved_amount+$1) where cab1_0.bu
- 2836회: update cashback_monthly_budget cmb1_0 set status=$1 where cmb1_0.budget_year=$2 and cmb1_0.budget_mo <- update cashback_annual_budget cab1_0 set reserved_amount=(cab1_0.reserved_amount+$1) where cab1_0.bu

## A-proxy-C19-new-month (문장 계측 진단)

문장 계측(진단 실행 10개 파일, 지연·처리량이 아니라 요청 한 건의 몫을 본다)

| 잠그는 순서 | 트랜잭션 수(전체 회차) | 트랜잭션 p50(ms) | 건당 문장 수(p50) | 잠금 보유 p50(ms, 대상별) |
| --- | --- | --- | --- | --- |
| cashback_monthly_limit > cashback_annual_budget > cashback_monthly_budget | 24200 | 28.097 | 15 | cashback_monthly_limit 24.068, cashback_annual_budget 4.608, cashback_monthly_budget 4.023 |

## A-proxy-C19-rate-cut (문장 계측 진단)

문장 계측(진단 실행 4개 파일, 지연·처리량이 아니라 요청 한 건의 몫을 본다)

| 잠그는 순서 | 트랜잭션 수(전체 회차) | 트랜잭션 p50(ms) | 건당 문장 수(p50) | 잠금 보유 p50(ms, 대상별) |
| --- | --- | --- | --- | --- |
| cashback_monthly_limit > cashback_annual_budget > cashback_monthly_budget | 6200 | 11.004 | 13 | cashback_monthly_limit 7.604, cashback_annual_budget 6.239, cashback_monthly_budget 5.599 |

지연은 이 PC(로컬 PostgreSQL, 커넥션 풀 10)의 참고값이다. 호출 지연은 `reserve` 한 번의 시간이다(풀·락 대기 포함).
