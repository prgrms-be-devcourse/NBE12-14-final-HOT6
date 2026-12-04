"use client";

import { useState } from "react";
import { getMerchantPayments } from "@/lib/endpoints";
import { won } from "@/lib/format";
import { useLoad } from "@/lib/useLoad";
import type { MerchantPaymentItem } from "@/lib/types";
import { fmtDay, fmtTime, payNo } from "./paymentFormat";

const STATUSES = [
  { value: "ALL", label: "전체" },
  { value: "COMPLETED", label: "완료" },
  { value: "CANCELED", label: "취소" },
] as const;
type StatusFilter = (typeof STATUSES)[number]["value"];

const PAGE_SIZE = 5;

type Props = {
  day: string; // yyyy-MM-dd
  summaryTitle: string;
  listTitle: string;
  emptyText: string;
  refresh: number; // 결제를 취소하는 등 목록이 바뀌면 올려서 다시 읽는다
  onOpen: (p: MerchantPaymentItem) => void;
};

// 하루의 순매출과 결제 목록. 당일결제내역과 날짜별 조회가 함께 쓴다. 날짜가 바뀌면 부모가 key 로 새로 만든다
export default function DayPayments({ day, summaryTitle, listTitle, emptyText, refresh, onOpen }: Props) {
  const [status, setStatus] = useState<StatusFilter>("ALL");
  const [page, setPage] = useState(0);
  const load = useLoad(() => getMerchantPayments(day, day, page, PAGE_SIZE), [day, page, refresh]);
  const data = load.data;

  const all = data?.payments.content ?? [];
  const items = status === "ALL" ? all : all.filter((p) => (status === "CANCELED") === (p.status === "CANCELED"));

  return (
    <>
      <section className="card">
        <div className="note">{summaryTitle}</div>
        {data ? (
          <>
            <div className={`text-2xl font-bold tabular-nums ${data.netSales < 0 ? "amt-out" : "amt-in"}`}>{won(data.netSales)}</div>
            <dl className="mt-3 space-y-1.5 text-sm">
              <div className="flex justify-between"><dt>결제 {data.paymentCount}건</dt><dd className="font-semibold tabular-nums">{won(data.paymentAmount)}</dd></div>
              <div className="flex justify-between"><dt>취소 {data.cancelCount}건</dt><dd className="font-semibold tabular-nums amt-out">- {won(data.cancelAmount)}</dd></div>
            </dl>
          </>
        ) : load.error ? (
          <p role="alert" className="mt-1 text-[13px] font-medium text-red-700">{load.error}</p>
        ) : (
          <p role="status" className="note mt-1">불러오는 중이에요…</p>
        )}
      </section>

      <h2 className="px-1.5 pt-2 text-base font-medium">{listTitle}</h2>
      <div className="flex flex-wrap gap-2" role="group" aria-label="결제 상태">
        {STATUSES.map((s) => (
          <button key={s.value} type="button" onClick={() => setStatus(s.value)} aria-pressed={status === s.value} className={`chip ${status === s.value ? "chip-on" : ""}`}>
            {s.label}
          </button>
        ))}
      </div>

      {data && items.length === 0 && (
        <p className="rounded-xl border border-dashed border-slate-300 bg-slate-50 px-4 py-6 text-center text-sm text-slate-500">
          {all.length === 0 ? emptyText : "이 상태의 결제 내역이 없어요."}
        </p>
      )}
      {items.length > 0 && (
        <ul className="max-h-[55vh] space-y-2.5 overflow-y-auto overscroll-contain p-0.5">
          {items.map((p) => {
            const canceled = p.status === "CANCELED";
            return (
              <li key={p.paymentId}>
                <button type="button" onClick={() => onOpen(p)} className="flex w-full items-center justify-between gap-3 rounded-xl border border-slate-300 bg-white px-4 py-3.5 text-left shadow-sm transition active:bg-slate-50">
                  {/* 점주는 결제번호보다 언제 결제됐는지를 먼저 본다: 날짜·시각을 크게, 결제번호는 아래에 작게 */}
                  <span className="min-w-0">
                    <span className="flex items-baseline gap-1.5">
                      <span className="text-[16px] font-semibold text-slate-900">{fmtDay(p.completedAt)}</span>
                      <span className="text-[15px] font-medium tabular-nums text-slate-700">{fmtTime(p.completedAt)}</span>
                    </span>
                    <span className="mt-1 flex items-center gap-1.5">
                      <span className="text-[12px] tabular-nums text-slate-500">{payNo(p.paymentId)}</span>
                      <span className={`badge ${canceled ? "badge-bad" : "badge-ok"}`}>{canceled ? "취소" : "완료"}</span>
                    </span>
                  </span>
                  <span className="shrink-0 text-right">
                    <span className={`block text-[17px] font-bold tabular-nums ${canceled ? "text-slate-400 line-through" : "text-brand-700"}`}>{won(p.amount)}</span>
                    <span className="mt-1 inline-flex items-center gap-1 rounded-full bg-brand-600 px-3 py-1 text-[12px] font-bold text-white">
                      영수증 보기
                      <span aria-hidden className="text-sm leading-none">›</span>
                    </span>
                  </span>
                </button>
              </li>
            );
          })}
        </ul>
      )}
      {data && data.payments.totalPages > 1 && (
        <div className="flex items-center justify-between pt-1">
          <button type="button" disabled={page === 0} onClick={() => setPage(page - 1)} className="btn btn-outline btn-sm !w-auto disabled:opacity-40">이전</button>
          <span className="note tabular-nums">{page + 1} / {data.payments.totalPages}</span>
          <button type="button" disabled={page + 1 >= data.payments.totalPages} onClick={() => setPage(page + 1)} className="btn btn-outline btn-sm !w-auto disabled:opacity-40">다음</button>
        </div>
      )}
    </>
  );
}
