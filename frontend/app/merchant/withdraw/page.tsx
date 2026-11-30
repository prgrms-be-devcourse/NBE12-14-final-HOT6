"use client";

import Link from "next/link";
import { useRouter } from "next/navigation";
import { useEffect, useLayoutEffect, useState } from "react";
import Header from "@/components/Header";
import OwnerPinGate from "@/components/OwnerPinGate";
import PinPad, { type PinResult } from "@/components/PinPad";
import WithdrawLockedDialog from "@/components/WithdrawLockedDialog";
import { ApiError } from "@/lib/api";
import { logout } from "@/lib/auth";
import { clearStoreInfo } from "@/lib/devContext";
import { getMyMerchant, withdrawOwner } from "@/lib/endpoints";

type State =
  | { kind: "loading" }
  | { kind: "error"; message: string }
  | { kind: "blocked"; message: string; closable: boolean } // 가맹점이 해지 완료가 아님. closable: 해지를 신청할 수 있음
  | { kind: "confirm" }
  | { kind: "pin" }
  | { kind: "done" };

const ACTIVE_MESSAGE = "가맹점 해지를 먼저 신청해 주세요. 해지 정산이 끝난 뒤 탈퇴할 수 있어요.";
const CLOSING_MESSAGE = "해지 정산이 끝난 뒤 탈퇴할 수 있어요.";

// 점주 탈퇴: 가맹점 상태 확인 → 안내 → 간편비밀번호 → 탈퇴. 가맹점이 없거나 해지 완료일 때만 된다(서버가 다시 확인한다)
function OwnerWithdraw() {
  const router = useRouter();
  const [state, setState] = useState<State>({ kind: "loading" });
  const [hasMerchant, setHasMerchant] = useState(true); // 돌아갈 화면을 정한다
  const [agreed, setAgreed] = useState(false);
  const [locked, setLocked] = useState(false);
  const done = state.kind === "done";

  // 화면에 들어올 때마다 가맹점 상태를 다시 읽는다 (cacheComponents 로 이전 화면 상태가 남아 있을 수 있다)
  useEffect(() => {
    if (done) return;
    let alive = true;
    getMyMerchant().then(
      (m) => {
        if (!alive) return;
        setHasMerchant(true);
        if (m.status === "CLOSED") setState((s) => (s.kind === "pin" ? s : { kind: "confirm" }));
        else setState({ kind: "blocked", message: m.status === "ACTIVE" ? ACTIVE_MESSAGE : CLOSING_MESSAGE, closable: m.status === "ACTIVE" });
      },
      (e: unknown) => {
        if (!alive) return;
        if (e instanceof ApiError && e.code === "MER-001") {
          setHasMerchant(false);
          setState((s) => (s.kind === "pin" ? s : { kind: "confirm" }));
        } else setState({ kind: "error", message: "가맹점 정보를 확인하지 못했어요. 잠시 뒤 다시 열어 주세요." });
      },
    );
    return () => { alive = false; };
  }, [done]);

  // 화면을 벗어나면 확인 표시와 잠금 안내를 되돌린다
  useLayoutEffect(() => () => { setAgreed(false); setLocked(false); setState((s) => (s.kind === "pin" ? { kind: "confirm" } : s)); }, []);

  const finish = (): PinResult => {
    clearStoreInfo();
    logout();
    setState({ kind: "done" });
    return { ok: false, message: "" };
  };

  const submit = async (pin: string): Promise<PinResult> => {
    try {
      await withdrawOwner(pin);
      return finish();
    } catch (e) {
      if (!(e instanceof ApiError) || e.status === 0 || e.status >= 500)
        return { ok: false, message: "응답을 받지 못했어요. 간편비밀번호를 다시 입력해 확인해 주세요" };
      // 탈퇴는 끝났는데 응답을 못 받아 다시 보낸 경우
      if (e.code === "AUTH-004") return finish();
      if (e.code === "AUTH-006") { setLocked(true); return { ok: false, message: "" }; }
      if (e.code === "AUTH-010") { setState({ kind: "blocked", message: e.message, closable: false }); return { ok: false, message: "" }; }
      if (e.status === 401) router.replace("/merchant/login"); // 로그인이 만료됨
      return { ok: false, message: e.message };
    }
  };

  const back = done ? undefined : hasMerchant ? "/merchant/edit" : "/merchant/register";
  return (
    <>
      <Header title="회원 탈퇴" back={back} />
      {state.kind === "loading" && <p className="note px-5 pt-16 text-center" role="status">가맹점 정보를 확인하는 중이에요…</p>}
      {state.kind === "error" && <p role="alert" className="mx-5 mt-6 rounded-lg bg-red-50 px-3 py-2 text-[13px] font-medium text-red-800">{state.message}</p>}
      {state.kind === "blocked" && (
        <div className="space-y-3 px-5 pt-6">
          <section className="card text-center">
            <div className="text-lg font-bold">아직 탈퇴할 수 없어요</div>
            <p className="note mt-2 break-keep">{state.message}</p>
          </section>
          {state.closable && <Link href="/merchant/closure" className="btn btn-primary">가맹점 해지하러 가기</Link>}
          <Link href="/merchant/edit" className="btn btn-outline">마이페이지로</Link>
        </div>
      )}
      {state.kind === "confirm" && (
        <div className="space-y-4 px-5 pt-5 pb-5">
          <div className="rounded-xl border border-red-300 bg-red-50 p-4">
            <div className="font-semibold text-red-800">! 점주 계정을 탈퇴해요</div>
            <p className="note mt-0.5">아래 내용을 확인해 주세요</p>
          </div>
          <ul className="card-gray note list-disc space-y-1 !pl-8">
            <li>가맹점의 정산·결제 내역과 계좌의 남은 금액은 다시 볼 수 없고 복구할 수 없어요.</li>
            <li>탈퇴 후 1개월 동안은 같은 이메일·전화번호로 다시 가입할 수 없어요.</li>
            <li>이름·이메일·전화번호는 분리해 5년 동안 보관해요.</li>
          </ul>
          <label className="flex items-center gap-2 text-[13px]"><input type="checkbox" className="h-4 w-4" checked={agreed} onChange={(e) => setAgreed(e.target.checked)} /> 위 내용을 확인했습니다</label>
          <button type="button" onClick={() => setState({ kind: "pin" })} disabled={!agreed} className="btn btn-danger disabled:opacity-40">간편비밀번호 확인 · 탈퇴하기</button>
          <Link href={hasMerchant ? "/merchant/edit" : "/merchant/register"} className="btn btn-outline">취소</Link>
        </div>
      )}
      {state.kind === "pin" && <div className="pt-4"><PinPad mode="enter" doneHref="/merchant/withdraw" onSubmit={submit} /></div>}
      {done && (
        <div className="space-y-4 px-5 pt-16 text-center">
          <h2 className="text-xl font-bold">탈퇴가 완료되었어요</h2>
          <Link href="/merchant/login" className="btn btn-primary">점주 로그인 화면으로</Link>
        </div>
      )}
      {locked && <WithdrawLockedDialog onConfirm={() => { setLocked(false); logout(); router.replace("/merchant/locked"); }} />}
    </>
  );
}

export default function MerchantWithdrawPage() {
  return (
    <OwnerPinGate>
      <OwnerWithdraw />
    </OwnerPinGate>
  );
}
