"use client";

import { useState } from "react";
import Pager from "@/components/Pager";
import { getAdminDailySettlements } from "@/lib/endpoints";
import { won } from "@/lib/format";
import { useLoad } from "@/lib/useLoad";
import { BTN_OUTLINE, BTN_PRIMARY, INPUT, STEP_BTN, openPicker, shiftDay, todayKst } from "./common";

const PAGE_SIZE = 20;

// 일 정산 내역: 날짜를 고르면 그날의 가맹점별 정산을 보여 준다. 날짜를 비우면 어제다. 보기만 한다.
// refresh 가 바뀌면(정산을 실행하면) 같은 조건으로 다시 조회한다
export default function DailyDetail({ refresh }: { refresh: number }) {
  const [draft, setDraft] = useState("");
  const [date, setDate] = useState("");
  const [page, setPage] = useState(0);
  const load = useLoad(() => getAdminDailySettlements(date || undefined, page, PAGE_SIZE), [date, page, refresh]);
  const data = load.data;

  const apply = (next: string) => {
    setDate(next);
    setPage(0);
    load.reload();
  };

  // 하루씩 앞뒤로 옮긴다. 기준은 입력한 날짜, 없으면 지금 보는 날짜다. 일 정산은 어제까지만 있다
  const today = todayKst();
  const base = draft || date || data?.date || "";
  const move = (days: number) => {
    const next = shiftDay(base, days);
    setDraft(next);
    apply(next);
  };

  return (
    <div className="space-y-5">
      <form
        className="card flex flex-wrap items-end gap-3 !p-5"
        aria-label="일 정산 조회 조건"
        onSubmit={(e) => {
          e.preventDefault();
          apply(draft);
        }}
      >
        <div>
          <span className="label">정산일</span>
          <div className="flex items-center gap-2">
            <button type="button" aria-label="전날" disabled={!base} onClick={() => move(-1)} className={STEP_BTN}>‹</button>
            <input type="date" className={INPUT} value={draft} max={shiftDay(today, -1)} onChange={(e) => setDraft(e.target.value)} onClick={openPicker} aria-label="정산일" />
            <button type="button" aria-label="다음날" disabled={!base || shiftDay(base, 1) >= today} onClick={() => move(1)} className={STEP_BTN}>›</button>
          </div>
        </div>
        <button type="submit" className={BTN_PRIMARY}>조회</button>
        <button type="button" onClick={() => { setDraft(""); apply(""); }} className={BTN_OUTLINE}>초기화</button>
      </form>

      {data && (
        <dl className="grid grid-cols-2 gap-3 sm:grid-cols-5">
          {[
            { l: "가맹점", v: `${data.summary.merchantCount.toLocaleString("ko-KR")}곳` },
            { l: "결제", v: won(data.summary.paymentTotal) },
            { l: "취소", v: won(data.summary.cancelTotal) },
            { l: "순매출", v: won(data.summary.netSales), bad: data.summary.netSales < 0 },
            { l: "확정 정산액", v: won(data.summary.confirmedAmount) },
          ].map(({ l, v, bad }) => (
            <div key={l} className="card-gray !p-3.5 text-center">
              <dt className="note">{l}</dt>
              <dd className={`mt-0.5 text-lg font-bold tabular-nums ${bad ? "text-red-600" : ""}`}>{v}</dd>
            </div>
          ))}
        </dl>
      )}

      <section className="card overflow-x-auto !p-5">
        <h2 className="mb-2 text-lg font-bold">
          {data ? `${data.date} 일 정산 내역` : "일 정산 내역"}
          {data && <span className="note ml-2">{data.items.totalElements.toLocaleString("ko-KR")}곳</span>}
        </h2>
        {load.error && <p role="alert" className="rounded-lg bg-red-50 px-3 py-2 text-[13px] font-medium text-red-600">{load.error}</p>}
        {load.loading && <p role="status" className="note">일 정산 내역을 불러오는 중…</p>}
        {!load.loading && data && data.items.content.length === 0 && <p className="note">이 날짜의 일 정산이 없어요.</p>}
        {!load.loading && data && data.items.content.length > 0 && (
          <table className="table whitespace-nowrap">
            <thead>
              <tr>
                <th>가맹점</th>
                <th className="text-right">결제</th>
                <th className="text-right">취소</th>
                <th className="text-right">순매출</th>
                <th className="text-right">전일 이월</th>
                <th className="text-right">확정 정산액</th>
                <th className="text-right">다음 날 이월</th>
              </tr>
            </thead>
            <tbody>
              {data.items.content.map((d) => (
                <tr key={d.merchantId}>
                  <td className="font-medium">{d.merchantName}<span className="note ml-1.5 tabular-nums">#{d.merchantId}</span></td>
                  <td className="text-right tabular-nums">{won(d.paymentTotal)}</td>
                  <td className="text-right tabular-nums">{won(d.cancelTotal)}</td>
                  <td className={`text-right tabular-nums ${d.netSales < 0 ? "text-red-600" : ""}`}>{won(d.netSales)}</td>
                  <td className="text-right tabular-nums">{won(d.carryIn)}</td>
                  <td className="text-right font-bold tabular-nums">{won(d.confirmedAmount)}</td>
                  <td className={`text-right tabular-nums ${d.carryOut < 0 ? "text-red-600" : ""}`}>{won(d.carryOut)}</td>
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
