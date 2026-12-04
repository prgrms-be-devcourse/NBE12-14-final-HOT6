"use client";

import { getSameMonthReference } from "@/lib/adminApi";
import HelpNote, { HelpList } from "@/components/HelpNote";
import { useLoad } from "@/lib/useLoad";

const change = (v: number) => `${v > 0 ? "+" : ""}${(v * 100).toFixed(1)}%`;
const SOURCE_TEXT = { SERVICE: "우리 서비스", INCHEON: "인천e음" } as const;

// 지난 해들의 이번 달 보조 지표. 보여 주기만 하고 예측에는 쓰지 않는다
export default function SameMonthReference() {
  const { data, error } = useLoad(getSameMonthReference, []);
  if (error) return <p role="alert" className="mt-4 rounded-lg bg-red-50 px-3 py-2 text-[13px] font-medium text-red-600">지난 해 같은 달 지표를 불러오지 못했어요. {error}</p>;
  if (!data) return null;

  return (
    <details className="mt-4 space-y-2 border-t border-slate-200 pt-3">
      <summary className="cursor-pointer text-[15px] font-bold">
        지난 해 {data.month}월 <span className="tabular-nums">{data.changeRate != null ? `평균 ${change(data.changeRate)}` : "자료 없음"}</span>
      </summary>
      <p className="text-[13px] text-slate-600">하루 평균 결제금액의 전월 대비 증감률, 자료가 있는 최근 3개 해 평균</p>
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
      <div className="flex flex-wrap items-center gap-2">
        <p className="note">인천e음 출처: 인천광역시 인천e음 결제금액(공공데이터포털)</p>
        <HelpNote label="지난 해 같은 달 지표">
          <HelpList items={[
            "참고용. 소진 예측·요율 제안에는 미반영",
            "인천e음 자료 우선, 없는 달만 우리 서비스 기록",
            "당시 요율 변경 같은 사정이 섞인 값",
          ]} />
        </HelpNote>
      </div>
    </details>
  );
}
