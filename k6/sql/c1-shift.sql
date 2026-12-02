-- 부하 측정(R1-payment) 뒤에 오늘 만들어진 부하용 계정의 결제 시각을 하루 앞으로 당겨 "어제 매출"로 만든다.
-- 일 정산은 어제까지만 실행할 수 있어서, 이 단계 없이는 방금 한 부하를 정산에 넘길 수 없다.
-- 로컬 DB 전용. 사용: docker exec -i devpay-db psql -U devpay -d devpay -v ON_ERROR_STOP=1 < k6/sql/c1-shift.sql
--
-- 서버는 한국 시간(KST)으로 날짜를 정하는데 DB 컨테이너는 UTC 라서 current_date 를 쓰면 하루 어긋난다. 그래서 KST 날짜를 직접 구한다.
-- 어제에 이미 일 정산이 있으면 새로 당긴 결제가 그 정산에서 빠지므로 중단한다. 다시 측정하려면 먼저 그 정산을 지운다.
-- 한 달 경계(오늘이 1일)에 실행하면 월 예산 집계가 달라지므로 그날은 피한다.
DO $$
DECLARE
  today date := (now() AT TIME ZONE 'Asia/Seoul')::date;
  moved integer;
BEGIN
  IF EXISTS (SELECT 1 FROM daily_settlement WHERE settlement_date = today - 1) THEN
    RAISE EXCEPTION '어제(%)의 일 정산이 이미 있다. 지우고 다시 실행한다', today - 1;
  END IF;
  IF EXTRACT(day FROM today) = 1 THEN
    RAISE EXCEPTION '오늘이 1일이라 월 경계를 넘는다. 다른 날 실행한다';
  END IF;

  UPDATE payment p
     SET requested_at = p.requested_at - interval '1 day',
         completed_at = p.completed_at - interval '1 day',
         canceled_at = p.canceled_at - interval '1 day'
   WHERE p.requested_at >= today
     AND p.wallet_id IN (
       SELECT w.id FROM wallet w JOIN users u ON u.id = w.user_id WHERE u.email LIKE 'load-user%@load.local');
  GET DIAGNOSTICS moved = ROW_COUNT;
  RAISE NOTICE '하루 앞으로 당긴 결제: %건 (% -> %)', moved, today, today - 1;
END $$;
