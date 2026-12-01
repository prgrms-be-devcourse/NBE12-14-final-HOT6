-- 시드 스크립트가 만든 시연 결제를 지난달로 옮기는 SQL (psql 로 실행)
--
-- 왜 필요한가: 결제 완료 시각은 API 를 부른 시각으로 기록되어, 오늘 만든 결제는 이번 달 결제가 된다. 월 정산은 지난달까지만 실행할 수 있으므로,
-- 시연에서 월 정산을 실행해 보이려면 결제가 지난달에 있어야 한다.
--
-- 무엇을 하나: 데모 이용자의 이번 달 결제 전부를 같은 간격으로 지난달 3일부터 하루 단위로 펼쳐 옮긴다. 결제에 딸린 QR, 지갑 원장, 캐시백 적립의 시각은
-- 결제와 같은 만큼 옮기고, 충전과 그 원장은 첫 결제 전날로 옮긴다. 금액과 순서는 바꾸지 않는다.
--
-- 안전장치(하나라도 어기면 오류로 멈추고 아무것도 바뀌지 않는다)
--   - 옮길 결제가 없으면 멈춘다. 이미 옮겼다면 이번 달 결제가 없으므로 다시 실행해도 아무것도 바꾸지 않고 멈춘다.
--   - 캐시백을 적립한 결제가 섞여 있으면 멈춘다. 적립이 있으면 월 예산과 연 예산을 달 사이에 옮겨야 해서 이 스크립트가 다루지 않는다.
--     시드 스크립트는 적립 대상이 아닌 가맹점에서만 결제를 만든다.
--   - 옮긴 뒤에도 데모 지갑에 이번 달 날짜가 남아 있으면 멈춘다.
--
-- 사용법(서버나 로컬에서):
--   psql -h <주소> -U devpay -d devpay -f scripts/demo-seed/backdate-payments.sql
-- 실행한 뒤에는 어드민에서 일 정산을 지난달의 첫 결제일(기본 3일)로 먼저 실행하고, 이어서 지난달 마지막 날로 실행한 다음 월 정산과 대사를 실행한다.

\set ON_ERROR_STOP on
\set user_like 'demo-user%@devpay-demo.kr'
\set owner_like 'demo-owner%@devpay-demo.kr'
\set first_day 3
\set span_days 24

begin;

-- 지난달 first_day 일 09시. 날짜는 한국 시간 기준이다
create temp table _anchor on commit drop as
select date_trunc('month', now() at time zone 'Asia/Seoul') as this_month_start,
       date_trunc('month', now() at time zone 'Asia/Seoul') - interval '1 month'
         + (:first_day - 1) * interval '1 day' + interval '9 hours' as target_start;

create temp table _wallets on commit drop as
select w.id as wallet_id
from wallet w join users u on u.id = w.user_id
where u.email like :'user_like';

create temp table _plan on commit drop as
select p.id as payment_id,
       p.completed_at as old_completed,
       row_number() over (order by p.id) as rn,
       count(*) over () as cnt
from payment p, _anchor a
where p.wallet_id in (select wallet_id from _wallets)
  and p.status in ('COMPLETED', 'CANCELED')
  and p.completed_at >= a.this_month_start;

do $$
begin
  if (select count(*) from _plan) = 0 then
    raise exception '옮길 결제가 없습니다(데모 이용자의 이번 달 결제가 없거나 이미 옮겼습니다)';
  end if;
  if exists (
    select 1 from _plan pl join cashback_earning e on e.payment_id = pl.payment_id
    where e.status <> 'EXCLUDED') then
    raise exception '캐시백을 적립한 결제가 섞여 있어 옮길 수 없습니다(적립 대상이 아닌 가맹점의 결제만 옮깁니다)';
  end if;
end $$;

alter table _plan add column delta interval;
update _plan pl set delta =
  ((select target_start from _anchor)
     + (pl.rn - 1) * (:span_days * 86400.0 / pl.cnt) * interval '1 second') - pl.old_completed;

update payment p set
  requested_at = p.requested_at + pl.delta,
  completed_at = p.completed_at + pl.delta,
  canceled_at = p.canceled_at + pl.delta,
  cashback_payable_at = p.cashback_payable_at + pl.delta
from _plan pl where p.id = pl.payment_id;

update qr_code q set
  created_at = q.created_at + pl.delta,
  expires_at = q.expires_at + pl.delta,
  used_at = q.used_at + pl.delta
from _plan pl join payment p on p.id = pl.payment_id
where q.token = p.qr_token;

update wallet_transaction wt set created_at = wt.created_at + pl.delta
from _plan pl
where wt.payment_id = pl.payment_id
   or (wt.type in ('PAYMENT_DEVMONEY', 'PAYMENT_CANCEL_DEVMONEY') and wt.ref_key = pl.payment_id);

update cashback_earning e set
  requested_at = e.requested_at + pl.delta,
  payable_at = e.payable_at + pl.delta,
  paid_at = e.paid_at + pl.delta,
  canceled_at = e.canceled_at + pl.delta,
  created_at = e.created_at + pl.delta
from _plan pl where e.payment_id = pl.payment_id;

-- 충전은 첫 결제보다 앞서야 하므로 첫 결제 전날에 1분 간격으로 모은다. 지갑 원장과 계좌 원장도 같은 시각으로 맞춘다
create temp table _charge_plan on commit drop as
select c.id as charge_id,
       (select target_start from _anchor) - interval '1 day'
         + row_number() over (order by c.id) * interval '1 minute' as new_created
from charge c
where c.wallet_id in (select wallet_id from _wallets)
  and c.created_at >= (select this_month_start from _anchor);

update charge c set created_at = cp.new_created
from _charge_plan cp where c.id = cp.charge_id;

update wallet_transaction wt set created_at = cp.new_created
from _charge_plan cp where wt.type = 'CHARGE' and wt.ref_key = cp.charge_id;

update account_transaction atx set created_at = cp.new_created
from _charge_plan cp where atx.type = 'CHARGE' and atx.ref_key = cp.charge_id;

-- 데모 점주의 가맹점은 첫 거래보다 앞서 등록한 것으로 보이게 한다
update merchant m set created_at = (select target_start from _anchor) - interval '10 days'
where m.owner_id in (select id from users where email like :'owner_like')
  and m.created_at >= (select this_month_start from _anchor);

do $$
begin
  if exists (select 1 from wallet_transaction wt
             where wt.wallet_id in (select wallet_id from _wallets)
               and wt.created_at >= (select this_month_start from _anchor))
     or exists (select 1 from payment p
                where p.wallet_id in (select wallet_id from _wallets)
                  and p.completed_at >= (select this_month_start from _anchor))
     or exists (select 1 from charge c
                where c.wallet_id in (select wallet_id from _wallets)
                  and c.created_at >= (select this_month_start from _anchor)) then
    raise exception '데모 지갑에 이번 달 날짜가 남아 있습니다. 변경을 취소합니다';
  end if;
end $$;

-- 결과: 옮긴 결제의 날짜 범위와 건수
select count(*) as payments, min(completed_at) as first_completed, max(completed_at) as last_completed
from payment where id in (select payment_id from _plan);

commit;
