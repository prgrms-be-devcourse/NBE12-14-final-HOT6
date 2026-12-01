"use client";

import { useLayoutEffect, useState, type KeyboardEvent } from "react";
import Field from "@/components/Field";
import { ApiError } from "@/lib/api";
import type { SignupAudience } from "@/lib/auth";
import { sendSignupCode, verifySignupCode } from "@/lib/userApi";

type Props = {
  audience: SignupAudience; // 이용자와 점주는 인증번호를 받는 API 가 다르다
  email: string;
  onChange: (email: string) => void;
  verified: boolean; // 지금 입력한 이메일의 인증을 마쳤는지
  onVerified: (email: string, token: string) => void;
  error?: string;
};

const messageOf = (e: unknown) => (e instanceof ApiError ? e.message : "요청하지 못했어요. 잠시 뒤 다시 시도해 주세요");

// 가입 1단계의 이메일 칸. 인증번호를 받아 확인해야 다음 단계로 갈 수 있다
export default function SignupEmailField({ audience, email, onChange, verified, onVerified, error }: Props) {
  const [sentTo, setSentTo] = useState("");
  const [code, setCode] = useState("");
  const [notice, setNotice] = useState("");
  const [failure, setFailure] = useState("");
  const [busy, setBusy] = useState(false);
  const target = email.trim().toLowerCase();
  const waiting = !verified && target !== "" && sentTo === target; // 이메일을 고치면 인증번호 칸이 사라진다

  // 화면을 벗어나면 입력하던 인증번호와 안내를 비운다. 화면 상태가 보존되므로 직접 지운다
  useLayoutEffect(() => () => {
    setCode("");
    setNotice("");
    setFailure("");
  }, []);

  async function request(action: () => Promise<void>) {
    setNotice("");
    setFailure("");
    setBusy(true);
    try {
      await action();
    } catch (e) {
      // 1분 안에 다시 요청한 것(AUTH-012)은 앞서 보낸 인증번호가 아직 유효하므로 입력 칸을 보여 준다
      if (e instanceof ApiError && e.code === "AUTH-012") setSentTo(target);
      setFailure(messageOf(e));
    } finally {
      setBusy(false);
    }
  }

  const send = () => {
    if (!/^\S+@\S+\.\S+$/.test(target)) return setFailure("이메일 형식을 확인해 주세요");
    return request(async () => {
      await sendSignupCode(audience, target);
      setSentTo(target);
      setCode("");
      setNotice("인증번호를 보냈어요. 메일함을 확인해 주세요.");
    });
  };

  const confirm = () =>
    request(async () => {
      const { emailToken } = await verifySignupCode(target, code);
      setSentTo("");
      onVerified(target, emailToken);
    });

  // 인증번호 칸에서 Enter 를 누르면 가입 단계를 넘기지 않고 인증번호를 확인한다
  const confirmOnEnter = (e: KeyboardEvent) => {
    if (e.key !== "Enter") return;
    e.preventDefault();
    if (!busy && code.length === 6) confirm();
  };

  return (
    <div className="space-y-2">
      <Field label="이메일" type="email" value={email} onChange={onChange} autoComplete="email" inputMode="email" error={error} />
      {verified ? (
        <p role="status" className="rounded-lg bg-brand-50 px-3 py-2 text-[13px] font-medium text-brand-700">이메일 인증을 마쳤어요</p>
      ) : waiting ? (
        <div className="space-y-2" onKeyDown={confirmOnEnter}>
          <Field label="인증번호 6자리" inputMode="numeric" autoComplete="one-time-code" value={code}
                 onChange={(v) => setCode(v.replace(/\D/g, "").slice(0, 6))} hint="5분 안에 입력해 주세요. 5번 틀리면 다시 받아야 해요" />
          <div className="flex gap-2">
            <button type="button" className="btn btn-primary btn-sm" disabled={busy || code.length !== 6} onClick={confirm}>인증번호 확인</button>
            <button type="button" className="btn btn-outline btn-sm" disabled={busy} onClick={send}>다시 받기</button>
          </div>
        </div>
      ) : (
        <button type="button" className="btn btn-outline btn-sm" disabled={busy} onClick={send}>
          {busy ? "보내는 중..." : "인증번호 받기"}
        </button>
      )}
      {notice && !verified && <p role="status" className="note">{notice}</p>}
      {failure && !verified && <p role="alert" className="text-[12px] font-medium text-red-600">{failure}</p>}
    </div>
  );
}
