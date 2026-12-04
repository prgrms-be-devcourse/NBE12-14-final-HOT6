"use client";

import { useCallback, useEffect, useState } from "react";
import { addDays, ymd } from "@/lib/dates";
import { getReconciliations, runReconciliation } from "@/lib/endpoints";
import type { ReconciliationResultResponse, ReconciliationType } from "@/lib/types";
import { BTN_OUTLINE, BTN_PRIMARY, INPUT, PANEL, errText, fmtMonthDay, fmtTime, openPicker, type Msg } from "./common";
import { CheckIcon, MinusIcon, XIcon } from "./icons";
import ReconGuide from "./ReconGuide";
import ReconHistory from "./ReconHistory";

type TypeInfo = { type: ReconciliationType; label: string; note: string };

const TYPES: TypeInfo[] = [
  { type: "ACCOUNT_BALANCE", label: "계좌 잔액", note: "계좌 잔액 = 계좌 원장 합" },
  { type: "DEVMONEY_BALANCE", label: "데브머니 잔액", note: "지갑 데브머니 = 원장 합" },
  { type: "CASHBACK_BALANCE", label: "캐시백 잔액", note: "지갑 캐시백 = 원장 합" },
  { type: "CASHBACK_EARNING", label: "캐시백 적립 건", note: "적립 건 상태 = 원장 기록" },
  { type: "CASHBACK_BUDGET", label: "캐시백 예산", note: "월·연 예산의 확보·지급 = 적립 건 합계" },
  { type: "CHARGE_TRANSFER", label: "충전", note: "충전액 = 계좌 차감 = 지갑 입금" },
  { type: "REFUND_TRANSFER", label: "환불", note: "환불액 = 지갑 차감 = 계좌 입금" },
  { type: "DAILY_NET_SALES", label: "일 순매출", note: "장부 순매출 = 결제 − 취소" },
  { type: "SETTLEMENT_CARRY", label: "확정액·이월", note: "확정액 + 이월 = 순매출 + 전일 이월" },
  { type: "MONTHLY_PAYOUT", label: "월 지급", note: "월 지급액 = 일 정산 합 = 점주 계좌 원장" },
  { type: "MERCHANT_CLOSURE", label: "해지", note: "해지 가맹점: 대기 건 없음, 차감 = 이월, 확정액 − 차감 = 지급" },
];

const infoOf = (type: ReconciliationType) => TYPES.find((t) => t.type === type) as TypeInfo;

const GROUPS: { title: string; hint?: string; types: ReconciliationType[] }[] = [
  { title: "잔액", hint: "실행 시점 전체 기준", types: ["ACCOUNT_BALANCE", "DEVMONEY_BALANCE", "CASHBACK_BALANCE"] },
  { title: "캐시백", types: ["CASHBACK_EARNING", "CASHBACK_BUDGET"] },
  { title: "충전과 환불", types: ["CHARGE_TRANSFER", "REFUND_TRANSFER"] },
  { title: "정산", types: ["DAILY_NET_SALES", "SETTLEMENT_CARRY", "MONTHLY_PAYOUT", "MERCHANT_CLOSURE"] },
];

function StatusPill({ r }: { r: ReconciliationResultResponse | undefined }) {
  if (!r) return <span className="inline-flex items-center gap-1 rounded-full bg-slate-100 py-1 pr-[9px] pl-[7px] text-sm font-bold text-slate-500"><MinusIcon />기록 없음</span>;
  if (r.status === "MATCHED") return <span className="inline-flex items-center gap-1 rounded-full bg-emerald-50 py-1 pr-[9px] pl-[7px] text-sm font-bold text-emerald-700"><CheckIcon />일치</span>;
  if (r.status === "MISMATCHED") return <span className="inline-flex items-center gap-1 rounded-full bg-red-50 py-1 pr-[9px] pl-[7px] text-sm font-bold text-red-700"><XIcon />불일치 {r.mismatchCount}</span>;
  return <span className="inline-flex items-center gap-1 rounded-full bg-red-50 py-1 pr-[9px] pl-[7px] text-sm font-bold text-red-700"><XIcon />오류</span>;
}

// 원장 대사 11종을 실행하고 결과와 실행 이력, 불일치 해결 안내를 보여 준다
export default function ReconPanel() {
  const [reconDate, setReconDate] = useState("");
  const [results, setResults] = useState<ReconciliationResultResponse[]>([]);
  const [reconBusy, setReconBusy] = useState(false);
  const [reconMsg, setReconMsg] = useState<Msg>(null);

  // 최근 일주일의 대사 결과. 서버는 최근 실행 순으로 준다
  const loadResults = useCallback(() => {
    const today = new Date();
    return getReconciliations(ymd(addDays(today, -6)), ymd(today)).then(setResults);
  }, []);

  useEffect(() => {
    loadResults().catch((e) => setReconMsg({ ok: false, text: errText(e, "대사 결과를 불러오지 못했어요") }));
  }, [loadResults]);

  const runRecon = async () => {
    setReconBusy(true);
    setReconMsg(null);
    try {
      const fresh = await runReconciliation(reconDate || undefined);
      setResults((prev) => [...fresh, ...prev]);
      const missing = TYPES.length - fresh.length;
      if (missing > 0) {
        // 서버가 일부 종류를 돌려주지 않았다. 일치한다고 보이면 안 된다
        setReconMsg({ ok: false, text: `${TYPES.length}종류 중 ${fresh.length}종류만 결과가 왔어요. 나머지 ${missing}종류는 실행되지 않았어요` });
      }
    } catch (e) {
      setReconMsg({ ok: false, text: errText(e, "대사를 실행하지 못했어요") });
    } finally {
      setReconBusy(false);
    }
  };

  // 종류별로 가장 최근에 실행한 결과 하나만 보여 준다
  const latestOf = (type: ReconciliationType) => results.find((r) => r.type === type);

  const latest = TYPES.map((t) => latestOf(t.type));
  const recorded = latest.filter((r): r is ReconciliationResultResponse => r !== undefined);
  const matched = recorded.filter((r) => r.status === "MATCHED").length;
  const bad = recorded.filter((r) => r.status !== "MATCHED").length;
  const hasError = recorded.some((r) => r.status === "ERROR");
  const noRecord = TYPES.length - recorded.length;
  const checked = recorded.reduce((sum, r) => sum + r.checkedCount, 0);
  const lastRun = recorded.reduce<ReconciliationResultResponse | null>((a, r) => (a === null || r.executedAt > a.executedAt ? r : a), null);

  const tone = bad > 0 ? "bad" : noRecord === 0 ? "ok" : "idle";
  const toneBox = { ok: "bg-emerald-50 text-emerald-800", bad: "bg-red-50 text-red-700", idle: "bg-slate-100 text-slate-600" }[tone];
  const toneIcon = { ok: "text-emerald-500", bad: "text-red-600", idle: "text-slate-400" }[tone];
  const summaryTitle =
    recorded.length === 0 ? "대사 기록 없음" : bad > 0 ? `${hasError ? "불일치·오류" : "불일치"} ${bad}건` : noRecord === 0 ? "모두 일치" : `기록 없음 ${noRecord}건`;

  return (
    <section className={PANEL} aria-labelledby="recon-heading">
      <div className="flex flex-wrap items-center justify-between gap-3 px-6 pt-[18px]">
        <h2 id="recon-heading" className="text-lg font-bold">원장 대사<span className="ml-2 text-sm font-medium text-slate-500">{TYPES.length}종 · 독립 실행 · 읽기 전용</span></h2>
        <div className="flex flex-wrap items-end gap-2.5">
          <label className="block"><span className="label">대사 기준일</span><input type="date" className={INPUT} value={reconDate} onChange={(e) => setReconDate(e.target.value)} onClick={openPicker} /></label>
          <button type="button" onClick={runRecon} disabled={reconBusy} className={BTN_PRIMARY}>{reconBusy ? "실행 중…" : "대사 실행"}</button>
          <button type="button" onClick={() => loadResults().catch((e) => setReconMsg({ ok: false, text: errText(e, "대사 결과를 불러오지 못했어요") }))} className={BTN_OUTLINE}>결과 새로고침</button>
        </div>
      </div>

      {reconMsg && <p role={reconMsg.ok ? "status" : "alert"} className={`mx-6 mt-3.5 rounded-lg px-3 py-2 text-sm font-medium ${reconMsg.ok ? "bg-emerald-50 text-emerald-800" : "bg-red-50 text-red-700"}`}>{reconMsg.text}</p>}

      <div role="status" className={`mx-6 mt-4 flex flex-wrap items-center gap-4 rounded-xl px-[18px] py-4 ${toneBox}`}>
        <div className={`grid h-12 w-12 shrink-0 place-items-center rounded-full bg-white shadow-[0_1px_2px_rgba(22,35,29,0.1)] ${toneIcon}`}>
          {tone === "bad" ? <XIcon className="h-6 w-6" /> : tone === "ok" ? <CheckIcon className="h-6 w-6" /> : <MinusIcon className="h-6 w-6" />}
        </div>
        <div className="min-w-0 flex-1">
          <h3 className="text-[22px] font-bold tracking-tight">{summaryTitle}</h3>
          {lastRun && (
            <p className="mt-1 text-[15px] leading-relaxed whitespace-pre-line opacity-85">{`기준일 ${lastRun.targetDate}\n마지막 실행 ${fmtTime(lastRun.executedAt)}`}</p>
          )}
        </div>
        <dl className="ml-auto flex gap-5 text-center">
          {[
            { v: matched, l: "일치" },
            { v: bad, l: "불일치" },
            { v: checked, l: "검사한 건" },
          ].map(({ v, l }) => (
            <div key={l} className="flex min-w-14 flex-col-reverse">
              <dt className="text-sm opacity-80">{l}</dt>
              <dd className="text-[28px] leading-tight font-bold tabular-nums">{v}</dd>
            </div>
          ))}
        </dl>
      </div>

      <ReconHistory results={results} labelOf={(type) => infoOf(type).label} />

      <div className="px-6 pt-2 pb-5">
        {GROUPS.map((g) => (
          <div key={g.title}>
            <div className="mt-[18px] flex items-center justify-between pb-2 text-[15px] font-bold text-slate-700">
              <span>{g.title}</span>
              {g.hint && <span className="font-semibold text-slate-400">{g.hint}</span>}
            </div>
            <ul className="border-t border-slate-200">
              {g.types.map((type) => {
                const { label, note } = infoOf(type);
                const r = latestOf(type);
                const isBad = r !== undefined && r.status !== "MATCHED";
                return (
                  <li key={type} className={`grid grid-cols-[104px_minmax(0,1fr)_104px_120px] items-center gap-3 border-b px-1 py-[11px] transition max-sm:grid-cols-[98px_minmax(0,1fr)_76px] ${isBad ? "border-red-200 bg-red-50/40" : "border-slate-100 hover:bg-slate-50"}`}>
                    <span><StatusPill r={r} /></span>
                    <div>
                      <div className="text-base font-semibold">{label}</div>
                      <div className="mt-px text-sm text-slate-500">{note}</div>
                    </div>
                    <div className="text-right text-[15px] text-slate-600 tabular-nums">{r ? <>{r.checkedCount}<em className="ml-0.5 text-sm text-slate-400 not-italic">건</em></> : "–"}</div>
                    <div className="text-right text-sm text-slate-500 tabular-nums max-sm:hidden">{r ? `${fmtMonthDay(r.targetDate)} 기준` : "–"}</div>
                    {isBad && <ReconGuide result={r} />}
                  </li>
                );
              })}
            </ul>
          </div>
        ))}
      </div>
      <ul className="flex list-none flex-col gap-1 px-6 pb-[18px] text-sm text-slate-500">
        <li>날짜를 지정하지 않으면 전일 기준으로 대사해요</li>
        <li>불일치는 기록만 하고 자동으로 고치지 않아요. 불일치가 난 항목에서 해결 방법을 볼 수 있어요</li>
      </ul>
    </section>
  );
}
