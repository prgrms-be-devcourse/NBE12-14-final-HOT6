"use client";

import Link from "next/link";
import GuideLink from "@/components/GuideLink";
import Header from "@/components/Header";
import LogoutLink from "@/components/LogoutLink";
import { ymd } from "@/lib/dates";
import { getMerchantPayments, getMyAccount, getMyMerchant } from "@/lib/endpoints";
import { won } from "@/lib/format";
import { useLoad } from "@/lib/useLoad";

// 결제 내역과 정산은 하단 메뉴에서 보므로 여기에 두지 않는다(같은 내용을 두 곳에서 보여 주지 않는다)
const MENUS = [
  { href: "/merchant/my/edit", label: "가맹점 정보 수정", danger: false },
  { href: "/merchant/closure", label: "가맹점 해지", danger: true },
];

// 점주의 마이페이지. 가맹점 소개와 요약, 메뉴만 모아 두고 정보 수정은 따로 연 화면에서 한다
export default function MerchantMyPage() {
  const today = ymd(new Date());
  const merchant = useLoad(getMyMerchant, []);
  const account = useLoad(getMyAccount, []);
  const sales = useLoad(() => getMerchantPayments(today, today, 0, 1), [today]);
  const m = merchant.data;

  return (
    <>
      <Header title="마이페이지" right={<GuideLink href="/guide/merchant-guide.pdf" />} />
      <div className="space-y-3 px-5 pb-4">
        {merchant.error && <p role="alert" className="rounded-lg bg-red-50 px-3 py-2 text-[13px] font-medium text-red-600">{merchant.error}</p>}
        <section className="card">
          <div className="font-medium">{m?.name ?? "…"}</div>
          <div className="note">{m?.address ?? ""}</div>
          {m && <span className={`badge mt-1.5 ${m.cashbackEligible ? "badge-ok" : "badge-warn"}`}>{m.cashbackEligible ? "적립 가능 가맹점" : "적립 제외 가맹점"}</span>}
        </section>
        <section className="grid grid-cols-2 gap-2">
          <div className="card-gray !p-3"><div className="note">계좌 잔액</div><div className="mt-0.5 font-bold text-slate-900">{account.data ? won(account.data.balance) : "…"}</div></div>
          <div className="card-gray !p-3"><div className="note">오늘 순매출</div><div className="mt-0.5 font-bold text-emerald-600">{sales.data ? won(sales.data.netSales) : "…"}</div></div>
        </section>
        <ul className="card !p-0">
          {MENUS.map((item, i) => (
            <li key={item.label} className={i ? "border-t border-zinc-200" : ""}>
              <Link href={item.href} className={`flex items-center justify-between px-4 py-3.5 text-[15px] ${item.danger ? "text-red-600" : ""}`}>
                {item.label}<span aria-hidden className="text-zinc-400">›</span>
              </Link>
            </li>
          ))}
        </ul>
        <div className="flex gap-2.5 pt-1">
          <LogoutLink href="/merchant/login" className="btn btn-outline">로그아웃</LogoutLink>
          <Link href="/merchant/withdraw" className="btn btn-danger">회원 탈퇴</Link>
        </div>
      </div>
    </>
  );
}
