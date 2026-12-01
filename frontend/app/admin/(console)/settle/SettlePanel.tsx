"use client";

import { useState } from "react";
import { runClosureSettlement, runDailySettlement, runMonthlySettlement } from "@/lib/endpoints";
import { BTN_PRIMARY, INPUT, PANEL, errText, openPicker } from "./common";
import ClosureDetail from "./ClosureDetail";
import DailyDetail from "./DailyDetail";
import MonthlyDetail from "./MonthlyDetail";
import RunResult, { type RunOutcome } from "./RunResult";
import { CLOSURE_DAILY_INCOMPLETE, CLOSURE_FAILED, CLOSURE_HELD, DAILY_FAILED, MONTHLY_FAILED, type SettleGuide } from "./settleGuides";

export type SettleKind = "daily" | "monthly" | "closure";

const TITLE: Record<SettleKind, string> = { daily: "일 정산", monthly: "월 정산", closure: "해지 정산" };

const NOTES: Record<SettleKind, string[]> = {
  daily: [
    "일 정산은 전일까지 실행할 수 있어요",
    "날짜를 지정하지 않으면 전일을 기준으로 실행해요",
    "이미 만든 정산은 건너뛰므로 다시 실행해도 중복되지 않아요",
  ],
  monthly: [
    "월 정산은 전월까지 실행할 수 있어요",
    "월을 지정하지 않으면 전월을 기준으로 실행해요",
    "해당 월의 일 정산이 끝난 뒤에 실행해요",
    "이미 만든 정산과 지급은 건너뛰므로 다시 실행해도 중복되지 않아요",
  ],
  closure: [
    "해지를 신청한 가맹점 전체를 정산하고 해지를 끝내요",
    "신청 다음 날부터 처리돼요",
    "일 정산이 덜 끝난 가맹점은 미뤄지므로 일 정산을 먼저 실행해요",
  ],
};

// 정산 한 종류를 실행하는 패널. 일 정산, 월 정산, 해지 정산이 같은 모양을 쓰고 입력 칸만 다르다
export default function SettlePanel({ kind }: { kind: SettleKind }) {
  const [date, setDate] = useState("");
  const [month, setMonth] = useState("");
  const [running, setRunning] = useState(false);
  const [outcome, setOutcome] = useState<RunOutcome | null>(null);
  const [ran, setRan] = useState(0); // 정산을 실행한 횟수. 바뀌면 아래 내역을 다시 읽는다

  const run = async () => {
    setRunning(true);
    setOutcome(null);
    try {
      if (kind === "daily") {
        const r = await runDailySettlement(date || undefined);
        setOutcome({
          ok: r.failed === 0,
          title: `${r.date} 일 정산`,
          items: [
            { label: "이번에 정산한 건", value: r.created },
            { label: "이미 정산돼 있던 건", value: r.skipped },
            { label: "정산하지 못한 건", value: r.failed, bad: r.failed > 0 },
          ],
          guides: r.failed > 0 ? [DAILY_FAILED] : undefined,
        });
      } else if (kind === "monthly") {
        const r = await runMonthlySettlement(month || undefined);
        setOutcome({
          ok: r.failed === 0,
          title: `${r.month} 월 정산`,
          items: [
            { label: "이번에 정산한 건", value: r.created },
            { label: "지급 완료", value: r.paid },
            { label: "처리하지 못한 건", value: r.failed, bad: r.failed > 0 },
          ],
          guides: r.failed > 0 ? [MONTHLY_FAILED] : undefined,
        });
      } else {
        const r = await runClosureSettlement();
        const notes: string[] = [];
        if (r.held > 0) notes.push(`보류된 가맹점: #${r.heldMerchantIds.join(", #")}`);
        const guides: SettleGuide[] = [];
        if (r.failed > 0) guides.push(CLOSURE_FAILED);
        if (r.held > 0) guides.push(CLOSURE_HELD);
        if (r.dailyIncomplete > 0) guides.push(CLOSURE_DAILY_INCOMPLETE);
        setOutcome({
          ok: r.failed === 0 && r.held === 0 && r.dailyIncomplete === 0,
          title: "해지 정산",
          items: [
            { label: "해지 완료", value: r.closed },
            { label: "보류", value: r.held, bad: r.held > 0 },
            { label: "신청일 전이라 대기", value: r.waiting },
            { label: "일 정산 미완료", value: r.dailyIncomplete, bad: r.dailyIncomplete > 0 },
            { label: "처리하지 못한 건", value: r.failed, bad: r.failed > 0 },
          ],
          notes,
          guides: guides.length > 0 ? guides : undefined,
        });
      }
    } catch (e) {
      setOutcome({ ok: false, title: "정산을 실행하지 못했어요", items: [], notes: [errText(e, "잠시 뒤에 다시 시도해 주세요")] });
    } finally {
      setRunning(false);
      setRan((n) => n + 1);
    }
  };

  return (
    <div className="space-y-5">
      <section className={PANEL} aria-labelledby={`${kind}-heading`}>
        <h2 id={`${kind}-heading`} className="px-6 pt-[18px] text-lg font-bold">{TITLE[kind]} 실행</h2>
        <div className="px-6 pt-4 pb-5">
          <div className="flex flex-wrap items-end gap-2.5">
            {kind === "daily" && (
              <label className="block"><span className="label">정산일</span><input type="date" className={INPUT} value={date} onChange={(e) => setDate(e.target.value)} onClick={openPicker} /></label>
            )}
            {kind === "monthly" && (
              <label className="block"><span className="label">정산월</span><input type="month" className={INPUT} value={month} onChange={(e) => setMonth(e.target.value)} onClick={openPicker} /></label>
            )}
            <button type="button" onClick={run} disabled={running} className={BTN_PRIMARY}>{running ? "실행 중…" : "정산 실행"}</button>
          </div>
          {outcome && <RunResult outcome={outcome} />}
          <ul className="mt-5 flex list-none flex-col gap-2 border-t border-slate-200 pt-4 text-[15px] leading-snug text-slate-600">
            {NOTES[kind].map((line) => (
              <li key={line} className="relative pl-4 before:absolute before:top-[7px] before:left-0 before:h-[5px] before:w-[5px] before:rounded-full before:bg-brand-200">{line}</li>
            ))}
          </ul>
        </div>
      </section>
      {kind === "daily" && <DailyDetail refresh={ran} />}
      {kind === "monthly" && <MonthlyDetail refresh={ran} />}
      {kind === "closure" && <ClosureDetail refresh={ran} />}
    </div>
  );
}
