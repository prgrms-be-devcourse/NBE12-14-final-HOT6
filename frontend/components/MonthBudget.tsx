"use client";

import Link from "next/link";
import { useState } from "react";
import BudgetGauge from "@/components/BudgetGauge";
import ConfirmButton from "@/components/ConfirmButton";
import EmergencyMargin from "@/components/EmergencyMargin";
import TitleSelect from "@/components/TitleSelect";
import { listMonthlyBudgets, thisYearMonth, transferBudget } from "@/lib/adminApi";
import { won } from "@/lib/format";
import { useLoad } from "@/lib/useLoad";

const digits = (v: string) => Number(v.replace(/\D/g, "")) || 0;

type Props = { year: number; thisMonth: number; onFlash: (message: string) => void; onChanged: () => void };

// 고른 달의 예산 현황과 남은 예산 이월. 연도와 달을 따로 고른다
export default function MonthBudget({ year: thisYear, thisMonth, onFlash, onChanged }: Props) {
  const [year, setYear] = useState(thisYear);
  const [month, setMonth] = useState(thisMonth);
  const load = useLoad(() => listMonthlyBudgets(year), [year]);
  const now = thisYearMonth();
  const [moveAmount, setMoveAmount] = useState(0);

  const cur = load.data?.find((m) => m.budgetMonth === month);
  const total = cur ? cur.allocatedAmount + cur.carriedInAmount - cur.carriedOutAmount : 0;
  const left = cur?.remainingAmount ?? 0;

  // 실패는 확인 창이 보여 주도록 오류를 그대로 던진다
  const move = async () => {
    await transferBudget(year, month, moveAmount);
    onFlash(`${month}월의 남은 예산 ${won(moveAmount)}을 다음 달로 이월했습니다`);
    setMoveAmount(0);
    load.reload();
    onChanged();
  };

  return (
    <section className="card space-y-3 !p-5" aria-label={`${month}월 예산`}>
      <h2 className="flex items-center gap-1">
        <TitleSelect
          label="보는 연도"
          value={year}
          options={[thisYear - 1, thisYear, thisYear + 1].map((y) => ({ value: y, text: `${y}년` }))}
          onChange={(y) => { setYear(y); setMoveAmount(0); }}
        />
        <TitleSelect
          label="보는 달"
          value={month}
          options={Array.from({ length: 12 }, (_, i) => ({ value: i + 1, text: `${i + 1}월` }))}
          onChange={(m) => { setMonth(m); setMoveAmount(0); }}
        />
      </h2>
      {cur && (
        <div className="flex min-h-10 flex-wrap items-center gap-2 text-sm">
          <span className="font-bold">월 예산</span>
          <span className="text-lg font-bold tabular-nums">{won(total)}</span>
        </div>
      )}

      {load.error && <p role="alert" className="rounded-lg bg-red-50 px-3 py-2 text-[13px] font-medium text-red-600">{load.error}</p>}
      {!load.data && load.loading && <p role="status" className="note">예산을 불러오는 중…</p>}
      {load.data && !cur && (
        <p className="note rounded-lg bg-slate-50 px-3 py-4 text-center">
          {month}월은 아직 배정된 예산이 없어요. <Link href="/admin/budget?tab=plan" className="font-bold underline">연간 계획</Link>에서 금액을 넣고 저장해 주세요.
        </p>
      )}
      {cur && (
        <>
          <BudgetGauge total={total} paid={cur.paidAmount} reserved={cur.reservedAmount} remaining={left} contingency={cur.contingencyAmount} />
          {year === now.year && month === now.month && <EmergencyMargin remaining={left} contingency={cur.contingencyAmount} emergencyRatio={cur.emergencyPercent / 100} />}
          {left < 0 && <p role="alert" className="rounded-lg bg-red-50 px-3 py-2 text-[13px] font-medium text-red-600">배정이 부족해요.</p>}
          <div className="flex flex-wrap items-center gap-2 border-t border-slate-100 pt-3 text-sm">
            <span className="text-slate-600">남은 예산을 다음 달로</span>
            <input className="field !w-36 text-right tabular-nums" inputMode="numeric" value={moveAmount.toLocaleString("ko-KR")} onChange={(e) => setMoveAmount(digits(e.target.value))} aria-label="이월 금액" />
            <span>원</span>
            <ConfirmButton
              label="예산 이월"
              disabled={moveAmount <= 0 || moveAmount > left}
              message={`${month}월의 남은 예산 ${won(moveAmount)}을 다음 달로 이월해요. 되돌릴 수 없고, 이월한 달은 배정을 바꿀 수 없어요. 진행할까요?`}
              onConfirm={move}
              className="btn btn-outline btn-sm !w-auto"
            />
          </div>
        </>
      )}
    </section>
  );
}
