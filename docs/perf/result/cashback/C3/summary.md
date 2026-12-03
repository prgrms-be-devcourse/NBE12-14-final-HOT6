# C3 중단 전환 중 적립 결과 (하네스)

요청 N건이 들어오는 중에 월 예산이 중단으로 바뀌는 순간을 만든다. "경우"의 p25 는 요청의 25%가 끝났을 때 중단 요청 3건이 동시에 출발한다는 뜻이다(p0 는 시작과 동시, p75 는 75%). reserve 는 커넥션 풀을 한꺼번에 6건까지만 쓰게 해 중단 요청이 풀 대기에서 밀리지 않게 했다.

- C3-manual: 운영자 긴급 중단 3건 동시. 정상 → 중단 전이는 1건만 성공하고 나머지는 이미 중단됐다는 오류(CSH-012)여야 한다
- C3-sched: 공지 상태에서 중단 예약 시각이 지난 달을 스케줄러 2개가 동시에 처리(공지 → 중단). 전이는 1건만 일어난다
- C3-pay: 결제 전체에서 긴급 중단. 결제는 모두 COMPLETED 이고 적립만 멈춘다
- C3-auto: 운영자 동작 없이 reserve 만으로 자동 전이. 공지선은 남은 예산이 대비금(배정의 10%) 이하, 긴급선은 대비금의 50% 이하. chain 은 배정 10,000 에서 30건째에 공지, 32건째에 중단(32건 적립·28건 거절), notice 는 배정 19,500 에서 59건째에 공지만 되고 60건 모두 적립. 전이 지점과 이력(공지 1건, 중단 1건)이 요청 순서와 상관없이 같아야 한다

판정: ① 중단이 끝난 뒤 출발한 요청 20건은 하나도 적립되지 않는다 ② 확보한 건은 월·연 예산 확보액, 적립 행(PENDING), 한도 사용량에 정확히 남는다 ③ 거절된 건은 BUDGET_EXHAUSTED 로 기록되고 한도가 복원된다 ④ 상태 이력은 전이 한 번에 1건 ⑤ C3-pay 는 추가로 지갑 잔액 = 원장, 원장 2줄. 월 배정은 넉넉해서(요청 20배 분량) 자동 공지선·긴급선은 닿지 않는다.

## C3-auto

| 경우 | 월 배정 | 요청 N | 회차별 적립 / 기대 | 회차별 거절 | 최종 상태 | 상태 이력 | 불변 조건 통과 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| chain | 10000 | 60 | 32, 32, 32, 32, 32 / 기대 32 | 28, 28, 28, 28, 28 | STOPPED | [ACTIVE>NOTICED:AUTO_NOTICE_LINE, NOTICED>STOPPED:AUTO_EMERGENCY_LINE] | 5/5 |
| notice | 19500 | 60 | 60, 60, 60, 60, 60 / 기대 60 | 0, 0, 0, 0, 0 | NOTICED | [ACTIVE>NOTICED:AUTO_NOTICE_LINE] | 5/5 |

## C3-manual

| 경우(중단 시점) | 요청 N | 중단 요청 출발 때 끝난 요청 | 회차별 적립(확보) | 회차별 거절 | 중단 뒤 출발한 20건 | 상태 이력 | 불변 조건 통과 | 중단 호출 실행 p50 | 최대 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| p0 | 60 | 0 | 0, 0, 0, 0, 0 | 60, 60, 60, 60, 60 | 거절 20, 20, 20, 20, 20 | [ACTIVE>STOPPED:OPERATOR_EMERGENCY_STOP] | 5/5 | 8.13ms | 10.27ms |
| p25 | 60 | 15 | 16, 16, 16, 16, 16 | 44, 44, 44, 44, 44 | 거절 20, 20, 20, 20, 20 | [ACTIVE>STOPPED:OPERATOR_EMERGENCY_STOP] | 5/5 | 14.02ms | 16.31ms |
| p50 | 60 | 30 | 31, 31, 31, 31, 31 | 29, 29, 29, 29, 29 | 거절 20, 20, 20, 20, 20 | [ACTIVE>STOPPED:OPERATOR_EMERGENCY_STOP] | 5/5 | 9.99ms | 15.88ms |
| p75 | 60 | 45 | 46, 46, 46, 46, 46 | 14, 14, 14, 14, 14 | 거절 20, 20, 20, 20, 20 | [ACTIVE>STOPPED:OPERATOR_EMERGENCY_STOP] | 5/5 | 13.64ms | 39.19ms |

## C3-pay

| 경우(중단 시점) | 요청 N | 중단 요청 출발 때 끝난 요청 | 회차별 적립(확보) | 회차별 적립 0원 결제 | 중단 뒤 출발한 20건 | 상태 이력 | 불변 조건 통과 | 중단 호출 실행 p50 | 최대 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| p0 | 60 | 0 | 0, 0, 3, 2, 19 | 60, 60, 57, 58, 41 | 0건 적립 0, 0, 0, 0, 0 | [ACTIVE>STOPPED:OPERATOR_EMERGENCY_STOP] | 5/5 | 43.86ms | 287.89ms |
| p25 | 60 | 15 | 32, 27, 30, 27, 27 | 28, 33, 30, 33, 33 | 0건 적립 0, 0, 0, 0, 0 | [ACTIVE>STOPPED:OPERATOR_EMERGENCY_STOP] | 5/5 | 88.25ms | 187.16ms |
| p50 | 60 | 30 | 42, 45, 41, 38, 41 | 18, 15, 19, 22, 19 | 0건 적립 0, 0, 0, 0, 0 | [ACTIVE>STOPPED:OPERATOR_EMERGENCY_STOP] | 5/5 | 84.63ms | 158.25ms |
| p75 | 60 | 45 | 49, 50, 52, 50, 51 | 11, 10, 8, 10, 9 | 0건 적립 0, 0, 0, 0, 0 | [ACTIVE>STOPPED:OPERATOR_EMERGENCY_STOP] | 5/5 | 31.51ms | 47.4ms |

## C3-sched

| 경우(중단 시점) | 요청 N | 중단 요청 출발 때 끝난 요청 | 회차별 적립(확보) | 회차별 거절 | 중단 뒤 출발한 20건 | 상태 이력 | 불변 조건 통과 | 중단 호출 실행 p50 | 최대 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| p0 | 60 | 0 | 0, 0, 0, 0, 0 | 60, 60, 60, 60, 60 | 거절 20, 20, 20, 20, 20 | [ACTIVE>NOTICED:OPERATOR_NOTICE_STOP, NOTICED>STOPPED:SCHEDULED_TIME] | 5/5 | 5.95ms | 8.29ms |
| p25 | 60 | 15 | 16, 16, 16, 16, 16 | 44, 44, 44, 44, 44 | 거절 20, 20, 20, 20, 20 | [ACTIVE>NOTICED:OPERATOR_NOTICE_STOP, NOTICED>STOPPED:SCHEDULED_TIME] | 5/5 | 9.04ms | 14.77ms |
| p50 | 60 | 30 | 31, 31, 31, 31, 31 | 29, 29, 29, 29, 29 | 거절 20, 20, 20, 20, 20 | [ACTIVE>NOTICED:OPERATOR_NOTICE_STOP, NOTICED>STOPPED:SCHEDULED_TIME] | 5/5 | 8.24ms | 13.72ms |
| p75 | 60 | 45 | 46, 46, 46, 46, 46 | 14, 14, 14, 14, 14 | 거절 20, 20, 20, 20, 20 | [ACTIVE>NOTICED:OPERATOR_NOTICE_STOP, NOTICED>STOPPED:SCHEDULED_TIME] | 5/5 | 11.64ms | 14.47ms |

## A-no-status-gate-C3-manual

| 경우(중단 시점) | 요청 N | 중단 요청 출발 때 끝난 요청 | 회차별 적립(확보) | 회차별 거절 | 중단 뒤 출발한 20건 | 상태 이력 | 불변 조건 통과 | 중단 호출 실행 p50 | 최대 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| p0 | 60 | 0 | 60 | 0 | 거절 0 | [ACTIVE>STOPPED:OPERATOR_EMERGENCY_STOP] | 0/1 | - | - |
| p25 | 60 | 15 | 60 | 0 | 거절 0 | [ACTIVE>STOPPED:OPERATOR_EMERGENCY_STOP] | 0/1 | - | - |
| p50 | 60 | 30 | 60 | 0 | 거절 0 | [ACTIVE>STOPPED:OPERATOR_EMERGENCY_STOP] | 0/1 | - | - |
| p75 | 60 | 45 | 60 | 0 | 거절 0 | [ACTIVE>STOPPED:OPERATOR_EMERGENCY_STOP] | 0/1 | - | - |

## A-no-transition-guard-C3-manual

| 경우(중단 시점) | 요청 N | 중단 요청 출발 때 끝난 요청 | 회차별 적립(확보) | 회차별 거절 | 중단 뒤 출발한 20건 | 상태 이력 | 불변 조건 통과 | 중단 호출 실행 p50 | 최대 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| p0 | 60 | 0 | 0 | 60 | 거절 20 | [ACTIVE>STOPPED:OPERATOR_EMERGENCY_STOP, ACTIVE>STOPPED:OPERATOR_EMERGENCY_STOP, ACTIVE>STOPPED:OPERATOR_EMERGENCY_STOP] | 0/1 | - | - |
| p25 | 60 | 15 | 16 | 44 | 거절 20 | [ACTIVE>STOPPED:OPERATOR_EMERGENCY_STOP, ACTIVE>STOPPED:OPERATOR_EMERGENCY_STOP, ACTIVE>STOPPED:OPERATOR_EMERGENCY_STOP] | 0/1 | - | - |
| p50 | 60 | 30 | 31 | 29 | 거절 20 | [ACTIVE>STOPPED:OPERATOR_EMERGENCY_STOP, ACTIVE>STOPPED:OPERATOR_EMERGENCY_STOP, ACTIVE>STOPPED:OPERATOR_EMERGENCY_STOP] | 0/1 | - | - |
| p75 | 60 | 45 | 46 | 14 | 거절 20 | [ACTIVE>STOPPED:OPERATOR_EMERGENCY_STOP, ACTIVE>STOPPED:OPERATOR_EMERGENCY_STOP, ACTIVE>STOPPED:OPERATOR_EMERGENCY_STOP] | 0/1 | - | - |

## A-no-transition-guard-C3-sched

| 경우(중단 시점) | 요청 N | 중단 요청 출발 때 끝난 요청 | 회차별 적립(확보) | 회차별 거절 | 중단 뒤 출발한 20건 | 상태 이력 | 불변 조건 통과 | 중단 호출 실행 p50 | 최대 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| p0 | 60 | 0 | 0 | 60 | 거절 20 | [ACTIVE>NOTICED:OPERATOR_NOTICE_STOP, NOTICED>STOPPED:SCHEDULED_TIME, NOTICED>STOPPED:SCHEDULED_TIME, NOTICED>STOPPED:SCHEDULED_TIME] | 0/1 | - | - |
| p25 | 60 | 15 | 16 | 44 | 거절 20 | [ACTIVE>NOTICED:OPERATOR_NOTICE_STOP, NOTICED>STOPPED:SCHEDULED_TIME, NOTICED>STOPPED:SCHEDULED_TIME, NOTICED>STOPPED:SCHEDULED_TIME] | 0/1 | - | - |
| p50 | 60 | 30 | 31 | 29 | 거절 20 | [ACTIVE>NOTICED:OPERATOR_NOTICE_STOP, NOTICED>STOPPED:SCHEDULED_TIME, NOTICED>STOPPED:SCHEDULED_TIME, NOTICED>STOPPED:SCHEDULED_TIME] | 0/1 | - | - |
| p75 | 60 | 45 | 46 | 14 | 거절 20 | [ACTIVE>NOTICED:OPERATOR_NOTICE_STOP, NOTICED>STOPPED:SCHEDULED_TIME, NOTICED>STOPPED:SCHEDULED_TIME, NOTICED>STOPPED:SCHEDULED_TIME] | 0/1 | - | - |

지연은 참고값이다. 중단 호출 실행 시간은 중단 요청이 출발한 뒤 끝날 때까지(요청 N%가 끝나길 기다린 시간은 뺌)이며 예산 행 잠금과 풀을 기다린 시간을 포함한다. 보호 장치를 뺀 실험(A-) 폴더는 1라운드이고 이 칸이 없을 수 있다.
