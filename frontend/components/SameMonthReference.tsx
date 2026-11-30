"use client";

import { getSameMonthReference } from "@/lib/adminApi";
import { useLoad } from "@/lib/useLoad";

const change = (v: number) => `${v > 0 ? "+" : ""}${(v * 100).toFixed(1)}%`;
const SOURCE_TEXT = { SERVICE: "우리 서비스", INCHEON: "인천e음" } as const;

// 지난 해들의 이번 달 보조 지표. 보여 주기만 하고 예측에는 쓰지 않는다
export default function SameMonthReference() {
  const { data, error } = useLoad(getSameMonthReference, []);
  if (error) return <p role="alert" className="mt-4 rounded-lg bg-red-50 px-3 py-2 text-[13px] font-medium text-red-600">지난 해 같은 달 지표를 불러오지 못했어요. {error}</p>;
  if (!data) return null;

  return (
    <div className="mt-4 space-y-2 border-t border-slate-200 pt-3">
      <h3 className="text-[15px] font-bold">지난 해 {data.month}월</h3>
      <p className="text-[13px] text-slate-600">하루 평균 결제금액의 전월 대비 증감률, 자료가 있는 최근 3개 해 평균</p>
      <p className="text-[20px] font-bold tabular-nums">{data.changeRate != null ? `평균 ${change(data.changeRate)}` : "자료 없음"}</p>
      {data.history.length > 0 && (
        <div className="overflow-x-auto">
          <table className="table whitespace-nowrap">
            <thead><tr><th>연도</th><th>자료</th><th>전월 대비</th><th>당시 요율</th></tr></thead>
            <tbody>
              {data.history.map((h) => (
                <tr key={`${h.yearMonth}-${h.source}`}>
                  <td>{h.yearMonth.slice(0, 4)}년</td>
                  <td>{SOURCE_TEXT[h.source]}</td>
                  <td className="tabular-nums">{change(h.changeRate)}</td>
                  <td>{h.rateNote ?? "미확인"}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      <p className="note">
        참고용이며 소진 예측과 요율 제안에는 넣지 않아요. 같은 해에 두 자료가 있으면 먼저 평균 내요. 요율 변경 같은 그때의 사정이 섞인 값이에요. 인천e음 출처: 인천광역시 인천e음 결제금액(공공데이터포털).
      </p>
    </div>
  );
}
