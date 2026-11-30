"use client";

import { useRouter } from "next/navigation";
import { Fragment, useLayoutEffect, useState, type FormEvent } from "react";
import AlertDialog from "@/components/AlertDialog";
import Field from "@/components/Field";
import Header from "@/components/Header";
import { ApiError } from "@/lib/api";
import { canEnter, getSession, logout, type PinResetAudience } from "@/lib/auth";
import { resetPin, sendPinResetCode } from "@/lib/userApi";

type Props = {
  audience: PinResetAudience; // 이용자와 점주는 부르는 API 가 다르다
  lockedHref: string; // 잠금 안내 화면
  loginHref: string; // 다시 정한 뒤 갈 로그인 화면
};

export default function PinResetForm(props: Props) {
  // 화면 상태가 보존되므로(cacheComponents) 벗어날 때마다 새로 만든다: 비밀번호·인증번호·간편비밀번호가 남지 않게
  const [visit, setVisit] = useState(0);
  useLayoutEffect(() => () => setVisit((v) => v + 1), []);
  return <PinResetSteps key={visit} {...props} />;
}

const messageOf = (e: unknown) => (e instanceof ApiError ? e.message : "요청하지 못했어요. 잠시 뒤 다시 시도해 주세요");
const digits = (value: string) => value.replace(/\D/g, "").slice(0, 6);

// 1단계: 이메일·비밀번호로 본인 확인 → 2단계: 메일의 인증번호와 새 간편비밀번호(두 번) → 로그인 화면
function PinResetSteps({ audience, lockedHref, loginHref }: Props) {
  const router = useRouter();
  const [step, setStep] = useState<"identify" | "reset">("identify");
  const [email, setEmail] = useState("");
  const [password, setPassword] = useState("");
  const [code, setCode] = useState("");
  const [pin, setPin] = useState("");
  const [confirm, setConfirm] = useState("");
  const [notice, setNotice] = useState("");
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);
  const [done, setDone] = useState(false);

  async function sendCode() {
    setError("");
    setNotice("");
    setBusy(true);
    try {
      await sendPinResetCode(audience, { email, password });
      setCode("");
      setNotice("인증번호를 보냈어요. 메일함을 확인해 주세요.");
      setStep("reset");
    } catch (e) {
      // 1분 안에 다시 요청한 것(AUTH-012)은 앞서 보낸 인증번호가 아직 유효하므로 입력 단계로 간다
      if (e instanceof ApiError && e.code === "AUTH-012") setStep("reset");
      setError(messageOf(e));
    } finally {
      setBusy(false);
    }
  }

  async function submit(e: FormEvent) {
    e.preventDefault();
    if (step === "identify") return sendCode();
    setNotice("");
    if (pin !== confirm) return setError("새 간편비밀번호가 서로 달라요. 다시 입력해 주세요");
    setError("");
    setBusy(true);
    try {
      await resetPin(audience, { email, code, newPin: pin });
      // 서버가 이 계정의 로그인을 모두 끝냈으므로 이 브라우저에 남은 것도 지운다.
      // 다른 종류의 계정(예: 점주 비밀번호를 바꾸는데 이용자로 로그인한 상태)의 로그인은 건드리지 않는다
      const session = getSession();
      if (session && canEnter(session.role, audience)) logout();
      setDone(true);
    } catch (err) {
      setError(messageOf(err));
    } finally {
      setBusy(false);
    }
  }

  const ready = step === "identify" ? !!email && !!password : code.length === 6 && pin.length === 6 && confirm.length === 6;

  return (
    <>
      <Header title="간편비밀번호 다시 정하기" back={lockedHref} right={step === "identify" ? "1 / 2" : "2 / 2"} />
      <form className="space-y-3 px-5 pt-1" onSubmit={submit}>
        {/* key 로 단계를 구분해 입력칸을 새로 만든다. 그러지 않으면 이메일·비밀번호 칸이 인증번호·간편비밀번호 칸으로 재사용된다 */}
        {step === "identify" ? (
          <Fragment key="identify">
            <p className="note">가입한 이메일과 비밀번호를 확인한 뒤, 그 이메일로 인증번호를 보내 드려요.</p>
            <Field label="이메일" type="email" autoComplete="username" value={email} onChange={setEmail} />
            <Field label="비밀번호" type="password" autoComplete="current-password" value={password} onChange={setPassword} />
          </Fragment>
        ) : (
          <Fragment key="reset">
            <p className="note">메일로 받은 인증번호는 5분 동안 쓸 수 있어요. 5번 틀리면 다시 받아야 해요.</p>
            <Field label="인증번호 6자리" inputMode="numeric" autoComplete="one-time-code" value={code} onChange={(v) => setCode(digits(v))} />
            <Field label="새 간편비밀번호 6자리" type="password" inputMode="numeric" autoComplete="off" value={pin} onChange={(v) => setPin(digits(v))} noClipboard />
            <Field label="새 간편비밀번호 확인" type="password" inputMode="numeric" autoComplete="off" value={confirm} onChange={(v) => setConfirm(digits(v))} noClipboard />
          </Fragment>
        )}
        {notice && <p role="status" className="rounded-lg bg-brand-50 px-3 py-2 text-[13px] font-medium text-brand-700">{notice}</p>}
        {error && <p role="alert" className="rounded-lg bg-red-50 px-3 py-2 text-[13px] font-medium text-red-600">{error}</p>}
        <button type="submit" className="btn btn-primary" disabled={busy || !ready}>
          {busy ? "확인하는 중..." : step === "identify" ? "인증번호 받기" : "간편비밀번호 바꾸기"}
        </button>
        {step === "reset" && (
          <button type="button" className="btn btn-outline" disabled={busy} onClick={sendCode}>인증번호 다시 받기</button>
        )}
      </form>
      {done && (
        <AlertDialog
          title="간편비밀번호를 바꿨어요"
          message="잠금이 풀렸어요. 다시 로그인해 주세요."
          confirmLabel="로그인하러 가기"
          onConfirm={() => router.replace(loginHref)}
        />
      )}
    </>
  );
}
