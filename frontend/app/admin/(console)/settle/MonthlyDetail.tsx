"use client";

import { useState } from "react";
import Pager from "@/components/Pager";
import { getAdminMonthlySettlements } from "@/lib/endpoints";
import { won } from "@/lib/format";
import { useLoad } from "@/lib/useLoad";
import { BTN_OUTLINE, BTN_PRIMARY, INPUT, STEP_BTN, fmtTime, openPicker, shiftMonth, thisMonthKst } from "./common";

const PAGE_SIZE = 20;

// 월 정산 내역: 달을 고르면 그달의 가맹점별 월 정산과 지급 상태를 보여 준다. 달을 비우면 지난달이다. 보기만 한다.
// refresh 가 바뀌면(정산을 실행하면) 같은 조건으로 다시 조회한다
export default function MonthlyDetail({ refresh }: { refresh: number }) {
  const [draft, setDraft] = useState("");
  const [month, setMonth] = useState("");
  const [page, setPage] = useState(0);
  const load = useLoad(() => getAdminMonthlySettlements(month || undefined, page, PAGE_SIZE), [month, page, refresh]);
  const data = load.data;

  const apply = (next: string) => {
    setMonth(next);
    setPage(0);
    load.reload();
  };

  // 한 달씩 앞뒤로 옮긴다. 기준은 입력한 달, 없으면 지금 보는 달이다. 월 정산은 지난달까지만 있다
  const thisMonth = thisMonthKst();
  const base = draft || month || data?.month || "";
  const move = (months: number) => {
    const next = shiftMonth(base, months);
    setDraft(next);
    apply(next);
  };

  return (
    <div className="space-y-5">
      <form
        className="card flex flex-wrap items-end gap-3 !p-5"
        aria-label="월 정산 조회 조건"
        onSubmit={(e) => {
          e.preventDefault();
          apply(draft);
        }}
      >
        <div>
          <span className="label">정산월</span>
          <div className="flex items-center gap-2">
            <button type="button" aria-label="전월" disabled={!base} onClick={() => move(-1)} className={STEP_BTN}>‹</button>
            <input type="month" className={INPUT} value={draft} max={shiftMonth(thisMonth, -1)} onChange={(e) => setDraft(e.target.value)} onClick={openPicker} aria-label="정산월" />
            <button type="button" aria-label="다음월" disabled={!base || shiftMonth(base, 1) >= thisMonth} onClick={() => move(1)} className={STEP_BTN}>›</button>
          </div>
        </div>
        <button type="submit" className={BTN_PRIMARY}>조회</button>
        <button type="button" onClick={() => { setDraft(""); apply(""); }} className={BTN_OUTLINE}>초기화</button>
      </form>

      {data && (
        <dl className="grid grid-cols-2 gap-3 sm:grid-cols-4">
          {[
            { l: "지급 완료", v: `${data.summary.paidCount.toLocaleString("ko-KR")}건 · ${won(data.summary.paidAmount)}` },
            { l: "지급 대기", v: `${data.summary.pendingCount.toLocaleString("ko-KR")}건 · ${won(data.summary.pendingAmount)}`, warn: data.summary.pendingCount > 0 },
          ].map(({ l, v, warn }) => (
            <div key={l} className="card-gray col-span-2 !p-3.5 text-center">
              <dt className="note">{l}</dt>
              <dd className={`mt-0.5 text-lg font-bold tabular-nums ${warn ? "text-amber-700" : ""}`}>{v}</dd>
            </div>
          ))}
        </dl>
      )}

      <section className="card overflow-x-auto !p-5">
        <h2 className="mb-2 text-lg font-bold">
          {data ? `${data.month} 월 정산 내역` : "월 정산 내역"}
          {data && <span className="note ml-2">{data.items.totalElements.toLocaleString("ko-KR")}곳</span>}
        </h2>
        {load.error && <p role="alert" className="rounded-lg bg-red-50 px-3 py-2 text-[13px] font-medium text-red-600">{load.error}</p>}
        {load.loading && <p role="status" className="note">월 정산 내역을 불러오는 중…</p>}
        {!load.loading && data && data.items.content.length === 0 && <p className="note">이 달의 월 정산이 없어요.</p>}
        {!load.loading && data && data.items.content.length > 0 && (
          <table className="table whitespace-nowrap">
            <thead>
              <tr>
                <th>가맹점</th>
                <th className="text-right">지급액</th>
                <th>상태</th>
                <th>지급 시각</th>
              </tr>
            </thead>
            <tbody>
              {data.items.content.map((m) => (
                <tr key={m.merchantId}>
                  <td className="font-medium">{m.merchantName}<span className="note ml-1.5 tabular-nums">#{m.merchantId}</span></td>
                  <td className="text-right font-bold tabular-nums">{won(m.payoutAmount)}</td>
                  <td><span className={`badge ${m.status === "PAID" ? "badge-ok" : "badge-warn"}`}>{m.status === "PAID" ? "지급 완료" : "지급 대기"}</span></td>
                  <td className="tabular-nums">{m.paidAt ? fmtTime(m.paidAt) : "-"}</td>
                </tr>
              ))}
            </tbody>
          </table>
        )}
        {data && <Pager page={page} totalPages={data.items.totalPages} onChange={setPage} />}
      </section>
    </div>
  );
}
