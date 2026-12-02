"use client";

import { useEffect, useId, useState } from "react";

type Props = {
  label: string;
  message: string;
  doneLabel?: string;
  disabled?: boolean;
  onConfirm?: () => void | Promise<void>;
  className?: string;
};

// 되돌리기 어려운 동작은 화면 가운데 확인 창에서 한 번 더 확인한 뒤 실행한다. 실패하면 창 안에 이유를 보여 준다
export default function ConfirmButton({ label, message, doneLabel, disabled = false, onConfirm, className = "btn btn-danger btn-sm !w-auto" }: Props) {
  const [step, setStep] = useState<"idle" | "ask" | "done">("idle");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const id = useId();

  const close = () => { setStep("idle"); setError(""); };
  const confirm = async () => {
    setBusy(true);
    setError("");
    try {
      await onConfirm?.();
      setStep("done");
    } catch (e) {
      setError(e instanceof Error ? e.message : "처리하지 못했어요");
    } finally {
      setBusy(false);
    }
  };

  // Esc 는 확인 창만 닫는다. 뒤에 다른 창이 있어도 함께 닫히지 않게 먼저 받는다
  useEffect(() => {
    if (step !== "ask") return;
    const onKey = (e: KeyboardEvent) => {
      if (e.key !== "Escape") return;
      e.stopPropagation();
      if (!busy) { setStep("idle"); setError(""); }
    };
    window.addEventListener("keydown", onKey, true);
    return () => window.removeEventListener("keydown", onKey, true);
  }, [step, busy]);

  if (step === "done" && doneLabel) return <span className="badge badge-bad !px-3 !py-1.5 !text-xs">{doneLabel}</span>;
  return (
    <>
      <button type="button" disabled={disabled} onClick={() => setStep("ask")} className={`${className} disabled:opacity-40`}>{label}</button>
      {step === "ask" && (
        // 뒤에 있는 창의 바깥 누름으로 전달되지 않게 막는다
        <div className="fixed inset-0 z-[70] flex items-center justify-center bg-black/45 px-5" onClick={(e) => e.stopPropagation()}>
          <div role="alertdialog" aria-modal="true" aria-labelledby={`${id}-title`} aria-describedby={`${id}-message`} className="w-full max-w-[380px] rounded-2xl bg-white p-5 text-center text-slate-800">
            <h2 id={`${id}-title`} className="text-lg font-bold">{label}</h2>
            <p id={`${id}-message`} className="mt-2 break-keep text-[14px] font-normal leading-relaxed text-slate-700">{message}</p>
            {error && <p role="alert" className="mt-3 rounded-lg bg-red-50 px-3 py-2 text-[13px] font-medium text-red-600">{error}</p>}
            <div className="mt-4 flex gap-2.5">
              <button type="button" autoFocus disabled={busy} onClick={close} className="btn btn-outline disabled:opacity-40">취소</button>
              <button type="button" disabled={busy} onClick={confirm} className="btn btn-primary disabled:opacity-40">{busy ? "처리 중…" : "확인"}</button>
            </div>
          </div>
        </div>
      )}
    </>
  );
}
