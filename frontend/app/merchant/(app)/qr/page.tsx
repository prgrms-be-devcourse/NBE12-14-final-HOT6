"use client";

import Link from "next/link";
import { useCallback, useEffect, useState } from "react";
import Countdown from "@/components/Countdown";
import Header from "@/components/Header";
import MerchantClosedNotice from "@/components/MerchantClosedNotice";
import { ApiError } from "@/lib/api";
import { saveCtx } from "@/lib/devContext";
import { createDynamicQr, getMyMerchant, getQrLimit, getQrStatus, secondsUntil } from "@/lib/endpoints";
import { won } from "@/lib/format";
import { useLoad } from "@/lib/useLoad";
import type { QrCreateResponse, QrStatus } from "@/lib/types";

const STATUS_LABEL: Record<QrStatus, string> = { WAITING: "대기중", USED: "결제완료", EXPIRED: "만료" };
const POLL_MS = 2000;

export default function MerchantQrPage() {
  const [amount, setAmount] = useState(0);
  const [qr, setQr] = useState<QrCreateResponse | null>(null);
  const [status, setStatus] = useState<QrStatus | null>(null);
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);
  const [copied, setCopied] = useState(false);

  useEffect(() => {
    if (!qr || status !== "WAITING") return;
    const id = setInterval(() => {
      getQrStatus(qr.token).then((r) => setStatus(r.status)).catch(() => {});
    }, POLL_MS);
    return () => clearInterval(id);
  }, [qr, status]);

  const expire = useCallback(() => setStatus((s) => (s === "WAITING" ? "EXPIRED" : s)), []);

  // 한도는 서버가 정한다. 한도를 넘는 금액은 입력되지 않게 한도에서 멈춘다. 아직 못 불러왔으면 막지 않고, 넘기면 서버가 거절한다
  const maxAmount = useLoad(() => getQrLimit(), []).data?.maxAmount;
  const capped = (v: number) => (maxAmount != null ? Math.min(maxAmount, v) : v);
  const value = capped(amount); // 한도를 불러오기 전에 넣은 금액도 한도까지만 쓴다

  const create = async () => {
    setError("");
    setBusy(true);
    setCopied(false);
    try {
      const res = await createDynamicQr(value);
      setQr(res);
      setStatus("WAITING");
      saveCtx({ merchantQrToken: res.token });
    } catch (e) {
      setError(e instanceof ApiError ? e.message : "QR을 만들지 못했어요");
    } finally {
      setBusy(false);
    }
  };

  const copy = async () => {
    if (!qr) return;
    try {
      await navigator.clipboard.writeText(qr.token);
      setCopied(true);
    } catch {
      setCopied(false);
    }
  };

  // 해지를 신청했거나 해지된 가맹점은 QR을 만들 수 없다. 상태를 못 읽었으면 폼을 그대로 두고 서버가 거절하게 한다
  const merchantStatus = useLoad(() => getMyMerchant(), []).data?.status;
  if (merchantStatus && merchantStatus !== "ACTIVE") {
    return (
      <>
        <Header title="QR 생성" />
        <div className="px-5 pb-5"><MerchantClosedNotice status={merchantStatus} /></div>
      </>
    );
  }

  return (
    <>
      <Header title="QR 생성" />
      <div className="space-y-4 px-5 pb-5">
        <div>
          <label htmlFor="amt" className="label">결제 금액</label>
          <div className="flex items-center gap-2">
            <input id="amt" inputMode="numeric" className="field text-right text-lg font-medium" value={value.toLocaleString("ko-KR")} onChange={(e) => setAmount(capped(Number(e.target.value.replace(/\D/g, "")) || 0))} />
            <span>원</span>
          </div>
          {maxAmount != null && <p className="note mt-1">한 번에 최대 {won(maxAmount)}까지 만들 수 있어요</p>}
        </div>
        <div className="-mt-2 flex flex-wrap gap-2">
          {[1000, 5000, 10000].map((v) => <button key={v} type="button" onClick={() => setAmount((a) => capped(capped(a) + v))} className="chip">+{v.toLocaleString("ko-KR")}</button>)}
          <button type="button" onClick={() => setAmount(0)} className="chip">지우기</button>
        </div>
        {error && <p role="alert" className="rounded-lg bg-red-50 px-3 py-2 text-[13px] font-medium text-red-700">{error}</p>}
        <button type="button" onClick={create} disabled={busy || value === 0} className="btn btn-primary disabled:opacity-40">{busy ? "만드는 중…" : "QR 생성"}</button>

        {qr && status && (
          <section className="card text-center">
            <div className={`mx-auto grid h-44 w-44 grid-cols-7 gap-0.5 rounded-lg border-2 border-brand-600 p-2 ${status === "WAITING" ? "" : "opacity-30"}`} aria-label="결제 QR">
              {Array.from({ length: 49 }, (_, i) => <span key={i} className={((i * 7 + (i >> 2)) % 3 === 0) ? "bg-slate-800" : "bg-slate-100"} />)}
            </div>
            <p className="mt-2 text-[12px] text-slate-500">위 그림은 예시예요. 스캔되지 않으니 손님에게 아래 결제 코드를 알려 주세요.</p>
            <p className="mt-3 text-lg font-extrabold tabular-nums">{won(qr.amount)}</p>
            <div className={`mt-3 rounded-xl border px-3 py-3 ${status === "WAITING" ? "border-amber-200 bg-amber-50" : "border-slate-200 bg-slate-50"}`}>
              <div className="text-[13px] font-semibold text-slate-700">QR 유효시간</div>
              <div className="text-3xl font-extrabold tabular-nums" role="timer">
                {status === "WAITING"
                  ? <Countdown key={qr.token} seconds={secondsUntil(qr.expiresAt)} onExpire={expire} className="text-slate-900" warnBelow={30} warnClassName="!text-red-600" />
                  : <span className="text-slate-400">00:00</span>}
              </div>
              <p className="mt-1 text-[12px] text-slate-600">만든 뒤 3분 동안만 결제할 수 있어요. 지나면 새 QR을 만들어 주세요.</p>
            </div>
            <div className="mt-3 rounded-lg bg-slate-50 px-3 py-2.5 text-left">
              <div className="text-[13px] font-semibold text-slate-700">결제 코드 <span className="font-normal text-slate-500">· 손님 앱의 QR 결제 화면에 입력해요</span></div>
              <div className="mt-1.5 break-all font-mono text-sm text-slate-800 select-all" data-testid="qr-token">{qr.token}</div>
              <button type="button" onClick={copy} className="btn btn-outline btn-sm mt-2">{copied ? "복사됨" : "코드 복사"}</button>
            </div>
          </section>
        )}

        <div>
          <span className="label">QR 상태</span>
          <div className="flex gap-2" role="status" aria-live="polite">
            {(Object.keys(STATUS_LABEL) as QrStatus[]).map((s) => (
              <span key={s} className={`chip flex-1 text-center ${status === s ? "chip-on" : ""}`}>{STATUS_LABEL[s]}</span>
            ))}
          </div>
        </div>

        {status === "USED" && qr && (
          <section className="rounded-xl bg-emerald-600 p-4 text-center text-white">
            <div className="text-sm font-medium text-white/85">QR 결제 완료</div>
            <div className="text-2xl font-extrabold tabular-nums">{won(qr.amount)}</div>
            <Link href="/merchant/payments" className="mt-3 inline-block text-sm font-bold underline underline-offset-2">결제 내역 보기</Link>
          </section>
        )}
        {status === "EXPIRED" && <p className="note text-center">QR 유효시간이 지났어요. 새 QR을 만들어 주세요.</p>}
      </div>
    </>
  );
}
