"use client";

import { useEffect, useState, type MouseEvent } from "react";
import Header from "@/components/Header";
import { ApiError } from "@/lib/api";
import { addDays, ymd } from "@/lib/dates";
import { cancelPayment, getMerchantPayment } from "@/lib/endpoints";
import { won } from "@/lib/format";
import { paymentErrorText } from "@/lib/paymentErrors";
import type { MerchantPaymentItem } from "@/lib/types";
import DayPayments from "./DayPayments";
import { fmtDay, fmtFull, payNo } from "./paymentFormat";

const TABS = [
  { value: "today", label: "당일결제내역" },
  { value: "date", label: "날짜별 조회" },
] as const;
type Tab = (typeof TABS)[number]["value"];

type Notice = { kind: "ok" | "error"; message: string };

// 한국 날짜 기준으로 하루 앞뒤로 옮긴다. 정오로 잡아 시간대 차이로 날짜가 어긋나지 않게 한다
const shiftDay = (day: string, days: number) => ymd(addDays(new Date(`${day}T12:00:00+09:00`), days));

// 날짜 칸의 어느 곳을 눌러도 달력이 열리게 한다. 지원하지 않는 브라우저에서는 기본 동작(달력 아이콘)을 그대로 쓴다
const openPicker = (e: MouseEvent<HTMLInputElement>) => {
  try {
    e.currentTarget.showPicker?.();
  } catch {
    // 일부 브라우저는 사용자 동작이 아니면 거절한다. 입력은 그대로 할 수 있다
  }
};

// 점주의 결제 내역. 당일결제내역과 날짜별 조회는 목록에서 영수증 창을 열어 취소하고, 영수증 번호를 아는 결제는 결제번호로 조회해 아래에 나온 영수증에서 전액 취소한다 (가맹점은 토큰의 회원으로 찾는다)
export default function MerchantPaymentsPage() {
  const today = ymd(new Date());
  const [tab, setTab] = useState<Tab>("today");
  const [day, setDay] = useState(() => shiftDay(ymd(new Date()), -1));
  const [refresh, setRefresh] = useState(0);
  const [selected, setSelected] = useState<MerchantPaymentItem | null>(null);
  const [lookupInput, setLookupInput] = useState("");
  const [lookup, setLookup] = useState<MerchantPaymentItem | null>(null);
  const [lookupBusy, setLookupBusy] = useState(false);
  const [lookupError, setLookupError] = useState("");
  const [asking, setAsking] = useState(false);
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState<Notice | null>(null);

  const open = (p: MerchantPaymentItem) => {
    setSelected(p);
    setAsking(false);
    setNotice(null);
  };
  const close = () => {
    setSelected(null);
    setLookup(null);
    setAsking(false);
    setNotice(null);
  };
  const pickTab = (value: Tab) => {
    setTab(value);
    setLookupInput("");
    setLookupError("");
    close();
  };

  const search = async (e: React.FormEvent) => {
    e.preventDefault();
    const id = Number(lookupInput.replace(/\D/g, ""));
    if (!Number.isInteger(id) || id <= 0) {
      setLookupError("결제번호를 입력해 주세요");
      return;
    }
    setLookupBusy(true);
    setLookupError("");
    setLookup(null);
    setAsking(false);
    setNotice(null);
    try {
      setLookup(await getMerchantPayment(id));
    } catch (err) {
      setLookupError(err instanceof ApiError ? paymentErrorText(err.code, err.message) : paymentErrorText());
    } finally {
      setLookupBusy(false);
    }
  };

  const cancel = async (id: number) => {
    setBusy(true);
    setNotice(null);
    try {
      const res = await cancelPayment(id);
      setNotice({ kind: "ok", message: `${payNo(id)} ${won(res.amount)} 결제를 취소했어요. 데브머니 ${won(res.walletUsedAmount)}, 캐시백 ${won(res.cashbackUsedAmount)}이 돌아갔어요` });
      setAsking(false);
      setRefresh((n) => n + 1);
      // 취소는 이미 처리됐다. 영수증만 다시 읽지 못해도 안내는 그대로 둔다
      try {
        const fresh = await getMerchantPayment(id);
        if (selected?.paymentId === id) setSelected(fresh);
        if (lookup?.paymentId === id) setLookup(fresh);
      } catch {
        /* 영수증만 다시 읽지 못했다 */
      }
    } catch (e) {
      setNotice({ kind: "error", message: e instanceof ApiError ? paymentErrorText(e.code, e.message) : paymentErrorText() });
    } finally {
      setBusy(false);
    }
  };

  const receiptProps = (p: MerchantPaymentItem) => ({
    p,
    asking,
    busy,
    notice,
    onAsk: () => { setAsking(true); setNotice(null); },
    onBack: () => setAsking(false),
    onCancel: () => cancel(p.paymentId),
    onClose: close,
  });

  const topNotice = notice && !selected && !lookup ? notice : null;

  return (
    <>
      <Header title="결제 내역" />
      <div className="space-y-3 px-5 pb-5">
        <div className="mb-1 flex gap-2" role="tablist" aria-label="결제 내역 구분">
          {TABS.map((t) => (
            <button key={t.value} type="button" role="tab" aria-selected={tab === t.value} onClick={() => pickTab(t.value)} className={`chip flex-1 text-center ${tab === t.value ? "chip-on" : ""}`}>
              {t.label}
            </button>
          ))}
        </div>

        {topNotice && (
          <p role={topNotice.kind === "error" ? "alert" : "status"} className={`rounded-lg px-3 py-2 text-[13px] font-medium ${topNotice.kind === "error" ? "bg-red-50 text-red-700" : "bg-emerald-50 text-emerald-900"}`}>
            {topNotice.message}
          </p>
        )}

        {tab === "today" && (
          <DayPayments key={today} day={today} summaryTitle={`당일 순매출 (${today})`} listTitle="당일결제내역" emptyText="당일결제내역이 없어요." refresh={refresh} onOpen={open} />
        )}

        {tab === "date" && (
          <>
            <section className="card">
              <h2 className="font-bold">날짜별 결제 내역</h2>
              <div className="mt-3 flex items-center gap-2">
                <button type="button" aria-label="전날" disabled={!day} onClick={() => setDay(shiftDay(day, -1))} className="btn btn-outline btn-sm !w-auto shrink-0 disabled:opacity-40">‹</button>
                <input type="date" className="field tabular-nums" value={day} max={today} onChange={(e) => setDay(e.target.value)} onClick={openPicker} aria-label="조회할 날짜" />
                <button type="button" aria-label="다음날" disabled={!day || day >= today} onClick={() => setDay(shiftDay(day, 1))} className="btn btn-outline btn-sm !w-auto shrink-0 disabled:opacity-40">›</button>
              </div>
            </section>

            {day ? (
              <DayPayments key={day} day={day} summaryTitle={`${fmtDay(day)} 순매출 (${day})`} listTitle={`${fmtDay(day)} 결제내역`} emptyText="이 날의 결제내역이 없어요." refresh={refresh} onOpen={open} />
            ) : (
              <p className="rounded-xl border border-dashed border-slate-300 bg-slate-50 px-4 py-6 text-center text-sm text-slate-500">조회할 날짜를 골라 주세요.</p>
            )}

            <section className="card">
              <h2 className="font-bold">결제번호로 영수증 조회</h2>
              <form onSubmit={search} className="mt-3 flex gap-2">
                <input className="field tabular-nums" value={lookupInput} onChange={(e) => { setLookupInput(e.target.value); setLookupError(""); }} placeholder="예: PAY-0034 또는 34" aria-label="결제번호" autoComplete="off" />
                <button type="submit" disabled={!lookupInput.trim() || lookupBusy} className="btn btn-primary btn-sm !w-auto shrink-0 disabled:opacity-40">{lookupBusy ? "조회 중…" : "조회"}</button>
              </form>
              {lookupError && <p role="alert" className="mt-2 rounded-lg bg-red-50 px-3 py-2 text-[13px] font-medium text-red-700">{lookupError}</p>}
            </section>

            {lookup && <ReceiptCard {...receiptProps(lookup)} />}
          </>
        )}
      </div>

      {selected && <ReceiptModal {...receiptProps(selected)} />}
    </>
  );
}

type ReceiptProps = {
  p: MerchantPaymentItem; asking: boolean; busy: boolean; notice: Notice | null;
  onAsk: () => void; onBack: () => void; onCancel: () => void; onClose: () => void;
};

// 영수증 내용. 목록에서는 창(ReceiptModal) 안에, 결제번호 조회에서는 조회 칸 아래에 그대로 놓인다
function ReceiptCard({ p, asking, busy, notice, onAsk, onBack, onCancel, onClose, modal = false }: ReceiptProps & { modal?: boolean }) {
  const canceled = p.status === "CANCELED";
  return (
    <section className={modal ? "" : "card !p-5"} aria-label="결제 영수증">
      <div className="flex items-center justify-between gap-2">
        <h2 className="text-lg font-bold">결제 영수증</h2>
        <span className="rounded-lg bg-slate-100 px-3 py-1.5 text-[13px] font-bold tabular-nums text-slate-800">결제번호 {payNo(p.paymentId)}</span>
      </div>

      <div className="mt-6 text-center">
        <div className={`text-3xl font-bold tabular-nums ${canceled ? "text-slate-400 line-through" : "text-slate-900"}`}>{won(p.amount)}</div>
        <span className={`badge mt-2 ${canceled ? "badge-bad" : "badge-ok"}`}>{canceled ? "결제 취소" : "결제 완료"}</span>
      </div>

      <dl className="mt-5 divide-y divide-slate-200 border-t border-slate-200 text-[15px]">
        <div className="flex justify-between py-3"><dt className="text-slate-500">데브머니 사용</dt><dd className="font-medium tabular-nums">{won(p.walletUsedAmount)}</dd></div>
        <div className="flex justify-between py-3"><dt className="text-slate-500">캐시백 사용</dt><dd className="font-medium tabular-nums">{won(p.cashbackUsedAmount)}</dd></div>
        <div className="flex justify-between py-3"><dt className="text-slate-500">결제 시각</dt><dd className="font-medium tabular-nums">{fmtFull(p.completedAt)}</dd></div>
        {canceled && (
          <div className="flex justify-between py-3 text-red-600"><dt className="font-semibold">취소 시각</dt><dd className="font-semibold tabular-nums">{fmtFull(p.canceledAt)}</dd></div>
        )}
      </dl>

      {notice && (
        <p role={notice.kind === "error" ? "alert" : "status"} className={`mt-4 rounded-lg px-3 py-2 text-[13px] font-medium ${notice.kind === "error" ? "bg-red-50 text-red-700" : "bg-emerald-50 text-emerald-900"}`}>
          {notice.message}
        </p>
      )}

      {asking && !canceled ? (
        <div role="alertdialog" aria-label="결제 취소 확인" className="mt-5 space-y-3 rounded-xl border border-red-200 bg-red-50 p-4">
          <p className="text-[14px] font-medium text-red-700">{payNo(p.paymentId)} {won(p.amount)} 결제를 전액 취소할까요?</p>
          <div className="flex gap-2.5">
            <button type="button" onClick={onBack} disabled={busy} className="btn btn-outline">돌아가기</button>
            <button type="button" onClick={onCancel} disabled={busy} className="btn !bg-red-600 !text-white hover:!bg-red-700 disabled:opacity-40">{busy ? "취소 중…" : "취소하기"}</button>
          </div>
        </div>
      ) : (
        <div className="mt-5 space-y-2.5">
          {!canceled && <button type="button" onClick={onAsk} className="btn btn-danger">결제 취소</button>}
          <button type="button" onClick={onClose} autoFocus={modal} className={modal ? "btn btn-primary" : "btn btn-outline"}>닫기</button>
        </div>
      )}
    </section>
  );
}

function ReceiptModal(props: ReceiptProps) {
  const { onClose } = props;

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") onClose();
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [onClose]);

  return (
    <div className="fixed inset-0 z-50 flex items-center justify-center bg-black/50 px-5" onClick={onClose} role="presentation">
      <div role="dialog" aria-modal="true" onClick={(e) => e.stopPropagation()} className="max-h-[90vh] w-full max-w-[380px] overflow-y-auto rounded-3xl bg-white p-6 shadow-xl">
        <ReceiptCard {...props} modal />
      </div>
    </div>
  );
}
