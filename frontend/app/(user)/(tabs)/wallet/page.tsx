"use client";

import Link from "next/link";
import { useSearchParams } from "next/navigation";
import { Suspense, useState } from "react";
import Amount from "@/components/Amount";
import Header from "@/components/Header";
import HomeNoticePopup from "@/components/HomeNoticePopup";
import { HelpButton, HelpTip } from "@/components/Help";
import { ICONS } from "@/components/icons";
import LimitUsageBar, { limitTone, usedPctOf } from "@/components/LimitUsageBar";
import PromoBanner from "@/components/PromoBanner";
import { getCashbackSummary, getMonthlyLimit } from "@/lib/cashbackApi";
import { getMyWallet } from "@/lib/endpoints";
import { won } from "@/lib/format";
import { useLoad } from "@/lib/useLoad";

// 충전·환불을 마치고 돌아오면 ?charged=금액 / ?refunded=금액 으로 완료 안내를 띄운다
function doneBanner(params: URLSearchParams) {
  const charged = Number(params.get("charged"));
  const refunded = Number(params.get("refunded"));
  if (Number.isInteger(charged) && charged > 0) return `${won(charged)} 충전이 완료되었습니다`;
  if (Number.isInteger(refunded) && refunded > 0) return `${won(refunded)} 환불이 완료되었습니다`;
  return null;
}

// 캐시백 카드 아래쪽(연한 초록 바탕) 안에서 쓰는 안내창: 흰 배경에 초록 점선
const CARD_TIP = "!border-emerald-500 !bg-white";

// 카드 오른쪽 위의 "내역 >" 링크: 그 잔액의 내역 화면으로 간다
function HistoryLink({ href, children }: { href: string; children: React.ReactNode }) {
  return (
    <Link href={href} className="-mr-1.5 flex items-center gap-0.5 rounded-full px-1.5 py-1 text-[13px] font-medium text-slate-500 hover:bg-slate-100 hover:text-slate-700">
      {children}
      {ICONS.chevronRight}
    </Link>
  );
}

function WalletBody() {
  const banner = doneBanner(useSearchParams());
  const wallet = useLoad(getMyWallet, []);
  const summary = useLoad(getCashbackSummary, []);
  const limit = useLoad(getMonthlyLimit, []);
  const [help, setHelp] = useState(false); // 적립 예정 안내
  const [limitHelp, setLimitHelp] = useState(false); // 월 적립 한도 안내
  const w = wallet.data;
  // 월 적립 한도 막대와 남은 한도의 색은 결제창과 같은 기준으로 바꾼다
  const usedPct = limit.data ? usedPctOf(limit.data.usedAmount, limit.data.limit) : 0;
  const usedTone = limitTone(usedPct);

  return (
    <div className="px-5 pb-6">
      <PromoBanner />
      {banner && <p role="status" className="mb-3 rounded-xl bg-brand-600 py-2.5 text-center text-[13px] font-semibold text-white">{banner}</p>}
      {wallet.error && <p role="alert" className="mb-3 rounded-xl bg-red-50 px-3 py-2 text-[13px] font-medium text-red-600">{wallet.error}</p>}

      {/* 데브머니: 영수증 한 장 */}
      <div className="receipt-shadow">
        <section className="receipt" aria-label="데브머니">
          <div className="flex items-center justify-between">
            <span className="text-[13px] font-medium text-slate-500">데브머니 잔액</span>
            <HistoryLink href="/wallet/history">이용내역</HistoryLink>
          </div>
          <div className="mt-0.5">
            {w ? <Amount value={w.devMoney} size="xl" className="!font-semibold text-slate-900" /> : <span className="note">불러오는 중…</span>}
          </div>
          {w && (
            <div className="mt-3 border-y border-dashed border-slate-300 py-2">
              <p className="receipt-line">
                <span>이번 달 충전</span>
                <b>
                  {w.chargedThisMonth.toLocaleString("ko-KR")} / {won(w.monthlyChargeLimit)}
                </b>
              </p>
              <p className="receipt-line">
                <span>남은 충전 한도</span>
                <b>{won(Math.max(0, w.monthlyChargeLimit - w.chargedThisMonth))}</b>
              </p>
            </div>
          )}
          <div className="mt-4 grid grid-cols-2 gap-2.5">
            <Link href="/wallet/charge" className="btn btn-brand !rounded-xl !py-2.5 !font-semibold">충전</Link>
            <Link href="/wallet/refund" className="btn btn-outline !rounded-xl !py-2.5 !font-semibold">환불</Link>
          </div>
        </section>
      </div>

      {/* 캐시백: 위는 잔액, 아래는 이번 달 적립 */}
      <section className="mt-3 overflow-hidden rounded-2xl border border-emerald-100 bg-white" aria-label="캐시백">
        <div className="px-5 pb-3 pt-4">
          <div className="flex items-center justify-between">
            <span className="text-[13px] font-medium text-emerald-800">캐시백 잔액</span>
            <HistoryLink href="/cashback">캐시백 내역</HistoryLink>
          </div>
          <div className="mt-0.5">
            {w ? (
              <Amount value={w.cashbackBalance} kind={w.cashbackBalance < 0 ? "out" : "cashbackDeep"} size="xl" className="!font-semibold" />
            ) : (
              <span className="note">불러오는 중…</span>
            )}
          </div>
          {w && w.cashbackBalance < 0 && (
            <p className="note mt-1">캐시백 잔액이 음수예요. 다음 적립분으로 먼저 채워지고, 그동안은 캐시백을 쓸 수 없어요.</p>
          )}
          <div className="mt-2 flex items-center justify-between">
            <span className="flex items-center gap-1.5">
              <span className="text-[14px] leading-[18px] text-slate-500">적립 예정</span>
              <HelpButton open={help} onClick={() => setHelp((v) => !v)} controls="pending-help" label="적립 예정 안내 보기" />
            </span>
            {summary.data ? <Amount value={summary.data.pendingAmount} kind="wait" size="md" className="!font-semibold" /> : <span className="note">…</span>}
          </div>
          <HelpTip id="pending-help" open={help} className={`mt-2 ${CARD_TIP}`}>적립 예정은 지급되기 전까지 쓸 수 없어요</HelpTip>
        </div>

        <div className="border-t border-emerald-100 bg-emerald-50/70 px-5 pb-4 pt-3.5">
          <div className="flex items-baseline justify-between">
            <span className="text-[14px] font-semibold text-slate-800">이번 달 캐시백 적립</span>
            <span className="text-[13px] tabular-nums text-slate-600">
              {limit.data ? `${limit.data.usedAmount.toLocaleString("ko-KR")} / ${won(limit.data.limit)}` : "…"}
            </span>
          </div>
          {limit.data && (
            <>
              <div className="mt-2.5">
                <LimitUsageBar usedPct={usedPct} track="bg-white" />
              </div>
              <div className="mt-3 flex items-center justify-between">
                <span className="flex items-center gap-1.5">
                  <span className="text-[14px] leading-[18px] text-emerald-800">월 적립 한도 잔여</span>
                  <HelpButton open={limitHelp} onClick={() => setLimitHelp((v) => !v)} controls="limit-help" label="월 적립 한도 안내 보기" />
                </span>
                <span className={`text-[17px] font-semibold tabular-nums ${usedTone.text}`}>{won(limit.data.remaining)}</span>
              </div>
              <HelpTip id="limit-help" open={limitHelp} className={`mt-2 ${CARD_TIP}`}>
                캐시백은 한도에 맞춰 적립
                <br />
                (한도 : 3,000원 여유, 적립 예정 캐시백 : 5,000원 → 3,000원만 적립)
              </HelpTip>
              <p className="note mt-1.5">월 적립 한도 {won(limit.data.limit)} 중 {won(limit.data.usedAmount)} 적립 (적립 예정 포함)</p>
            </>
          )}
          {limit.error && <p role="alert" className="mt-2 text-[13px] text-red-600">{limit.error}</p>}
        </div>
      </section>
    </div>
  );
}

export default function WalletPage() {
  return (
    <div className="flex flex-1 flex-col bg-slate-50">
      <Header title="내 지갑" />
      <Suspense fallback={null}>
        <WalletBody />
      </Suspense>
      <HomeNoticePopup />
    </div>
  );
}
