// 월 적립 한도 사용 비율 막대. 결제창·홈·캐시백 화면이 같은 기준으로 색을 바꾼다
// 사용 비율 70% 미만 초록, 90% 미만 노랑, 그 이상 빨강

export type LimitTone = { bar: string; text: string };

// 사용한 금액과 한도로 사용 비율(0~100%)을 낸다. 한도를 모르면 0으로 둔다
export const usedPctOf = (used: number, limit: number) => (limit > 0 ? Math.min(100, Math.max(0, (used / limit) * 100)) : 0);

export const limitTone = (usedPct: number): LimitTone =>
  usedPct >= 90
    ? { bar: "bg-red-500", text: "text-red-700" }
    : usedPct >= 70
      ? { bar: "bg-amber-400", text: "text-amber-700" }
      : { bar: "bg-emerald-500", text: "text-emerald-700" };

// track 은 막대 바탕색. 연한 초록 카드 안처럼 바탕이 흰색이 아니면 바꿔 준다
export default function LimitUsageBar({ usedPct, track = "bg-slate-100" }: { usedPct: number; track?: string }) {
  return (
    <div className={`h-2 overflow-hidden rounded ${track}`} role="img" aria-label={`이번 달 적립 한도 ${Math.round(usedPct)}% 사용`}>
      <div className={`h-full rounded ${limitTone(usedPct).bar}`} style={{ width: `${usedPct}%` }} />
    </div>
  );
}
