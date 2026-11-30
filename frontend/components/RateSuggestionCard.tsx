"use client";

import { getRateSuggestion, md, type RateSuggestion } from "@/lib/adminApi";
import { pctText } from "@/lib/cashbackApi";
import { won } from "@/lib/format";
import { useLoad } from "@/lib/useLoad";

// 제안하지 않을 때 보여 주는 이유
const REASON: Record<Exclude<RateSuggestion["status"], "AVAILABLE">, string> = {
  NOT_NEEDED: "지금 요율로도 월말까지 대비금에 닿지 않을 것으로 예상돼요.",
  BELOW_CONTINGENCY: "남은 예산이 이미 대비금 이하예요. 예산 관리의 적립 중단을 확인해 주세요.",
  NOT_ENOUGH: "0.5%까지 낮춰도 월말 전에 대비금에 닿을 것으로 예상돼요. 적립 중단을 검토해 주세요.",
  LIMIT_REACHED: "월말 전에 대비금에 닿을 것으로 예상되지만, 이번 달 인하 횟수를 다 썼어요.",
  NOT_ACTIVE: "적립 중단을 공지했거나 중단한 달이라 제안하지 않아요.",
  NO_RATE: "이번 달 기본 요율이 없어 제안할 수 없어요.",
};

// 요율 인하 제안. 값을 누르면 인하 창에 넣어 줄 뿐이고, 저장은 운영자가 한다
export default function RateSuggestionCard({ onPick }: { onPick: (rate: string) => void }) {
  const { data, error } = useLoad(getRateSuggestion, []);
  if (error) return <p role="alert" className="mb-4 rounded-lg bg-red-50 px-3 py-2 text-[13px] font-medium text-red-600">요율 제안을 불러오지 못했어요. {error}</p>;
  if (!data) return null;

  const basis = `최근 7일 기준 하루 예상 수요 ${won(Math.round(data.dailyDemand))}. 수요는 그대로이고 지급액이 요율에 비례해 줄어든다고 보았어요. 아래 시뮬레이션은 이번 달 평균 기준이라 도달일이 다를 수 있어요.`;
  if (data.status !== "AVAILABLE" || data.suggestedRate == null) {
    const quiet = data.status === "NOT_NEEDED";
    return (
      <div className={`mb-4 rounded-lg px-3 py-2.5 ${quiet ? "bg-slate-50" : "bg-amber-50"}`}>
        <p className={`text-[13px] font-medium ${quiet ? "text-slate-700" : "text-amber-900"}`}>
          <b>요율 제안</b> · {data.status === "AVAILABLE" ? "" : REASON[data.status]}
        </p>
        {data.noticeLineDate && <p className="note mt-1">대비금 도달 예상 {md(data.noticeLineDate)}. {basis}</p>}
      </div>
    );
  }
  const percent = String(Math.round(data.suggestedRate * 1000) / 10);
  return (
    <div className="mb-4 flex flex-wrap items-center justify-between gap-3 rounded-lg border border-amber-500 bg-amber-50 px-3 py-2.5">
      <div className="min-w-0 flex-1">
        <p className="text-[13px] font-medium text-amber-900">
          <b>요율 제안</b> · 지금 요율{data.currentRate != null ? ` ${pctText(data.currentRate)}` : ""}면 {md(data.noticeLineDate)}에 대비금에 닿아요. <b className="tabular-nums">{percent}%</b>로 낮추면 월말까지 닿지 않을 것으로 예상돼요.
        </p>
        <p className="note mt-1">{basis}</p>
      </div>
      <button type="button" onClick={() => onPick(percent)} className="btn btn-primary btn-sm !w-auto">{percent}%로 인하하기</button>
    </div>
  );
}
