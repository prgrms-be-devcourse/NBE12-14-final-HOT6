import { CheckIcon, XIcon } from "./icons";

export type RunItem = { label: string; value: number; bad?: boolean };
export type RunOutcome = { ok: boolean; title: string; items: RunItem[]; notes?: string[] };

// 정산을 실행한 결과. 숫자를 항목별로 나눠 보여 주고, 실패나 보류가 있으면 그 숫자를 붉게 표시한다
export default function RunResult({ outcome }: { outcome: RunOutcome }) {
  const { ok, title, items, notes } = outcome;
  return (
    <div role={ok ? "status" : "alert"} className={`mt-3.5 rounded-lg px-4 py-3 ${ok ? "bg-emerald-50 text-emerald-800" : "bg-red-50 text-red-700"}`}>
      <p className="flex items-center gap-2 text-sm font-bold">
        {ok ? <CheckIcon className="h-4 w-4 shrink-0" /> : <XIcon className="h-4 w-4 shrink-0" />}
        {title}
      </p>
      {items.length > 0 && (
        <dl className="mt-2.5 flex flex-wrap gap-x-7 gap-y-2">
          {items.map((i) => (
            <div key={i.label} className="flex min-w-16 flex-col-reverse">
              <dt className="text-[13px] opacity-80">{i.label}</dt>
              <dd className={`text-[22px] leading-tight font-bold tabular-nums ${i.bad ? "text-red-700" : ""}`}>{i.value}</dd>
            </div>
          ))}
        </dl>
      )}
      {notes?.map((n) => (
        <p key={n} className="mt-2 text-sm leading-relaxed">{n}</p>
      ))}
    </div>
  );
}
