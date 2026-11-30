"use client";

import { getLastYearReference } from "@/lib/adminApi";
import { useLoad } from "@/lib/useLoad";

const change = (v: number | null) => (v == null ? "자료 없음" : `${v > 0 ? "+" : ""}${(v * 100).toFixed(1)}%`);

// 작년 같은 달의 보조 지표. 보여 주기만 하고 예측에는 쓰지 않는다
export default function LastYearReference() {
  const { data, error } = useLoad(getLastYearReference, []);
  if (error) return <p role="alert" className="mt-4 rounded-lg bg-red-50 px-3 py-2 text-[13px] font-medium text-red-600">작년 같은 달 지표를 불러오지 못했어요. {error}</p>;
  if (!data) return null;
  const rows = [
    { label: "우리 서비스", rate: data.serviceChangeRate, note: null },
    { label: "인천e음", rate: data.incheonChangeRate, note: data.incheonChangeRate != null ? `당시 요율 ${data.incheonRateNote ?? "미확인"}` : null },
  ];

  return (
    <div className="mt-4 space-y-2 border-t border-slate-200 pt-3">
      <h3 className="text-[15px] font-bold">작년 같은 달</h3>
      <p className="text-[13px] text-slate-600">
        {data.month.slice(0, 4)}년 {Number(data.month.slice(5))}월 하루 평균 결제금액의 전월 대비 증감률
      </p>
      <dl className="grid gap-2 sm:grid-cols-2">
        {rows.map((r) => (
          <div key={r.label} className="rounded-lg bg-slate-50 px-3 py-2">
            <dt className="note">{r.label}</dt>
            <dd className="text-[20px] font-bold tabular-nums">{change(r.rate)}</dd>
            {r.note && <dd className="note">{r.note}</dd>}
          </div>
        ))}
      </dl>
      <p className="note">참고용이며 소진 예측과 요율 제안에는 넣지 않아요. 우리 서비스는 전달 1일부터의 기록이 있어야 계산해요. 요율 변경 같은 그때의 사정이 섞인 값이에요. 인천e음 출처: 인천광역시 인천e음 결제금액(공공데이터포털).</p>
    </div>
  );
}
