import { CheckIcon, XIcon } from "./icons";
import type { SettleGuide } from "./settleGuides";

export type RunItem = { label: string; value: number; bad?: boolean };
export type RunOutcome = { ok: boolean; title: string; items: RunItem[]; notes?: string[]; guides?: SettleGuide[] };

// 정산을 실행한 결과. 숫자를 항목별로 나눠 보여 주고, 실패나 보류가 있으면 그 숫자를 붉게 표시하고 해결 방법을 펼쳐 볼 수 있게 한다
export default function RunResult({ outcome }: { outcome: RunOutcome }) {
  const { ok, title, items, notes, guides } = outcome;
  return (
    <div role={ok ? "status" : "alert"} className={`mt-3.5 rounded-lg px-4 py-3 ${ok ? "bg-emerald-50 text-emerald-800" : "bg-red-50 text-red-700"}`}>
      <p className="flex items-center gap-2 text-sm font-bold">
        {ok ? <CheckIcon className="h-4 w-4 shrink-0" /> : <XIcon className="h-4 w-4 shrink-0" />}
        {title}
      </p>
      {items.length > 0 && (
        <dl className="mt-2.5 flex flex-wrap gap-x-7 gap-y-2">
          {items.map((i) => (
            <div key={i.label} className="flex min-w-16 flex-col-reverse items-center text-center">
              <dt className="text-[13px] opacity-80">{i.label}</dt>
              <dd className={`text-[22px] leading-tight font-bold tabular-nums ${i.bad ? "text-red-700" : ""}`}>{i.value}</dd>
            </div>
          ))}
        </dl>
      )}
      {notes?.map((n) => (
        <p key={n} className="mt-2 text-sm leading-relaxed">{n}</p>
      ))}
      {guides?.map((g) => (
        <details key={g.title} className="mt-3 rounded-lg border border-red-200 bg-white text-slate-700">
          <summary className="cursor-pointer px-3 py-2 text-sm font-semibold text-red-700">{g.title}</summary>
          <div className="space-y-3 border-t border-red-100 px-3 py-3 text-sm leading-relaxed">
            <section>
              <h4 className="font-bold text-slate-900">가능한 원인</h4>
              <ul className="mt-1 list-disc space-y-0.5 pl-5">
                {g.causes.map((c) => <li key={c}>{c}</li>)}
              </ul>
            </section>
            <section>
              <h4 className="font-bold text-slate-900">확인하고 처리하는 순서</h4>
              <ol className="mt-1 list-decimal space-y-0.5 pl-5">
                {g.steps.map((s) => <li key={s}>{s}</li>)}
              </ol>
            </section>
          </div>
        </details>
      ))}
    </div>
  );
}
