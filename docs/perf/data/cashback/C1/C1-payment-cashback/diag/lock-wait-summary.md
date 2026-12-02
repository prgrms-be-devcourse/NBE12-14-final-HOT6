# C1 HTTP 락 대기 로그 진단 실행 (k6, 12/2 17:10경)

조건: c1-payment-cashback-limit, 80/s·100/s 각 60초, 이용자 300명, 금액 1,000원 고정. DB 설정 log_lock_waits=on, deadlock_timeout=5ms(측정 뒤 원래대로 복원). 이 실행의 지연·TPS 는 쓰지 않는다(한계 TPS 값은 limit/ 의 3회).

```
건수 5227 총 대기(ms) 48241
ShareLock / cashback_annual_budget 건수 4801 합계 44778ms 평균 9.3 최대 57.576
ExclusiveLock / (unknown) 건수 354 합계 2789ms 평균 7.9 최대 24.736
AccessExclusiveLock / (unknown) 건수 42 합계 498ms 평균 11.9 최대 25.616
ShareLock / users 건수 30 합계 175ms 평균 5.8 최대 9.66
```

5ms 미만 대기는 기록되지 않는다. 데드락 0건.
