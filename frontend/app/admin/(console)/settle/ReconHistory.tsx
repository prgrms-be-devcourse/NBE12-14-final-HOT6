import type { ReconciliationResultResponse, ReconciliationType } from "@/lib/types";
import { CheckIcon, XIcon } from "./icons";

type Run = { key: string; executedAt: string; targetDate: string; items: ReconciliationResultResponse[] };

const MAX_RUNS = 10;
const fmtTime = (iso: string) => iso.slice(0, 16).replace("T", " ");

// 같은 시각(분 단위)에 같은 기준일로 돌린 결과를 한 번의 실행으로 묶는다. 서버는 최근 실행 순으로 주므로 순서를 그대로 쓴다
function groupRuns(results: ReconciliationResultResponse[]): Run[] {
  const runs = new Map<string, Run>();
  for (const r of results) {
    const key = `${r.executedAt.slice(0, 16)}|${r.targetDate}`;
    const run = runs.get(key) ?? { key, executedAt: r.executedAt, targetDate: r.targetDate, items: [] };
    if (!run.items.some((i) => i.type === r.type)) run.items.push(r);
    runs.set(key, run);
  }
  return [...runs.values()];
}

// 대사를 실행한 이력. 실행마다 일치와 불일치 건수를 보여 주고, 펼치면 종류별 결과를 볼 수 있다
export default function ReconHistory({ results, labelOf }: { results: ReconciliationResultResponse[]; labelOf: (type: ReconciliationType) => string }) {
  const runs = groupRuns(results).slice(0, MAX_RUNS);
  if (runs.length === 0) return null;

  return (
    <details className="mx-6 mt-4 rounded-xl border border-slate-200">
      <summary className="cursor-pointer px-4 py-3 text-[15px] font-bold text-slate-700">실행 이력<span className="ml-2 text-sm font-medium text-slate-500">최근 일주일 · {runs.length}회</span></summary>
      <ul className="border-t border-slate-200">
        {runs.map((run) => {
          const bad = run.items.filter((i) => i.status !== "MATCHED").length;
          const checked = run.items.reduce((sum, i) => sum + i.checkedCount, 0);
          return (
            <li key={run.key} className="border-b border-slate-100 last:border-b-0">
              <details>
                <summary className="flex cursor-pointer flex-wrap items-center gap-x-4 gap-y-1 px-4 py-2.5 text-[15px]">
                  <span className="font-semibold tabular-nums text-slate-800">{fmtTime(run.executedAt)}</span>
                  <span className="text-slate-500 tabular-nums">기준일 {run.targetDate}</span>
                  <span className={`inline-flex items-center gap-1 font-bold ${bad > 0 ? "text-red-700" : "text-emerald-700"}`}>
                    {bad > 0 ? <XIcon /> : <CheckIcon />}
                    {bad > 0 ? `불일치·오류 ${bad}종` : `모두 일치 ${run.items.length}종`}
                  </span>
                  <span className="ml-auto text-sm text-slate-500 tabular-nums">검사 {checked}건</span>
                </summary>
                <ul className="grid gap-x-6 gap-y-1 px-4 pt-1 pb-3 text-sm sm:grid-cols-2">
                  {run.items.map((i) => (
                    <li key={i.type} className="flex items-center justify-between gap-2">
                      <span className="text-slate-600">{labelOf(i.type)}</span>
                      <span className={`font-semibold ${i.status === "MATCHED" ? "text-emerald-700" : "text-red-700"}`}>
                        {i.status === "MATCHED" ? "일치" : i.status === "MISMATCHED" ? `불일치 ${i.mismatchCount}` : "오류"}
                      </span>
                    </li>
                  ))}
                </ul>
              </details>
            </li>
          );
        })}
      </ul>
    </details>
  );
}
