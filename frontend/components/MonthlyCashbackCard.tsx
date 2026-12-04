"use client";

import LimitUsageBar, { limitTone, usedPctOf } from "@/components/LimitUsageBar";
import { getMonthlyLimit, type CashbackSummary } from "@/lib/cashbackApi";
import { won } from "@/lib/format";
import { useLoad } from "@/lib/useLoad";

// 캐시백 화면 맨 위의 이번 달 적립액과 월 적립 한도. 한도 막대와 남은 한도의 색은 결제창과 같은 기준이다
export default function MonthlyCashbackCard({ summary: s }: { summary: CashbackSummary | null }) {
  const limit = useLoad(getMonthlyLimit, []);
  const l = limit.data;
  const usedPct = l ? usedPctOf(l.usedAmount, l.limit) : 0;
  return (
    <section className="card mb-3">
      <div className="note">{s ? `${s.month}월 캐시백` : "이번 달 캐시백"}</div>
      <div className="mt-1 text-[28px] font-bold text-emerald-600">{s ? won(s.earnedAmount) : "–"}</div>
      {l && l.limit > 0 && (
        <div className="mt-3 text-[13px]">
          <div className="mb-1.5 flex items-center justify-between gap-3">
            <span className="text-slate-500">월 적립 한도 잔여</span>
            <span className={`font-semibold tabular-nums ${limitTone(usedPct).text}`}>{won(l.remaining)}</span>
          </div>
          <LimitUsageBar usedPct={usedPct} />
          <p className="note mt-2">월 적립 한도 {won(l.limit)} 중 {won(l.usedAmount)} 적립 (적립 예정 포함)</p>
        </div>
      )}
      {limit.error && <p role="alert" className="mt-2 text-[13px] text-red-600">{limit.error}</p>}
    </section>
  );
}
