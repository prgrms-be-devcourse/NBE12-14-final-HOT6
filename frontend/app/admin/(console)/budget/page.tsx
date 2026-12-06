"use client";

import { Suspense, useState } from "react";
import Toast from "@/components/Toast";
import BudgetPlanner from "@/components/BudgetPlanner";
import HelpNote, { HelpList } from "@/components/HelpNote";
import ConfirmButton from "@/components/ConfirmButton";
import MonthBudget from "@/components/MonthBudget";
import Tabs, { useTab } from "@/components/Tabs";
import { BUDGET_TABS } from "@/lib/adminTabs";
import { ApiError } from "@/lib/api";
import { emergencyStop, getAdminNotices, getCashbackRules, getMonthlyBudget, noticeStop, thisYearMonth } from "@/lib/adminApi";
import { pctText } from "@/lib/cashbackApi";
import { won } from "@/lib/format";
import { useLoad } from "@/lib/useLoad";

const STOP_TONE = {
  amber: { row: "border-l-4 border-l-amber-500 bg-amber-50", text: "font-bold text-amber-800" },
  red: { row: "border-l-4 border-l-red-500 bg-red-50", text: "font-bold text-red-700" },
};

// "2026-12-04T19:20:09" → "12월 4일 19:20". 시각이 없으면 00:00 이다
const stopTime = (iso: string) => `${Number(iso.slice(5, 7))}월 ${Number(iso.slice(8, 10))}일 ${iso.length > 10 ? iso.slice(11, 16) : "00:00"}`;

// 중단 방법 한 줄. 그 방법의 상태이면(state) 줄에 색을 입히고, 제목 옆에 그 방법을 적용한 일시를 적는다
function StopRow({ title, state, children, action }: { title: string; state?: { tone: keyof typeof STOP_TONE; label: string | null }; children: React.ReactNode; action: React.ReactNode }) {
  const tone = state && STOP_TONE[state.tone];
  return (
    <li className={`flex flex-wrap items-center justify-between gap-3 px-4 py-3 ${tone?.row ?? ""}`}>
      <div role={state ? "status" : undefined}>
        <div className="flex flex-wrap items-baseline gap-1.5">
          <span className="font-bold">{title}</span>
          {state?.label && <span className={`text-[13px] font-medium tabular-nums ${tone!.text}`}>- {state.label}</span>}
        </div>
        <p className={`text-[13px] tabular-nums ${tone?.text ?? "text-slate-500"}`}>{children}</p>
      </div>
      {action}
    </li>
  );
}

// 중단 관리: 이번 달 상태를 보고 공지 후 중단하거나 바로 중단한다. 중단 공지 중·중단 상태는 해당 줄에 색으로 보인다
function StopControl({ contingencyRate, emergencyRatio, noticeDays, onFlash }: { contingencyRate?: number; emergencyRatio?: number; noticeDays?: number; onFlash: (m: string) => void }) {
  const budget = useLoad(() => {
    const t = thisYearMonth();
    return getMonthlyBudget(t.year, t.month).catch((e: unknown) => {
      if (e instanceof ApiError && e.code === "CSH-004") return null;
      throw e;
    });
  }, []);
  const b = budget.data;
  // 중단 일시는 월 예산 응답에 없어 게시 중인 중단 공지에서 읽는다. 못 읽으면 일시 없이 보여 준다
  const notices = useLoad(() => getAdminNotices(0, 20), [b?.status ?? ""]);
  const thisMonth = new Date().toLocaleDateString("sv-SE", { timeZone: "Asia/Seoul" }).slice(0, 7);
  const published = notices.data?.content.filter((n) => n.status === "PUBLISHED").map((n) => n.notice) ?? [];
  // 중단 예정 일시는 소진 예고 공지의 중단일 00:00. 적용 일시는 그 공지를 등록한 시각, 긴급 중단은 긴급 중단 공지를 등록한 시각이다
  // (긴급 중단 공지 없이 예고한 날에 중단했으면 그 중단일)
  const budgetNotice = published.find((n) => n.type === "BUDGET_NOTICE" && n.stopAt?.startsWith(thisMonth));
  const scheduledAt = budgetNotice?.stopAt ?? null;
  const noticedAt = budgetNotice?.createdAt ?? null;
  const stoppedAt = published.find((n) => n.type === "EMERGENCY_STOP" && n.createdAt.startsWith(thisMonth))?.createdAt ?? scheduledAt;
  const noticed = b?.status === "NOTICED";
  const stopped = b?.status === "STOPPED";
  const noticeAndStop = async () => {
    const t = thisYearMonth();
    await noticeStop(t.year, t.month);
    onFlash(noticeDays != null ? `공지 후 중단이 예약되었습니다 (${noticeDays}일 뒤 00:00 중단)` : "공지 후 중단이 예약되었습니다");
    budget.reload();
  };

  return (
    <section className="card space-y-4 !p-5">
      <div className="flex flex-wrap items-center gap-2">
        <h2 className="text-lg font-bold">중단 관리</h2>
      </div>
      {budget.error && <p role="alert" className="rounded-lg bg-red-50 px-3 py-2 text-[13px] font-medium text-red-600">{budget.error}</p>}
      {!budget.loading && !budget.error && !b && <p className="note rounded-lg bg-amber-50 px-3 py-3 text-amber-800">이번 달 예산이 없어 중단할 대상이 없어요.</p>}
      {b && (
        <ul className="divide-y divide-slate-100 overflow-hidden rounded-lg border border-slate-200">
          <StopRow
            title="공지 후 중단"
            state={noticed ? { tone: "amber", label: noticedAt && `${stopTime(noticedAt)} 적용` } : undefined}
            action={
              <ConfirmButton
                label="공지 후 중단"
                disabled={b.status !== "ACTIVE"}
                message={`${noticeDays != null ? `${noticeDays}일 뒤 00:00에` : "며칠 뒤"} 적립을 중단하고 이용자에게 바로 알려요. 되돌릴 수 없어요. 진행할까요?`}
                onConfirm={noticeAndStop}
                className="btn btn-outline btn-sm !w-auto"
              />
            }
          >
            {noticed
              ? scheduledAt ? `${stopTime(scheduledAt)} 중단 예정` : "중단 예정"
              : noticeDays != null ? `${noticeDays}일 뒤 00:00에 중단하고 바로 알려요.` : "알리고 며칠 뒤 중단해요."}
          </StopRow>
          <StopRow
            title="긴급 중단"
            state={stopped ? { tone: "red", label: stoppedAt && `${stopTime(stoppedAt)} 적용` } : undefined}
            action={
              <ConfirmButton label="긴급 중단" disabled={b.status !== "ACTIVE" && b.status !== "NOTICED"} message="적립을 바로 긴급 중단해요. 진행할까요?" onConfirm={async () => { await emergencyStop(b.budgetYear, b.budgetMonth); onFlash("적립을 긴급 중단했어요"); budget.reload(); }} />
            }
          >
            {stopped ? "적립이 중단됐어요." : "바로 중단하고 공지해요."}
          </StopRow>
        </ul>
      )}
      <div className="flex flex-wrap items-center gap-2 text-[13px]">
        <span className="font-bold">자동 중단 기준</span>
        <HelpNote label="자동 중단 기준">
          <HelpList items={[
            b ? `대비금: 이 달 ${won(b.contingencyAmount)} (배정할 때 정한 값)` : `대비금: 월 배정의 ${contingencyRate != null ? pctText(contingencyRate) : "일부"}`,
            `남은 예산이 대비금 이하: 공지하고 ${noticeDays != null ? `${noticeDays}일` : "며칠"} 뒤 00:00에 중단`,
            `대비금의 ${b ? `${b.emergencyPercent}%` : emergencyRatio != null ? pctText(emergencyRatio) : "일부"} 이하: 바로 긴급 중단`,
          ]} />
        </HelpNote>
      </div>
    </section>
  );
}

function BudgetBody() {
  const [tab, setTab] = useTab(BUDGET_TABS);
  const [saved, setSaved] = useState("");
  // 이월할 때마다 늘려, 연간 계획과 적립 상태를 다시 불러온다
  const [moved, setMoved] = useState(0);
  const { year: thisYear, month } = thisYearMonth();
  // 다음 해 예산은 미리 배정할 수 있어 올해와 다음 해를 고른다
  const [year, setYear] = useState(thisYear);
  // 안내 문구에 쓰는 서버 설정값. 못 불러오면 숫자 없이 안내한다
  const rules = useLoad(() => getCashbackRules(), []).data;
  const flash = (m: string) => { setSaved(m); setTimeout(() => setSaved(""), 3000); };

  return (
    <div className="mx-auto max-w-5xl space-y-5">
      <h1 className="text-2xl font-extrabold">예산 관리</h1>
      <Tabs items={BUDGET_TABS} active={tab} onChange={setTab} label="예산 관리 묶음" />
      <Toast message={saved} />
      {/* 현황은 배정을 저장한 값이 보이도록 열 때마다 새로 읽는다 */}
      {tab === "month" && (
        <>
          <MonthBudget year={thisYear} thisMonth={month} onFlash={flash} onChanged={() => setMoved((n) => n + 1)} />
          <StopControl key={moved} contingencyRate={rules?.contingencyRate} emergencyRatio={rules?.emergencyRatio} noticeDays={rules?.noticeDays} onFlash={flash} />
        </>
      )}
      {/* 입력하던 값이 탭을 오가도 남도록, 연간 계획은 숨기기만 한다 */}
      <div hidden={tab !== "plan"}>
        {/* 다음 해는 지난 달이 없어 1월부터 배정할 수 있다. 해를 바꾸면 입력하던 값은 버린다 */}
        <BudgetPlanner key={`${year}-${moved}`} year={year} years={[thisYear, thisYear + 1]} onYear={setYear} thisMonth={year === thisYear ? month : 1} contingencyRate={rules?.contingencyRate} emergencyRatio={rules?.emergencyRatio} onFlash={flash} />
      </div>
    </div>
  );
}

// 예산 관리: 이번 달(현황·이월·적립 중단)과 연간 계획(연·월 배정, 기본 요율). 달 중 요율 인하와 한도는 정책 관리에서 바꾼다
export default function AdminBudgetPage() {
  return (
    <Suspense fallback={null}>
      <BudgetBody />
    </Suspense>
  );
}
