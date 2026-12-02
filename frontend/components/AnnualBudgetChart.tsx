"use client";

import { useState } from "react";
import HelpNote, { HelpList } from "@/components/HelpNote";
import { getAnnualOverview, type AnnualOverview, type AnnualOverviewMonth } from "@/lib/adminApi";
import { pctText } from "@/lib/cashbackApi";
import { won } from "@/lib/format";
import { useLoad } from "@/lib/useLoad";

const W = 720;
const H = 270;
// 위 여백은 세로축 맨 위 금액 글자가 잘리지 않을 만큼 둔다
const PAD = { l: 62, r: 12, t: 18 };
const BAR = 15; // 막대 너비
// 1만 원 미만은 원 단위로, 그 이상은 만 단위(소수 첫째 자리까지)로 줄여 쓴다
const shortWon = (n: number) => (n < 10_000 ? `${Math.round(n).toLocaleString("ko-KR")}원` : `${(Math.round(n / 1_000) / 10).toLocaleString("ko-KR")}만`);
const budgetOf = (m: AnnualOverviewMonth) => m.allocatedAmount + m.carriedInAmount - m.carriedOutAmount;
const spendOf = (m: AnnualOverviewMonth) => m.paidAmount + m.reservedAmount + (m.forecastAmount ?? 0);

// 예상 소모를 못 냈으면 왜인지 알려 준다
function forecastNote(d: AnnualOverview) {
  const base = `${d.baseMonth.slice(0, 4)}년 ${Number(d.baseMonth.slice(5))}월`;
  if (d.forecastStatus === "NO_BASE_SPEND") return `직전에 끝난 ${base}의 소모가 없어 다음 달부터의 예상 소모와 부족은 표시하지 않아요.`;
  if (d.forecastStatus === "NO_RATIO") return "12달 자료가 모두 있는 지난 해가 없어 다음 달부터의 예상 소모와 부족은 표시하지 않아요.";
  return "";
}

// 예상 소모와 부족의 계산 방법
function ForecastHelp({ data: d }: { data: AnnualOverview }) {
  const base = `${Number(d.baseMonth.slice(5))}월`;
  return (
    <HelpList items={[
      "이번 달: 소진 예측(중앙)의 내일~월말 합계",
      d.forecastStatus === "AVAILABLE" && `다음 달부터: ${base} 소모 ${won(d.baseAmount)} × 달 흐름 비율${d.baseRate != null ? ` × 요율 비율(그 달 평균 ÷ ${base} 평균 ${pctText(d.baseRate)})` : ""}`,
      "예약·달 중 인하 반영",
      "부족: 대비금을 남기면 모자라는 금액",
    ]} />
  );
}

// 월별 예산 집행(연간). 달마다 왼쪽은 예산(배정과 이월), 오른쪽은 소모(집행, 지급 예정, 예상)
export default function AnnualBudgetChart({ year, planned }: { year: number; planned: number[] }) {
  const load = useLoad(() => getAnnualOverview(year), [year]);
  const [hover, setHover] = useState<number | null>(null);
  const data = load.data;
  const months = data?.months ?? [];
  // 배정하지 않은 달의 예상만 있어도 축이 잡히게 한다
  // 미배정 달에만 보이는, 연 예산에서 나눈 배정 예정 금액
  const plannedOf = (m: AnnualOverviewMonth) => (m.assigned ? 0 : planned[m.month - 1] ?? 0);
  const hasPlanned = months.some((m) => plannedOf(m) > 0);
  const max = Math.max(1, ...months.map((m) => Math.max(budgetOf(m) + m.carriedOutAmount, plannedOf(m), spendOf(m))));
  const slot = (W - PAD.l - PAD.r) / 12;
  const mid = (i: number) => PAD.l + slot * (i + 0.5);
  // 아래 여백은 "부족"·"미배정" 글자가 있을 때만 두 줄을 남긴다
  const bottom = months.some((m) => m.shortageAmount > 0 || !m.assigned) ? 34 : 20;
  const y = (v: number) => PAD.t + (1 - v / max) * (H - PAD.t - bottom);
  const short = months.filter((m) => m.shortageAmount > 0);
  const picked = hover != null ? months[hover] : undefined;

  // 아래부터 빈틈없이 쌓는 막대
  const stack = (x: number, parts: { value: number; cls: string; fill?: string; stroke?: boolean }[]) => {
    let base = 0;
    return parts.filter((p) => p.value > 0).map((p, i) => {
      const top = y(base + p.value);
      const height = Math.max(1, y(base) - top);
      base += p.value;
      return <rect key={i} x={x} y={top} width={BAR} height={height} className={p.cls} fill={p.fill} strokeWidth={p.stroke ? 1.5 : 0} strokeDasharray={p.stroke ? "4 3" : undefined} />;
    });
  };

  return (
    <section className="card space-y-3 !p-5" aria-label="월별 예산 집행">
      <div className="flex flex-wrap items-center gap-2">
        <h3 className="font-bold">{year}년 월별 예산 집행</h3>
        {data && <HelpNote label="예상 소모"><ForecastHelp data={data} /></HelpNote>}
      </div>
      {load.error && <p role="alert" className="rounded-lg bg-red-50 px-3 py-2 text-[13px] font-medium text-red-600">{load.error}</p>}
      {!data && load.loading && <p role="status" className="note">불러오는 중…</p>}
      {data && (
        <>
          {short.length > 0 && (
            <p role="status" className="rounded-lg bg-red-50 px-3 py-2 text-[13px] font-medium text-red-700">
              배정이 모자랄 것으로 예상되는 달: {short.map((m) => `${m.month}월(${won(m.shortageAmount)})`).join(", ")}
            </p>
          )}
          <div className="flex flex-wrap gap-x-4 gap-y-1 text-xs text-slate-600">
            <span className="flex items-center gap-1.5"><i className="inline-block h-2.5 w-2.5 rounded-sm bg-slate-300" />배정</span>
            {hasPlanned && <span className="flex items-center gap-1.5"><i className="inline-block h-2.5 w-2.5 rounded-sm border border-dashed border-sky-500 bg-sky-100" />배정 예정</span>}
            <span className="flex items-center gap-1.5"><i className="inline-block h-2.5 w-2.5 rounded-sm bg-emerald-700" />이월 받음</span>
            <span className="flex items-center gap-1.5"><i className="inline-block h-2.5 w-2.5 rounded-sm border border-dashed border-emerald-700 bg-emerald-200" />이월 낸 금액</span>
            <span className="flex items-center gap-1.5"><i className="inline-block h-2.5 w-2.5 rounded-sm bg-blue-600" />집행</span>
            <span className="flex items-center gap-1.5"><i className="inline-block h-2.5 w-2.5 rounded-sm bg-amber-500" />지급 예정</span>
            <span className="flex items-center gap-1.5"><i className="inline-block h-2.5 w-2.5 rounded-sm" style={{ background: "repeating-linear-gradient(45deg, #64748b 0 1.5px, #e2e8f0 1.5px 4px)" }} />예상 소모</span>
          </div>
          <div className="relative">
            <svg viewBox={`0 0 ${W} ${H}`} className="block w-full select-none" role="img" aria-label={`${year}년 월별 예산과 소모 막대 그래프. ${short.length > 0 ? `부족 예상 ${short.map((m) => `${m.month}월`).join(", ")}` : "부족 예상 달 없음"}`} onPointerLeave={() => setHover(null)}>
              <defs>
                <pattern id="forecast-hatch" width={5} height={5} patternUnits="userSpaceOnUse" patternTransform="rotate(45)">
                  <rect width={5} height={5} fill="#e2e8f0" />
                  <rect width={2} height={5} fill="#64748b" />
                </pattern>
              </defs>
              {[0, 0.5, 1].map((t) => (
                <g key={t}>
                  <line x1={PAD.l} x2={W - PAD.r} y1={y(max * t)} y2={y(max * t)} className="stroke-slate-200" />
                  <text x={PAD.l - 8} y={y(max * t) + 4} textAnchor="end" className="fill-slate-500" fontSize={12}>{shortWon(max * t)}</text>
                </g>
              ))}
              {months.map((m, i) => (
                <g key={m.month} onPointerEnter={() => setHover(i)} onPointerDown={() => setHover(i)}>
                  <rect x={mid(i) - slot / 2} y={PAD.t} width={slot} height={H - PAD.t - bottom} className={hover === i ? "fill-slate-100" : "fill-transparent"} />
                  {/* 낸 금액만큼은 배정에서 빠진 모습으로 위에 점선 칸을 얹는다 */}
                  {stack(mid(i) - BAR - 1, [
                    { value: Math.max(0, m.allocatedAmount - m.carriedOutAmount), cls: "fill-slate-300" },
                    { value: budgetOf(m) - Math.max(0, m.allocatedAmount - m.carriedOutAmount), cls: "fill-emerald-700" },
                    { value: m.carriedOutAmount, cls: "fill-emerald-200 stroke-emerald-700", stroke: true },
                    { value: plannedOf(m), cls: "fill-sky-100 stroke-sky-500", stroke: true },
                  ])}
                  {stack(mid(i) + 1, [
                    { value: m.paidAmount, cls: "fill-blue-600" },
                    { value: m.reservedAmount, cls: "fill-amber-500" },
                    { value: m.forecastAmount ?? 0, cls: "", fill: "url(#forecast-hatch)" },
                  ])}
                  <text x={mid(i)} y={H - bottom + 15} textAnchor="middle" className="fill-slate-600" fontSize={12}>{m.month}월</text>
                  {(m.shortageAmount > 0 || !m.assigned) && (
                    <text x={mid(i)} y={H - bottom + 29} textAnchor="middle" className={m.shortageAmount > 0 ? "fill-red-700" : "fill-slate-400"} fontSize={11} fontWeight={m.shortageAmount > 0 ? 700 : 400}>{m.shortageAmount > 0 ? "부족" : "미배정"}</text>
                  )}
                </g>
              ))}
            </svg>
            {picked && (
              <div className={`pointer-events-none absolute top-1 rounded-md bg-slate-900 px-3 py-2 text-xs leading-5 text-white ${hover! < 6 ? "right-2" : "left-16"}`}>
                <div className="font-bold">{picked.month}월{picked.assigned ? "" : " (미배정)"}</div>
                {picked.assigned && <div>예산 {won(budgetOf(picked))} (배정 {won(picked.allocatedAmount)}, 받음 {won(picked.carriedInAmount)}, 낸 {won(picked.carriedOutAmount)})</div>}
                {plannedOf(picked) > 0 && <div>배정 예정 {won(plannedOf(picked))} (연 예산 기준, 저장 전)</div>}
                <div>집행 {won(picked.paidAmount)} · 지급 예정 {won(picked.reservedAmount)}</div>
                {picked.forecastAmount != null && <div>예상 소모 {won(picked.forecastAmount)}</div>}
                {picked.shortageAmount > 0 && <div className="font-bold text-red-300">부족 예상 {won(picked.shortageAmount)} (대비금 {won(picked.contingencyAmount)} 제외)</div>}
              </div>
            )}
          </div>
          <details>
            <summary className="cursor-pointer text-[13px] font-medium text-brand-600">표로 보기</summary>
            <div className="mt-2 overflow-x-auto">
              <table className="table whitespace-nowrap">
                <thead><tr><th>월</th><th>기본 요율</th><th>배정</th><th>이월 받음</th><th>이월 낸</th><th>집행</th><th>지급 예정</th><th>예상 소모</th><th>부족 예상</th></tr></thead>
                <tbody>
                  {months.map((m) => (
                    <tr key={m.month}>
                      <td>{m.month}월</td>
                      <td className="tabular-nums">{m.baseRate != null ? pctText(m.baseRate) : "-"}</td>
                      <td className="tabular-nums">{m.assigned ? won(m.allocatedAmount) : plannedOf(m) > 0 ? `미배정 (예정 ${won(plannedOf(m))})` : "미배정"}</td>
                      <td className="tabular-nums">{won(m.carriedInAmount)}</td>
                      <td className="tabular-nums">{won(m.carriedOutAmount)}</td>
                      <td className="tabular-nums">{won(m.paidAmount)}</td>
                      <td className="tabular-nums">{won(m.reservedAmount)}</td>
                      <td className="tabular-nums">{m.forecastAmount == null ? "-" : won(m.forecastAmount)}</td>
                      <td className={`tabular-nums ${m.shortageAmount > 0 ? "font-bold text-red-700" : ""}`}>{m.shortageAmount > 0 ? won(m.shortageAmount) : "-"}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          </details>
          {data.forecastStatus !== "AVAILABLE" && <p className="note">{forecastNote(data)}</p>}
          {hasPlanned && <p className="note">배정 예정은 연 예산에서 배정한 금액을 뺀 나머지를 미배정 달에 예측 지표 비율로 나눈 참고값이에요. 아래에서 배정을 저장해야 적용돼요.</p>}
        </>
      )}
    </section>
  );
}
