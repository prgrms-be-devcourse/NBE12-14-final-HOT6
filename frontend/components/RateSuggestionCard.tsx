"use client";

import { getRateSuggestion, md } from "@/lib/adminApi";
import { pctText } from "@/lib/cashbackApi";
import { won } from "@/lib/format";
import { useLoad } from "@/lib/useLoad";
import HelpNote, { HelpList } from "@/components/HelpNote";

// 요율 인하 제안. 제안할 값이 없으면 보이지 않는다. 값을 누르면 인하 창에 넣어 줄 뿐이고, 저장은 운영자가 한다
export default function RateSuggestionCard({ onPick }: { onPick: (rate: string) => void }) {
  const { data, error } = useLoad(getRateSuggestion, []);
  if (error) return <p role="alert" className="mb-4 rounded-lg bg-red-50 px-3 py-2 text-[13px] font-medium text-red-600">요율 제안을 불러오지 못했어요. {error}</p>;
  if (!data) return null;

  const basis = [
    `하루 예상 수요: 최근 7일 평균(현재 요율 환산) ${won(Math.round(data.dailyDemand))}`,
    "수요는 그대로, 지급액은 요율에 비례한다고 가정",
    "아래 시뮬레이션과 같은 기준",
  ];
  if (data.status !== "AVAILABLE" || data.suggestedRate == null) return null;
  const percent = String(Math.round(data.suggestedRate * 1000) / 10);
  return (
    <div className="mb-4 flex flex-wrap items-center justify-between gap-3 rounded-lg border border-amber-500 bg-amber-50 px-3 py-2.5">
      <div className="min-w-0 flex-1">
        <p className="text-[13px] font-medium text-amber-900">
          <b>요율 제안</b> · 현재 요율{data.currentRate != null ? ` ${pctText(data.currentRate)}` : ""}면 {md(data.noticeLineDate)}에 대비금에 도달해요. <b className="tabular-nums">{percent}%</b>로 낮추면 월말까지 도달하지 않을 것으로 예상돼요.
        </p>
        <div className="mt-1 flex flex-wrap items-center gap-2"><span className="note">제안 기준</span><HelpNote label="요율 제안 기준"><HelpList items={basis} /></HelpNote></div>
      </div>
      <button type="button" onClick={() => onPick(percent)} className="btn btn-primary btn-sm !w-auto">{percent}%로 인하 적용</button>
    </div>
  );
}
