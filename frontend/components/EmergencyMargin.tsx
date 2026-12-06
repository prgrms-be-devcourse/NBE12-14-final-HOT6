import { won } from "@/lib/format";

type Props = {
  remaining: number; // 이번 달 남은 예산
  contingency: number; // 대비금
  emergencyRatio: number; // 긴급 중단선 = 대비금 × 비율(그 달 월 예산에 저장된 값)
  daysToStop?: number | null; // 소진 예측(중앙)으로 긴급 중단선까지 남은 날 수. null 이면 월말까지 도달하지 않는다. 안 주면 보이지 않는다
};

// 남은 예산이 대비금 구간에 들어갔을 때, 자동으로 중단하는 긴급 중단선까지 얼마 남았는지 보여 준다
export default function EmergencyMargin({ remaining, contingency, emergencyRatio, daysToStop }: Props) {
  if (contingency <= 0 || remaining > contingency) return null;
  const stop = contingency * emergencyRatio;
  const left = Math.max(0, remaining - stop);
  const band = contingency - stop;
  const share = band > 0 ? Math.round(Math.min(1, left / band) * 100) : 0;

  return (
    <div role="status" className="space-y-1.5 rounded-lg border border-red-200 bg-red-50 px-3 py-2.5 text-[13px] text-red-700">
      <p className="font-bold">
        {left > 0 ? `대비금 구간이에요. 긴급 중단선까지 ${won(Math.round(left))} 남았어요.` : "긴급 중단선 이하예요. 적립 중단을 확인해 주세요."}
      </p>
      {/* 왼쪽 끝은 긴급 중단선, 오른쪽 끝은 대비금이고 막대는 지금 남은 예산까지 채운다 */}
      <div className="relative h-5 text-xs font-bold tabular-nums">
        <span className="absolute whitespace-nowrap" style={share > 50 ? { right: `${100 - share}%` } : { left: `${share}%` }}>남은 예산 {won(remaining)}</span>
      </div>
      <div className="relative h-3 rounded-full bg-white ring-1 ring-red-300" role="img" aria-label={`긴급 중단선 ${won(Math.round(stop))}에서 대비금 ${won(contingency)}까지의 구간 중 ${share}% 남음`}>
        <span className="block h-full rounded-full bg-red-500" style={{ width: `${share}%` }} />
        <span className="absolute -inset-y-1 w-0.5 bg-slate-800" style={{ left: `${share}%` }} />
      </div>
      <div className="flex justify-between gap-2 text-xs tabular-nums">
        <span>긴급 중단선 {won(Math.round(stop))}</span>
        <span>대비금 {won(contingency)}</span>
      </div>
      {left > 0 && daysToStop !== undefined && <p className="text-xs tabular-nums">{daysToStop == null ? "예측으로는 월말까지 긴급 중단선에 도달하지 않아요" : `예측으로 약 ${daysToStop}일 뒤 긴급 중단선에 도달해요`}</p>}
    </div>
  );
}
