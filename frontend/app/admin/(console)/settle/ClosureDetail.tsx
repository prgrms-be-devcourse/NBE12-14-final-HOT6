"use client";

import { useState } from "react";
import Pager from "@/components/Pager";
import { getAdminClosures } from "@/lib/endpoints";
import { won } from "@/lib/format";
import { useLoad } from "@/lib/useLoad";
import { fmtTime } from "./common";

const PAGE_SIZE = 20;

// 해지 정산 내역: 해지를 신청한 가맹점을 최근 신청 순으로 보여 준다. 보기만 한다.
// refresh 가 바뀌면(정산을 실행하면) 같은 조건으로 다시 조회한다
export default function ClosureDetail({ refresh }: { refresh: number }) {
  const [page, setPage] = useState(0);
  const load = useLoad(() => getAdminClosures(page, PAGE_SIZE), [page, refresh]);
  const data = load.data;

  return (
    <section className="card overflow-x-auto !p-5">
      <h2 className="mb-2 text-lg font-bold">
        해지 정산 내역
        {data && <span className="note ml-2">{data.totalElements.toLocaleString("ko-KR")}곳</span>}
      </h2>
      {load.error && <p role="alert" className="rounded-lg bg-red-50 px-3 py-2 text-[13px] font-medium text-red-600">{load.error}</p>}
      {load.loading && <p role="status" className="note">해지 정산 내역을 불러오는 중…</p>}
      {!load.loading && data && data.content.length === 0 && <p className="note">해지를 신청한 가맹점이 없어요.</p>}
      {!load.loading && data && data.content.length > 0 && (
        <table className="table whitespace-nowrap">
          <thead>
            <tr>
              <th>가맹점</th>
              <th>상태</th>
              <th>신청 시각</th>
              <th>완료 시각</th>
              <th className="text-right">해지 차감액</th>
              <th className="text-right">지급 완료</th>
              <th className="text-right">지급 대기</th>
            </tr>
          </thead>
          <tbody>
            {data.content.map((c) => (
              <tr key={c.merchantId}>
                <td className="font-medium">{c.merchantName}<span className="note ml-1.5 tabular-nums">#{c.merchantId}</span></td>
                <td><span className={`badge ${c.status === "CLOSED" ? "badge-ok" : "badge-warn"}`}>{c.status === "CLOSED" ? "해지 완료" : "해지 진행 중"}</span></td>
                <td className="tabular-nums">{fmtTime(c.requestedAt)}</td>
                <td className="tabular-nums">{c.closedAt ? fmtTime(c.closedAt) : "-"}</td>
                <td className="text-right tabular-nums">{won(c.deductionTotal)}</td>
                <td className="text-right font-bold tabular-nums">{won(c.paidPayoutTotal)}</td>
                <td className={`text-right tabular-nums ${c.pendingPayoutTotal > 0 ? "text-amber-700" : ""}`}>{won(c.pendingPayoutTotal)}</td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
      {data && <Pager page={page} totalPages={data.totalPages} onChange={setPage} />}
    </section>
  );
}
