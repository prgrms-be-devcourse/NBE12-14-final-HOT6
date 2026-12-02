import type { ReconciliationType } from "@/lib/types";

export type ReconGuide = {
  meaning: string;
  causes: string[];
  steps: string[];
  query: string;
};

const DEVMONEY_TYPES = "'CHARGE', 'REFUND', 'PAYMENT_DEVMONEY', 'PAYMENT_CANCEL_DEVMONEY'";
const CASHBACK_TYPES = "'PAYMENT_CASHBACK', 'PAYMENT_CANCEL_CASHBACK', 'CASHBACK_EARN', 'CASHBACK_CLAWBACK'";

// 대사는 읽기 전용이라 자동으로 고치지 않는다. 운영 데이터의 원장 행은 지우거나 고치지 않고, 원인을 확인한 뒤 담당자와 처리 방법을 정한다
const NO_EDIT = "운영 데이터의 원장 행은 지우거나 고치지 말고, 원인을 확인한 뒤 담당자와 처리 방법을 정해요. 시연용 테스트 데이터가 원인이면 정리한 뒤 대사를 다시 실행해요";

export const GUIDES: Record<ReconciliationType, ReconGuide> = {
  ACCOUNT_BALANCE: {
    meaning: "모의계좌 잔액이 계좌 원장(account_transaction)의 합과 같은지 비교해요",
    causes: ["원장에 남기지 않고 잔액만 바꾼 경우(DB를 직접 수정한 경우 등)", "잔액 갱신과 원장 기록 중 한쪽만 반영된 경우", "옛 테스트 데이터가 남아 있는 경우"],
    steps: ["확인 쿼리로 잔액과 원장 합의 차이를 확인해요", "차이가 나는 계좌의 최근 원장을 보고 빠졌거나 중복된 행을 찾아요", NO_EDIT],
    query: `select a.id, a.balance, coalesce(sum(t.amount), 0) as ledger_sum
from account a
left join account_transaction t on t.account_id = a.id
group by a.id, a.balance
having a.balance <> coalesce(sum(t.amount), 0)
order by a.id;`,
  },
  DEVMONEY_BALANCE: {
    meaning: "지갑의 데브머니 잔액이 데브머니 거래 원장(wallet_transaction)의 합과 같은지 비교해요",
    causes: ["원장에 남기지 않고 잔액만 바꾼 경우", "결제나 취소, 충전, 환불 중 한쪽만 반영된 경우", "옛 테스트 데이터가 남아 있는 경우"],
    steps: ["확인 쿼리로 잔액과 원장 합의 차이를 확인해요", "차이가 나는 지갑의 최근 거래 원장을 보고 빠졌거나 중복된 행을 찾아요", NO_EDIT],
    query: `select w.id, w.balance, coalesce(sum(t.amount), 0) as ledger_sum
from wallet w
left join wallet_transaction t
  on t.wallet_id = w.id and t.type in (${DEVMONEY_TYPES})
group by w.id, w.balance
having w.balance <> coalesce(sum(t.amount), 0)
order by w.id;`,
  },
  CASHBACK_BALANCE: {
    meaning: "지갑의 캐시백 잔액이 캐시백 거래 원장(wallet_transaction)의 합과 같은지 비교해요. 회수로 잔액이 음수가 되어도 그대로 비교해요",
    causes: ["캐시백 지급이나 회수가 원장에 남지 않은 경우", "결제에서 캐시백을 쓰거나 되돌린 기록이 한쪽만 반영된 경우", "옛 테스트 데이터가 남아 있는 경우"],
    steps: ["확인 쿼리로 잔액과 원장 합의 차이를 확인해요", "차이가 나는 지갑의 캐시백 원장을 보고 빠졌거나 중복된 행을 찾아요", NO_EDIT],
    query: `select w.id, w.cashback_balance, coalesce(sum(t.amount), 0) as ledger_sum
from wallet w
left join wallet_transaction t
  on t.wallet_id = w.id and t.type in (${CASHBACK_TYPES})
group by w.id, w.cashback_balance
having w.cashback_balance <> coalesce(sum(t.amount), 0)
order by w.id;`,
  },
  CASHBACK_EARNING: {
    meaning: "기준일에 바뀐 적립 건이 상태에 맞는 원장 기록을 가졌는지 비교해요. 지급 완료는 적립 입금 1건, 회수는 적립 입금과 회수 차감 각 1건이 있어야 하고, 그 밖의 상태는 기록이 없어야 해요",
    causes: ["지급 배치가 상태만 바꾸고 원장을 남기지 못한 경우", "상태를 DB에서 직접 바꾼 경우", "같은 적립 건의 원장이 금액이나 지갑이 다르게 기록된 경우"],
    steps: ["불일치 대상의 적립 건 번호를 아래 쿼리의 <번호>에 넣어 실행해요", "상태가 PAID이면 earn_rows 1, clawback_rows 0이어야 해요. CLAWED_BACK이면 둘 다 1이고, 그 밖의 상태는 둘 다 0이어야 해요", NO_EDIT],
    query: `select e.id, e.status, e.amount, e.wallet_id, e.payment_id, e.paid_at,
       (select count(*) from wallet_transaction t
         where t.type = 'CASHBACK_EARN' and t.ref_key = e.id) as earn_rows,
       (select count(*) from wallet_transaction t
         where t.type = 'CASHBACK_CLAWBACK' and t.ref_key = e.id) as clawback_rows
from cashback_earning e
where e.id = <번호>;`,
  },
  CASHBACK_BUDGET: {
    meaning: "월·연 예산의 확보 금액이 지급 대기 적립 건의 합과, 지급 금액이 지급 완료와 회수 적립 건의 합과 같은지 비교해요",
    causes: ["적립 건의 상태가 바뀌었는데 예산 금액이 함께 바뀌지 않은 경우", "예산 금액을 DB에서 직접 바꾼 경우", "옛 테스트 데이터나 다른 방식으로 만든 데이터가 섞인 경우"],
    steps: ["확인 쿼리의 두 값(예산 금액과 적립 건 합)의 차이를 확인해요", "차이가 나는 달의 적립 건 상태를 보고 어느 건이 빠졌거나 더해졌는지 찾아요", NO_EDIT],
    query: `-- 월 예산
select m.budget_year, m.budget_month,
       m.reserved_amount,
       (select coalesce(sum(e.amount), 0) from cashback_earning e
         where e.status = 'PENDING'
           and extract(year from e.limit_month) = m.budget_year
           and extract(month from e.limit_month) = m.budget_month) as pending_sum,
       m.paid_amount,
       (select coalesce(sum(e.amount), 0) from cashback_earning e
         where e.status in ('PAID', 'CLAWED_BACK')
           and extract(year from e.limit_month) = m.budget_year
           and extract(month from e.limit_month) = m.budget_month) as paid_sum
from cashback_monthly_budget m
order by m.budget_year, m.budget_month;

-- 연 예산
select a.budget_year,
       a.reserved_amount,
       (select coalesce(sum(e.amount), 0) from cashback_earning e
         where e.status = 'PENDING' and extract(year from e.limit_month) = a.budget_year) as pending_sum,
       a.paid_amount,
       (select coalesce(sum(e.amount), 0) from cashback_earning e
         where e.status in ('PAID', 'CLAWED_BACK') and extract(year from e.limit_month) = a.budget_year) as paid_sum
from cashback_annual_budget a
order by a.budget_year;`,
  },
  CHARGE_TRANSFER: {
    meaning: "기준일의 충전마다 지갑 원장 입금액과 계좌 원장 차감액이 충전액과 같은지 비교해요",
    causes: ["충전 기록은 있는데 지갑 원장이나 계좌 원장이 남지 않은 경우", "원장의 지갑이나 금액이 충전과 다른 경우", "충전 도중에 오류가 나서 일부만 반영된 경우"],
    steps: ["불일치 대상의 충전 번호를 아래 쿼리의 <번호>에 넣어 실행해요", "wallet_ledger는 충전액과 같고 account_ledger는 충전액의 음수여야 해요. 비어 있으면 그 원장이 없는 것이에요", NO_EDIT],
    query: `select c.id, c.wallet_id, c.amount, c.created_at,
       w.amount as wallet_ledger,
       a.amount as account_ledger
from charge c
left join wallet_transaction w on w.type = 'CHARGE' and w.ref_key = c.id
left join account_transaction a on a.type = 'CHARGE' and a.ref_key = c.id
where c.id = <번호>;`,
  },
  REFUND_TRANSFER: {
    meaning: "기준일의 환불마다 지갑 원장 차감액과 계좌 원장 입금액이 환불액과 같은지 비교해요",
    causes: ["환불 기록은 있는데 지갑 원장이나 계좌 원장이 남지 않은 경우", "원장의 지갑이나 금액이 환불과 다른 경우", "환불 도중에 오류가 나서 일부만 반영된 경우"],
    steps: ["불일치 대상의 환불 번호를 아래 쿼리의 <번호>에 넣어 실행해요", "wallet_ledger는 환불액의 음수이고 account_ledger는 환불액과 같아야 해요. 비어 있으면 그 원장이 없는 것이에요", NO_EDIT],
    query: `select r.id, r.wallet_id, r.amount, r.created_at,
       w.amount as wallet_ledger,
       a.amount as account_ledger
from refund r
left join wallet_transaction w on w.type = 'REFUND' and w.ref_key = r.id
left join account_transaction a on a.type = 'REFUND' and a.ref_key = r.id
where r.id = <번호>;`,
  },
  DAILY_NET_SALES: {
    meaning: "일 정산 장부의 결제, 취소, 순매출이 결제 원본을 다시 집계한 값과 같은지 비교해요",
    causes: ["일 정산을 실행한 뒤에 그 날짜의 결제나 취소가 더 생긴 경우", "결제 시각이나 상태를 DB에서 직접 바꾼 경우", "일 정산 장부가 없는데 그 날짜에 결제가 있는 경우"],
    steps: ["불일치 대상의 가맹점 번호를 <번호>에, 대사 기준일을 <기준일>(예: 2026-11-30)에 넣어 실행해요", "payment_total과 payment_sum, cancel_total과 cancel_sum이 같아야 해요. 결과가 없으면 그 날짜의 일 정산이 없는 것이니 일 정산을 먼저 실행해요", NO_EDIT],
    query: `select d.merchant_id, d.settlement_date,
       d.payment_total, d.cancel_total, d.net_sales,
       (select coalesce(sum(p.amount), 0) from payment p
         where p.merchant_id = d.merchant_id and p.status in ('COMPLETED', 'CANCELED')
           and p.completed_at >= d.settlement_date and p.completed_at < d.settlement_date + 1) as payment_sum,
       (select coalesce(sum(p.amount), 0) from payment p
         where p.merchant_id = d.merchant_id and p.status = 'CANCELED'
           and p.canceled_at >= d.settlement_date and p.canceled_at < d.settlement_date + 1) as cancel_sum
from daily_settlement d
where d.merchant_id = <번호> and d.settlement_date = '<기준일>';`,
  },
  SETTLEMENT_CARRY: {
    meaning: "확정액과 이월이 순매출과 전일 이월로 설명되는지, 전일 이월이 어제 장부와 이어지는지 비교해요",
    causes: ["하루 건너뛰고 일 정산을 실행해서 전일 장부가 없는 경우", "일 정산 장부의 금액을 DB에서 직접 바꾼 경우", "어제 부족분(이월)이 있는데 오늘 장부가 만들어지지 않은 경우"],
    steps: ["불일치 대상의 가맹점 번호를 <번호>에, 대사 기준일을 <기준일>에 넣어 실행해요", "어제의 carry_out이 기준일의 carry_in과 같아야 하고, confirmed_amount + carry_out이 net_sales + carry_in과 같아야 해요", "장부가 빠진 날이 있으면 일 정산을 그 날짜부터 다시 실행해요(이미 있는 정산은 건너뛰어요)"],
    query: `select d.settlement_date, d.net_sales, d.carry_in, d.confirmed_amount, d.carry_out
from daily_settlement d
where d.merchant_id = <번호>
  and d.settlement_date between '<기준일>'::date - 1 and '<기준일>'::date
order by d.settlement_date;`,
  },
  MONTHLY_PAYOUT: {
    meaning: "월 지급액이 일 정산 확정액의 합에서 해지 차감액을 뺀 값과, 지급 완료 건은 점주 계좌 원장의 정산 입금과 같은지 비교해요. 해지 차감이 없는 달은 차감액이 0이에요. 대상은 기준일까지 끝난 가장 최근 달이에요",
    causes: ["MISSING: 그 달의 월 정산 건이 없어요. 월 정산을 아직 실행하지 않았거나 지급 대상 금액이 있는데 건이 만들어지지 않았어요", "AMOUNT: 월 지급액이 일 정산 확정액의 합에서 해지 차감액을 뺀 값과 달라요. 월 정산 뒤에 일 정산이나 해지 차감이 바뀌었을 수 있어요", "LEDGER: 지급 완료인데 점주 계좌 원장에 같은 금액의 정산 입금(SETTLEMENT_PAYOUT)이 없어요. 옛 테스트 데이터가 남은 경우에 자주 보여요"],
    steps: ["불일치 대상의 가맹점 번호를 아래 쿼리의 <번호>에 넣어 실행해요", "payout_amount가 expected_payout(confirmed_sum - deduction_sum)과 같고, 지급 완료(PAID)이면 payout_ledger도 같아야 해요. 해지 차감이 있는 달은 payout_amount가 confirmed_sum보다 작은 것이 정상이에요", "MISSING이면 월 정산을 그 달로 실행해요(이미 있는 정산은 건너뛰어요). 그 밖의 경우는 원인을 확인한 뒤 담당자와 처리 방법을 정해요"],
    query: `select s.*, s.confirmed_sum - s.deduction_sum as expected_payout
from (
  select m.id, m.settlement_month, m.payout_amount, m.status, m.paid_at,
         (select coalesce(sum(d.confirmed_amount), 0) from daily_settlement d
           where d.merchant_id = m.merchant_id
             and d.settlement_date >= m.settlement_month
             and d.settlement_date < m.settlement_month + interval '1 month') as confirmed_sum,
         (select coalesce(sum(x.amount), 0) from merchant_closure_deduction x
           where x.merchant_id = m.merchant_id
             and x.settlement_month = m.settlement_month) as deduction_sum,
         (select t.amount from account_transaction t
           where t.type = 'SETTLEMENT_PAYOUT' and t.ref_key = m.id) as payout_ledger
  from monthly_settlement m
  where m.merchant_id = <번호>
) s
order by s.settlement_month desc;`,
  },
  MERCHANT_CLOSURE: {
    meaning: "해지가 끝난 가맹점마다 돈 관계가 빠짐없이 정리됐는지 비교해요",
    causes: ["REQUEST: 해지 신청 기록이 없어요", "PENDING: 지급이 끝나지 않은 월 정산이 남아 있어요", "AFTER: 해지 신청 뒤에 결제나 취소가 일 정산에 반영됐어요", "DEDUCTION: 해지 차감액이 신청일 마지막 일 정산의 부족분과 달라요", "PAYOUT: 일 정산 확정액에서 차감액을 뺀 값이 월 지급액의 합과 달라요"],
    steps: ["불일치 대상의 가맹점 번호를 아래 쿼리의 <번호>에 넣어 실행해요", "unpaid_monthly가 0이고, confirmed_sum - deduction_sum이 payout_sum과 같아야 해요", "해지 정산에서 보류된 가맹점이면 부족분이 정리될 때까지 해지가 끝나지 않아요. 그 밖의 경우는 원인을 확인한 뒤 담당자와 처리 방법을 정해요"],
    query: `select c.merchant_id, c.requested_at, c.closed_at,
       (select count(*) from monthly_settlement m
         where m.merchant_id = c.merchant_id and m.status <> 'PAID') as unpaid_monthly,
       (select coalesce(sum(x.amount), 0) from merchant_closure_deduction x
         where x.merchant_id = c.merchant_id) as deduction_sum,
       (select coalesce(sum(d.confirmed_amount), 0) from daily_settlement d
         where d.merchant_id = c.merchant_id) as confirmed_sum,
       (select coalesce(sum(m.payout_amount), 0) from monthly_settlement m
         where m.merchant_id = c.merchant_id) as payout_sum
from merchant_closure c
where c.merchant_id = <번호>;`,
  },
};

const TARGET_LABEL: Record<string, string> = {
  accountId: "계좌",
  walletId: "지갑",
  earningId: "적립 건",
  chargeId: "충전",
  refundId: "환불",
  merchantId: "가맹점",
};

const REASON_LABEL: Record<string, string> = {
  MISSING: "월 정산 건이 없어요",
  AMOUNT: "월 지급액이 일 정산 확정액과 달라요",
  LEDGER: "점주 계좌 원장의 정산 입금이 없거나 금액이 달라요",
  REQUEST: "해지 신청 기록이 없어요",
  PENDING: "지급이 끝나지 않은 월 정산이 남아 있어요",
  AFTER: "해지 신청 뒤에 결제나 취소가 반영됐어요",
  DEDUCTION: "해지 차감액이 부족분과 달라요",
  PAYOUT: "확정액에서 차감액을 뺀 값이 월 지급액과 달라요",
  RESERVED: "확보 금액이 지급 대기 적립 건의 합과 달라요",
  PAID: "지급 금액이 지급 완료·회수 적립 건의 합과 달라요",
};

// 서버가 남긴 불일치 대상("merchantId=6:LEDGER")을 읽기 쉬운 문장으로 바꾼다. 모르는 형식은 그대로 둔다
export function describeRef(ref: string): string {
  const m = /^(\w+)=([^:]+)(?::(\w+))?$/.exec(ref.trim());
  if (!m) return ref;
  const [, key, value, reason] = m;
  let target: string;
  if (key === "month") {
    const [y, mo] = value.split("-");
    target = `${y}년 ${Number(mo)}월 예산`;
  } else if (key === "year") {
    target = `${value}년 연 예산`;
  } else {
    target = `${TARGET_LABEL[key] ?? key} #${value}`;
  }
  return reason ? `${target}: ${REASON_LABEL[reason] ?? reason}` : target;
}
