"use client";

import { useState, type ReactNode } from "react";
import AnnualBudgetChart from "@/components/AnnualBudgetChart";
import TitleSelect from "@/components/TitleSelect";
import HelpNote, { HelpList } from "@/components/HelpNote";
import BudgetGauge from "@/components/BudgetGauge";
import { getAnnualBudget, getMonthRatios, listMonthlyBudgets, putAnnualBudget, putMonthlyBudget, type AnnualBudget, type MonthlyBudget, getPolicies } from "@/lib/adminApi";
import { pctText } from "@/lib/cashbackApi";
import { won } from "@/lib/format";
import { useLoad } from "@/lib/useLoad";

const MONTH_LABELS = ["1월", "2월", "3월", "4월", "5월", "6월", "7월", "8월", "9월", "10월", "11월", "12월"];
const SOURCE_TEXT = { SERVICE: "우리 서비스", INCHEON: "인천e음" } as const;
const digits = (v: string) => Number(v.replace(/\D/g, "")) || 0;

// 연간 계획: 연 예산 현황, 월별 집행 그래프, 연·월 예산 배정. thisMonth 앞의 달은 고정한다
type Props = {
  year: number; years: number[]; onYear: (year: number) => void; thisMonth: number; contingencyRate?: number; emergencyRatio?: number;
  onFlash: (message: string) => void; onChanged?: () => void;
};

export default function BudgetPlanner({ year, years, onYear, thisMonth, contingencyRate, emergencyRatio, onFlash, onChanged }: Props) {
  const annualLoad = useLoad(() => getAnnualBudget(year), [year]);
  const monthlyLoad = useLoad(() => listMonthlyBudgets(year), [year]);
  // 이 해에 저장한 요율이 없을 때 기본 요율 칸에 채울 지난 해 값. 못 불러오면 10% 로 시작한다
  const prevLoad = useLoad(() => listMonthlyBudgets(year - 1).catch(() => []), [year]);
  const reload = () => { annualLoad.reload(); monthlyLoad.reload(); };
  // 월 배정 저장 오류. 앞 달만 저장되면 다시 불러오며 아래 화면이 새로 시작해, 안내가 남도록 여기에 둔다
  const [allocError, setAllocError] = useState("");
  // 불러오는 중이거나 실패해도 다른 해를 고를 수 있게 제목은 늘 보인다
  const yearSelect = <TitleSelect label="보는 연도" value={year} options={years.map((y) => ({ value: y, text: `${y}년` }))} onChange={onYear} />;

  if (annualLoad.loading || monthlyLoad.loading || prevLoad.loading) return <div className="card space-y-3 !p-5"><h3 className="flex">{yearSelect}</h3><p className="note">예산을 불러오는 중…</p></div>;
  if (annualLoad.error || monthlyLoad.error) {
    return (
      <div className="card space-y-3 !p-5">
        <h3 className="flex">{yearSelect}</h3>
        <p role="alert" className="rounded-lg bg-red-50 px-3 py-2 text-[13px] font-medium text-red-600">{annualLoad.error ?? monthlyLoad.error}</p>
        <button type="button" className="btn btn-outline btn-sm !w-auto" onClick={reload}>다시 불러오기</button>
      </div>
    );
  }
  // 서버 값이 바뀌면 key 가 달라져 입력칸이 서버 값으로 다시 시작한다
  const version = JSON.stringify([annualLoad.data, monthlyLoad.data]);
  return (
    <Planner
      key={version}
      yearSelect={yearSelect}
      year={year}
      thisMonth={thisMonth}
      contingencyRate={contingencyRate}
      emergencyRatio={emergencyRatio}
      savedAnnual={annualLoad.data}
      monthly={monthlyLoad.data ?? []}
      previous={prevLoad.data ?? []}
      error={allocError}
      setError={setAllocError}
      onFlash={onFlash}
      onSaved={() => { reload(); onChanged?.(); }}
    />
  );
}

type PlannerProps = {
  yearSelect: ReactNode;
  year: number; thisMonth: number; contingencyRate?: number; emergencyRatio?: number; savedAnnual: AnnualBudget | null; monthly: MonthlyBudget[];
  onFlash: (message: string) => void; onSaved: () => void; previous: MonthlyBudget[];
  error: string; setError: (message: string) => void;
};

function Planner({ yearSelect, year, thisMonth, contingencyRate, emergencyRatio, savedAnnual, monthly, previous, onFlash, onSaved, error, setError }: PlannerProps) {
  // 위 연 예산 칸에 입력 중인 값. 월 배정은 저장한 연 예산(annual)으로 계산한다
  const [annualInput, setAnnualInput] = useState(savedAnnual?.totalAmount ?? 0);
  const [annualError, setAnnualError] = useState("");
  // 연 예산은 글자로 보이고, 수정(없으면 등록)을 눌러야 입력칸이 나온다. 저장하면 화면이 다시 시작해 글자로 돌아간다
  const [editingAnnual, setEditingAnnual] = useState(false);
  const annual = savedAnnual?.totalAmount ?? 0;
  const [alloc, setAlloc] = useState<number[]>(() => {
    const next = Array(12).fill(0) as number[];
    for (const m of monthly) next[m.budgetMonth - 1] = m.allocatedAmount;
    return next;
  });
  // 기본 요율 칸의 시작값: 이 해에 저장한 값(고칠 수 있는 달 먼저), 없으면 지난 해에 마지막으로 저장한 값, 그것도 없으면 10%
  const [defaultRate] = useState(() => {
    const rated = (list: MonthlyBudget[]) => list.filter((m) => m.baseRate != null).sort((a, b) => a.budgetMonth - b.budgetMonth);
    const own = rated(monthly);
    const editable = own.find((m) => m.budgetMonth >= thisMonth && m.reservedAmount + m.paidAmount + m.carriedOutAmount === 0);
    const saved = (editable ?? own.at(-1) ?? rated(previous).at(-1))?.baseRate;
    return saved != null ? String(Math.round(saved * 1000) / 10) : "10";
  });
  const [baseRate, setBaseRate] = useState(defaultRate);
  // 요율은 비울 수 없고 0보다 크고 100 이하여야 한다
  const rateValid = baseRate.trim() !== "" && Number(baseRate) > 0 && Number(baseRate) <= 100;
  const [busy, setBusy] = useState(false);
  // 월 배정은 읽기만 되고, 수정을 눌러야 요율과 금액 입력칸, 배분·저장 버튼이 나온다. 저장하면 화면이 다시 시작해 읽기로 돌아간다
  const [editingAlloc, setEditingAlloc] = useState(false);
  const trend = useLoad(() => getMonthRatios(year), [year]);
  const ratios = trend.data?.ratios ?? [];

  const byMonth = new Map(monthly.map((m) => [m.budgetMonth, m]));
  // 달 중 인하는 월 기본 요율을 바꾸지 않고 요율 구간을 만든다. 그 달에 시작하는 구간을 기본 요율 옆에 함께 보여 준다
  const policies = useLoad(() => getPolicies(), []);
  const nowKst = new Date().toLocaleString("sv-SE", { timeZone: "Asia/Seoul" }).replace(" ", "T");
  const cutOf = (month: number) => {
    const prefix = `${year}-${String(month).padStart(2, "0")}-`;
    return policies.data?.filter((p) => p.startsAt.startsWith(prefix)).sort((a, b) => b.startsAt.localeCompare(a.startsAt))[0];
  };
  // 지난 달이거나 예약·지급·이월이 시작된 달은 서버(changeAllocated)가 배정 변경을 거절한다
  const isLocked = (i: number) => {
    const m = byMonth.get(i + 1);
    return i + 1 < thisMonth || (!!m && m.reservedAmount + m.paidAmount + m.carriedOutAmount > 0);
  };

  const sum = alloc.reduce((a, b) => a + b, 0);
  const unassigned = annual - sum;
  const over = unassigned < 0;
  const hasAnnual = !!savedAnnual;

  const annualTotal = savedAnnual ? savedAnnual.totalAmount + savedAnnual.carriedInAmount - savedAnnual.carriedOutAmount : 0;

  // 그래프의 배정 예정: 저장한 연 예산에서 배정한 금액을 뺀 나머지를, 이번 달부터의 미배정 달에 예측 지표 비율로 나눈다
  // (비율이 없으면 날 수로). 만 원 단위로 내리며 저장하지 않는다
  const planned = (() => {
    const rest = Math.max(0, annual - monthly.reduce((a, m) => a + m.allocatedAmount, 0));
    const weights = Array.from({ length: 12 }, (_, i) =>
      byMonth.has(i + 1) || i + 1 < thisMonth ? 0 : (ratios[i] ?? 1) * new Date(year, i + 1, 0).getDate());
    const total = weights.reduce((a, b) => a + b, 0);
    return weights.map((w) => (total > 0 ? Math.floor((rest * w) / total / 10_000) * 10_000 : 0));
  })();

  const setOne = (i: number, v: number) => setAlloc((a) => a.map((x, idx) => (idx === i ? v : x)));
  // 고정된 달을 뺀 배분 가능액을 고정되지 않은 달에 가중치대로 나눠 만 원 단위로 내린다
  const fill = (weightOf: (i: number) => number) => {
    const weights = alloc.map((_, i) => (isLocked(i) ? 0 : weightOf(i)));
    const total = weights.reduce((a, b) => a + b, 0);
    if (total <= 0) return;
    const rest = Math.max(0, annual - alloc.reduce((s, v, i) => (isLocked(i) ? s + v : s), 0));
    setAlloc((a) => a.map((v, i) => (isLocked(i) ? v : Math.floor((rest * weights[i]) / total / 10_000) * 10_000)));
  };
  const fillEven = () => fill(() => 1);
  // 비율은 하루 평균 기준이라 배정하는 달의 날 수를 곱한다
  const fillByTrend = () => fill((i) => ratios[i] * new Date(year, i + 1, 0).getDate());

  const saveAnnual = async () => {
    setBusy(true);
    setAnnualError("");
    try {
      await putAnnualBudget(year, annualInput);
      onFlash(`${year}년 연 예산이 저장되었습니다`);
      onSaved();
    } catch (e) {
      setAnnualError(e instanceof Error ? e.message : "처리하지 못했어요");
    } finally {
      setBusy(false);
    }
  };

  // 입력하던 값을 버리고 저장한 값으로 돌아간다
  const cancelAlloc = () => {
    setAlloc(Array.from({ length: 12 }, (_, i) => byMonth.get(i + 1)?.allocatedAmount ?? 0));
    setBaseRate(defaultRate);
    setError("");
    setEditingAlloc(false);
  };

  const saveAlloc = () => {
    if (!rateValid) return;
    const rate = Number(baseRate) / 100;
    // 금액이 바뀐 달과, 요율을 고쳤으면 요율이 다른 배정 달을 보낸다. 줄이는 달을 먼저 처리해야 합계가 연 예산을 넘지 않는다.
    // 요율을 고치지 않았으면 달마다 다른 기존 요율을 덮어쓰지 않고, 새로 배정하는 달에만 보이는 값을 넣는다
    const edited = baseRate.trim() !== defaultRate;
    const rateDiffers = (i: number) => {
      const saved = byMonth.get(i + 1)?.baseRate;
      return edited && byMonth.has(i + 1) && (saved == null || Math.abs(saved - rate) > 0.00001);
    };
    const changes = alloc
      .map((v, i) => ({ i, v, old: byMonth.get(i + 1)?.allocatedAmount ?? 0, exists: byMonth.has(i + 1) }))
      .filter((c) => !isLocked(c.i) && (c.v !== c.old || rateDiffers(c.i)) && (c.exists || c.v > 0))
      .sort((a, b) => a.v - a.old - (b.v - b.old));
    if (changes.length === 0) { onFlash("바뀐 배정이 없습니다"); setEditingAlloc(false); return; }
    void saveChanges(changes.map((c) => ({ ...c, rate: edited || !c.exists ? rate : undefined })));
  };

  // 순차 저장 중 한 달이 실패해도 앞서 저장된 달은 화면에 반영하고, 어디까지 저장됐는지 알려 준다
  const saveChanges = async (changes: { i: number; v: number; rate: number | undefined }[]) => {
    setBusy(true);
    setError("");
    let saved = 0;
    try {
      for (const c of changes) {
        await putMonthlyBudget(year, c.i + 1, c.v, c.rate);
        saved += 1;
      }
      onFlash(`${changes.length}개 달의 예산 배정이 저장되었습니다`);
    } catch (e) {
      const reason = e instanceof Error ? e.message : "처리하지 못했어요";
      const failed = MONTH_LABELS[changes[saved].i];
      setError(saved === 0 ? reason : `${saved}개 달은 저장했지만 ${failed}부터는 저장하지 못했어요. ${reason}`);
    } finally {
      if (saved > 0) onSaved();
      setBusy(false);
    }
  };

  return (
    <div className="space-y-6">
      <section className="card space-y-3 !p-5" aria-label="연 예산 현황">
        <h3 className="flex">{yearSelect}</h3>
        <form
          className="flex min-h-10 flex-wrap items-center gap-2 text-sm"
          onSubmit={(e) => { e.preventDefault(); if (editingAnnual && !busy && annualInput > 0 && annualInput !== savedAnnual?.totalAmount) void saveAnnual(); }}
        >
          {editingAnnual ? (
            <>
              <label htmlFor="annual-total" className="font-bold">연 예산</label>
              <input
                id="annual-total"
                autoFocus
                className="field !w-44 text-right text-lg font-bold tabular-nums"
                inputMode="numeric"
                placeholder="금액 입력"
                value={annualInput > 0 ? annualInput.toLocaleString("ko-KR") : ""}
                onChange={(e) => setAnnualInput(digits(e.target.value))}
              />
              <span className="font-bold">원</span>
              <button key="save" type="submit" disabled={busy || annualInput <= 0 || annualInput === savedAnnual?.totalAmount} className="btn btn-primary btn-sm !w-auto disabled:opacity-40">저장</button>
              <button key="cancel" type="button" disabled={busy} onClick={() => { setEditingAnnual(false); setAnnualInput(annual); setAnnualError(""); }} className="btn btn-outline btn-sm !w-auto disabled:opacity-40">취소</button>
            </>
          ) : (
            <>
              <span className="font-bold">연 예산</span>
              <span className="text-lg font-bold tabular-nums">{hasAnnual ? won(annual) : "미등록"}</span>
              <button key="edit" type="button" onClick={() => setEditingAnnual(true)} className="btn btn-outline btn-sm !w-auto">{hasAnnual ? "수정" : "등록"}</button>
            </>
          )}
          {savedAnnual && annualTotal !== savedAnnual.totalAmount && <span className="note tabular-nums">이월 반영 {won(annualTotal)}</span>}
        </form>
        {annualError && <p role="alert" className="rounded-lg bg-red-50 px-3 py-2 text-[13px] font-medium text-red-600">{annualError}</p>}
        {savedAnnual ? (
          <BudgetGauge total={annualTotal} paid={savedAnnual.paidAmount} reserved={savedAnnual.reservedAmount} remaining={savedAnnual.remainingAmount} />
        ) : (
          <p role="status" className="rounded-lg bg-amber-50 px-3 py-2 text-[13px] font-medium text-amber-800">
            {year}년 연 예산이 아직 없어요. 연 예산을 먼저 등록해야 월별로 배정할 수 있고, 배정이 없는 달의 결제는 적립이 제외돼요.
          </p>
        )}
      </section>

      <AnnualBudgetChart year={year} planned={planned} />

      <section className="card space-y-3 !p-5" aria-label="월별 예산 배정">
        <div className="flex flex-wrap items-center gap-2">
          <h3 className="font-bold">월별 예산 배정</h3>
          <HelpNote label="월별 예산 배정">
            <HelpList items={[
              "지난 달과 적립·이월이 시작된 달은 변경 불가",
              `대비금: 배정을 저장할 때 월 배정의 ${contingencyRate != null ? pctText(contingencyRate) : "일부"}. 긴급중단선은 대비금의 ${emergencyRatio != null ? pctText(emergencyRatio) : "일부"}. 정책 관리의 한도 설정에서 바꾸고, 이미 배정한 달은 바뀌지 않아요`,
              "균등·예측 기반 배분은 칸만 채움. 배정 저장을 눌러야 반영",
              trend.data && ratios.length === 0 && "12달 자료가 있는 지난 해가 없어 예측 기반 배분 불가",
              trend.data && ratios.length > 0 && `예측 기반: ${trend.data.basis.map((b) => `${b.year}년(${b.sources.map((s) => SOURCE_TEXT[s]).join("·")})`).join(", ")} 결제 흐름 평균. 참고용`,
              "지급 예정·차감·복원은 결제 때 자동 반영",
            ]} />
          </HelpNote>
        </div>

        <div className="flex min-h-10 flex-wrap items-center gap-2 text-sm">
          <span className="text-slate-600">기본 요율</span>
          {editingAlloc ? (
            <>
              <input className="field !w-20 text-right tabular-nums" inputMode="decimal" value={baseRate} onChange={(e) => setBaseRate(e.target.value.replace(/[^\d.]/g, ""))} aria-label="기본 요율(%)" required aria-invalid={!rateValid} />
              <span>%</span>
            </>
          ) : (
            <b className="tabular-nums">{defaultRate}%</b>
          )}
          <HelpNote label="기본 요율">
            <HelpList items={[
              "미리 채우는 값: 저장한 값 → 지난해 값 → 10%",
              "바꿔서 저장: 고정되지 않은 배정 달 모두에 적용",
              "그대로 저장: 기존 달은 유지, 새로 배정하는 달에만 적용",
            ]} />
          </HelpNote>
          <div className="ml-auto flex flex-wrap justify-end gap-2">
            {editingAlloc ? (
              <>
                <button key="save" type="button" disabled={busy || over || !hasAnnual || !rateValid} onClick={saveAlloc} className="btn btn-primary btn-sm !w-auto disabled:opacity-40">배정 저장</button>
                <button key="even" type="button" disabled={busy || !hasAnnual} onClick={fillEven} className="btn btn-outline btn-sm !w-auto">균등 배분</button>
                <button key="trend" type="button" disabled={busy || !hasAnnual || ratios.length === 0} onClick={fillByTrend} className="btn btn-outline btn-sm !w-auto disabled:opacity-40">예측 기반 배분</button>
                <button key="cancel" type="button" disabled={busy} onClick={cancelAlloc} className="btn btn-outline btn-sm !w-auto disabled:opacity-40">취소</button>
              </>
            ) : (
              <button key="edit" type="button" disabled={!hasAnnual} onClick={() => { setError(""); setEditingAlloc(true); }} className="btn btn-outline btn-sm !w-auto disabled:opacity-40">수정</button>
            )}
          </div>
        </div>
        {editingAlloc && trend.error && <p className="note text-right">예측 지표를 불러오지 못했어요. {trend.error}</p>}
        {editingAlloc && !rateValid && <p role="alert" className="rounded-lg bg-red-50 px-3 py-2 text-[13px] font-medium text-red-600">기본 요율은 0보다 크고 100 이하인 숫자로 입력해 주세요.</p>}

        <ul className="grid grid-cols-2 gap-2 sm:grid-cols-3 lg:grid-cols-4">
          {MONTH_LABELS.map((label, i) => {
            const locked = isLocked(i);
            const base = byMonth.get(i + 1)?.baseRate;
            const cut = cutOf(i + 1);
            const contingency = byMonth.get(i + 1)?.contingencyAmount; // 저장된 값. 입력 중인 금액은 반영하지 않는다
            return (
              <li key={label} className="rounded-lg border border-slate-200 bg-white p-2.5">
                <div className="mb-1 flex items-center justify-between">
                  <span className="text-sm font-bold text-slate-700">{label}</span>
                  {locked && <span className="badge badge-plain">고정</span>}
                </div>
                {/* 요율이 없는 달도 줄을 남겨 입력칸의 높이를 맞춘다 */}
                <p className="mb-1 min-h-4 text-xs font-medium tabular-nums text-slate-500">
                  {base != null && `기본 ${pctText(base)}`}
                  {cut && <span className="font-bold text-amber-800"> → {cut.startsAt > nowKst ? "인하 예정" : "인하"} {pctText(cut.rate)}</span>}
                </p>
                {editingAlloc && !locked ? (
                  <input
                    className="field !py-1.5 text-right text-sm font-medium tabular-nums"
                    inputMode="numeric"
                    value={alloc[i].toLocaleString("ko-KR")}
                    onChange={(e) => setOne(i, digits(e.target.value))}
                    aria-label={`${label} 예산 배정`}
                  />
                ) : (
                  <p className={`py-1.5 text-right text-sm font-bold tabular-nums ${locked ? "text-slate-500" : ""}`}>
                    {byMonth.has(i + 1) ? won(alloc[i]) : <span className="font-medium text-slate-400">미배정</span>}
                  </p>
                )}
                {/* 미배정 달도 줄을 남겨 카드 높이를 맞춘다 */}
                <p className="min-h-4 text-right text-[11px] tabular-nums text-slate-500">{contingency != null && `대비금 : ${won(contingency)}`}</p>
              </li>
            );
          })}
        </ul>

        <dl className="grid gap-2 sm:grid-cols-3">
          <div className="rounded-lg bg-slate-50 px-3 py-2"><dt className="note">배정 합계</dt><dd className="font-bold tabular-nums">{won(sum)}</dd></div>
          <div className="rounded-lg bg-slate-50 px-3 py-2"><dt className="note">연 예산</dt><dd className="font-bold tabular-nums">{won(annual)}</dd></div>
          <div className={`rounded-lg px-3 py-2 ${over ? "bg-red-50" : "bg-emerald-50"}`}>
            <dt className="note">{over ? "초과 배정" : "미배정"}</dt>
            <dd className={`font-bold tabular-nums ${over ? "text-red-700" : "text-emerald-700"}`}>{won(Math.abs(unassigned))}</dd>
          </div>
        </dl>
        {over && <p role="alert" className="rounded-lg bg-red-50 px-3 py-2 text-[13px] font-medium text-red-600">월 배정 합계가 연 예산을 넘었어요. 달별 금액을 줄여 주세요.</p>}
        {error && <p role="alert" className="rounded-lg bg-red-50 px-3 py-2 text-[13px] font-medium text-red-600">{error}</p>}
      </section>
    </div>
  );
}
