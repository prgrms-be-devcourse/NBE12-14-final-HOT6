"use client";

import { getLastYearReference } from "@/lib/adminApi";
import { useLoad } from "@/lib/useLoad";

const change = (v: number) => `${v > 0 ? "+" : ""}${(v * 100).toFixed(1)}%`;

// 작년 같은 달의 보조 지표. 보여 주기만 하고 예측에는 쓰지 않는다
export default function LastYearReference() {
  const { data, error } = useLoad(getLastYearReference, []);
  if (error) return <p role="alert" className="mt-4 rounded-lg bg-red-50 px-3 py-2 text-[13px] font-medium text-red-600">작년 같은 달 지표를 불러오지 못했어요. {error}</p>;
  if (!data) return null;
  const rate = data.paymentChangeRate;

  return (
    <div className="mt-4 space-y-2 border-t border-slate-200 pt-3">
      <h3 className="text-[15px] font-bold">작년 같은 달</h3>
      <p className="text-[13px] text-slate-600">
        인천e음 {data.month.slice(0, 4)}년 {Number(data.month.slice(5))}월 하루 평균 결제금액
      </p>
      <p className="text-[20px] font-bold tabular-nums">{rate != null ? `전월 대비 ${change(rate)}` : "자료 없음"}</p>
      {rate != null && <p className="text-[13px] text-slate-600">당시 요율 {data.rateNote ?? "미확인"}</p>}
      <p className="note">참고용이며 소진 예측과 요율 제안에는 넣지 않아요. 요율 변경 같은 그때의 사정이 섞인 값이에요. 출처: 인천광역시 인천e음 결제금액(공공데이터포털).</p>
    </div>
  );
}
