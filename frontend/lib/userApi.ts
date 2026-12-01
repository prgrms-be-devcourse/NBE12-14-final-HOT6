import { api, ApiError } from "@/lib/api";
import { PIN_RESET_API, SIGNUP_CODE_API, SIGNUP_VERIFY_API, type PinResetAudience, type SignupAudience } from "@/lib/auth";

// 회원가입·내 정보·PIN·탈퇴. 모두 로그인한 회원(토큰) 기준이다 (가입·로그인 제외)
export type SignupRequest = { name: string; email: string; password: string; phone: string; pin: string; emailToken: string };
export type SignupResponse = { id: number; name: string; email: string; role: "USER" | "OWNER" | "ADMIN" };
export type MyInfo = { name: string; email: string; role: "USER" | "OWNER" | "ADMIN"; pinLocked: boolean; needsRelogin: boolean };

// 탈퇴: 미리보기로 환불 예정액을 확인하고, 그 금액·간편비밀번호·멱등키를 담아 실행한다 (그 사이 금액이 달라지면 409 AUTH-008)
export type WithdrawalPreview = { refundAmount: number; pendingCashbackCount: number; pendingCashbackAmount: number; cashbackBalance: number };
export type WithdrawalResult = { refundedAmount: number; canceledEarningCount: number; canceledEarningAmount: number; withdrawnAt: string };

export const signup = (body: SignupRequest) => api<SignupResponse>("/users/signup", { method: "POST", body });
export const signupOwner = (body: SignupRequest) => api<SignupResponse>("/owners/signup", { method: "POST", body });
// 가입 이메일 인증(로그인 없이 호출). 요청: 이미 쓰는 이메일 409(AUTH-001), 1분 안 재요청 409(AUTH-012), 발송 실패 503(AUTH-013).
// 확인: 틀리거나 만료면 400(AUTH-011). 받은 emailToken 을 가입 요청에 넣는다(없거나 만료면 400 AUTH-014)
export const sendSignupCode = (audience: SignupAudience, email: string) =>
  api<null>(SIGNUP_CODE_API[audience], { method: "POST", body: { email } });
export const verifySignupCode = (email: string, code: string) =>
  api<{ emailToken: string }>(SIGNUP_VERIFY_API, { method: "POST", body: { email, code } });
export const getMyInfo = () => api<MyInfo>("/users/me");

// 맞으면 200. 틀리면 400(AUTH-005, 메시지에 남은 횟수), 5번째로 틀리면 409(AUTH-006, 10분 뒤 자동 해제)
// stayHere: 탈퇴 화면처럼 401 이나 잠금이 와도 다른 화면으로 보내지 않고 직접 안내할 때 쓴다
export const verifyPin = (pin: string, stayHere = false) =>
  api<null>("/users/pin/verify", { method: "POST", body: { pin }, stay401: stayHere, stayLocked: stayHere });

// 이메일 인증으로 간편비밀번호 다시 정하기(로그인 없이 호출).
// 인증번호 요청: 이메일·비밀번호가 틀리면 401(AUTH-003), 1분 안 재요청 409(AUTH-012), 발송 실패 503(AUTH-013)
export const sendPinResetCode = (audience: PinResetAudience, body: { email: string; password: string }) =>
  api<null>(`${PIN_RESET_API[audience]}/code`, { method: "POST", body });
// 재설정: 인증번호가 틀리거나 만료면 400(AUTH-011). 성공하면 잠금이 풀리고 그 계정의 로그인이 모두 끝난다
export const resetPin = (audience: PinResetAudience, body: { email: string; code: string; newPin: string }) =>
  api<null>(PIN_RESET_API[audience], { method: "POST", body });

export const previewWithdrawal = () => api<WithdrawalPreview>("/users/withdraw", { method: "POST" });
// AUTH-004 는 탈퇴가 끝난 뒤에 보낸 요청, WAL-002 는 앞 요청이 처리되는 동안 다시 보낸 요청이다
export const isAlreadyWithdrawn = (e: unknown) => e instanceof ApiError && (e.code === "AUTH-004" || e.code === "WAL-002");
// 아래 둘은 탈퇴한 계정이라는 401 이나 간편비밀번호 잠금이 와도 다른 화면으로 보내지 않는다. 탈퇴 화면이 안내한다
export const checkWithdrawal = () => api<WithdrawalPreview>("/users/withdraw", { method: "POST", stay401: true, stayLocked: true });
export const settleWithdrawal = (expectedRefundAmount: number, idempotencyKey: string, pin: string) =>
  api<WithdrawalResult>("/users/withdraw/settle", { method: "POST", body: { expectedRefundAmount, pin }, idempotencyKey, stay401: true, stayLocked: true });
