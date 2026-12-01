// 로그인 세션. 액세스 토큰과 만료 시각, 역할을 브라우저 localStorage 에 둔다.
// 역할은 화면 이동에만 쓴다. 접근 통제는 서버가 토큰으로 판단한다.
import { clearQrTokens } from "@/lib/devContext";

export type Role = "USER" | "OWNER" | "ADMIN";
export type Audience = "user" | "merchant" | "admin";

export type Session = {
  accessToken: string; expiresAt: number; role: Role; userId: number; pinVerified?: boolean;
  loginAt?: number; // 로그인한 시각. 토큰을 다시 받아도 바뀌지 않아 같은 로그인을 알아본다
  renewableUntil?: number; // 액세스 토큰이 만료돼도 이 시각까지는 다시 받을 수 있다
};

// 백엔드 LoginResponse
type LoginResponse = { accessToken: string; tokenType: string; expiresIn: number };

const KEY = "devpay.session";
// 리프레시 토큰의 유효 기간. 서버의 jwt.refresh.days 와 같게 둔다
const REFRESH_MS = 14 * 24 * 60 * 60 * 1000;

// 앱(화면 묶음)마다 들어올 수 있는 역할. 서버처럼 역할마다 자기 앱만 쓴다.
const ALLOWED: Record<Audience, Role[]> = { user: ["USER"], merchant: ["OWNER"], admin: ["ADMIN"] };

export const LOGIN_PATH: Record<Audience, string> = { user: "/login", merchant: "/merchant/login", admin: "/admin/login" };

// 간편비밀번호가 잠겼을 때 보여 줄 화면. 운영자는 간편비밀번호를 쓰지 않아 로그인 화면이다
export const LOCKED_PATH: Record<Audience, string> = { user: "/locked", merchant: "/merchant/locked", admin: "/admin/login" };

// 화면마다 부르는 로그인 API. 점주 계정은 점주 로그인만 받는다
export const LOGIN_API: Record<Audience, string> = { user: "/auth/login", merchant: "/auth/owner/login", admin: "/auth/login" };

// 간편비밀번호를 이메일 인증으로 다시 정하는 API. 인증번호 요청은 뒤에 /code 를 붙인다. 운영자는 간편비밀번호를 쓰지 않는다
export type PinResetAudience = Exclude<Audience, "admin">;
export const PIN_RESET_API: Record<PinResetAudience, string> = { user: "/users/pin/unlock", merchant: "/owners/pin/unlock" };

// 가입 전에 이메일을 확인하는 API. 인증번호 요청은 가입 종류마다 다르고 확인은 하나다
export type SignupAudience = Exclude<Audience, "admin">;
export const SIGNUP_CODE_API: Record<SignupAudience, string> = { user: "/users/signup/code", merchant: "/owners/signup/code" };
export const SIGNUP_VERIFY_API = "/signup/code/verify";

export const canEnter = (role: Role, audience: Audience) => ALLOWED[audience].includes(role);

// 로그인 직후 처음 보여 줄 화면
export const HOME_PATH: Record<Audience, string> = { user: "/pin?next=/wallet", merchant: "/merchant/pin", admin: "/admin" };

export const audienceOfPath = (path: string): Audience =>
  path.startsWith("/admin") ? "admin" : path.startsWith("/merchant") ? "merchant" : "user";

// JWT 본문(payload)에서 역할과 회원 ID 를 꺼낸다. 서명 검증은 서버가 한다.
function decode(token: string): { role: Role; userId: number } | null {
  try {
    const payload = token.split(".")[1].replace(/-/g, "+").replace(/_/g, "/");
    const json = JSON.parse(atob(payload.padEnd(Math.ceil(payload.length / 4) * 4, "=")));
    if (!["USER", "OWNER", "ADMIN"].includes(json.role)) return null;
    return { role: json.role as Role, userId: Number(json.sub) };
  } catch {
    return null;
  }
}

const tokenFields = (res: LoginResponse) => ({
  accessToken: res.accessToken,
  expiresAt: Date.now() + res.expiresIn * 1000,
  renewableUntil: Date.now() + REFRESH_MS,
});

function store(session: Session) {
  try {
    localStorage.setItem(KEY, JSON.stringify(session));
  } catch {
    /* 저장 불가 환경 */
  }
}

export function saveLogin(res: LoginResponse): Session | null {
  const claims = decode(res.accessToken);
  if (!claims) return null;
  clearQrTokens(); // 로그아웃 없이 다른 계정으로 바로 로그인해도 이전 사용자의 QR 이 남지 않게 한다
  const session: Session = { ...tokenFields(res), loginAt: Date.now(), ...claims };
  store(session);
  return session;
}

// 다시 받은 토큰으로 바꾼다. 같은 로그인이므로 loginAt 과 간편비밀번호 확인 여부는 이어받고 QR 도 그대로 둔다.
// 기다리는 동안 로그아웃했거나 다른 계정으로 로그인했으면 저장하지 않고 null
export function renewSession(res: LoginResponse): Session | null {
  const claims = decode(res.accessToken);
  const current = parseSession(readRawSession());
  if (!claims || !current || current.userId !== claims.userId) return null;
  const session: Session = { ...current, ...tokenFields(res), ...claims };
  store(session);
  return session;
}

// 점주 화면은 간편비밀번호 확인을 통과해야 연다. 확인 결과는 이번 로그인에만 남고, 다시 로그인하면 다시 확인한다
export function markPinVerified() {
  const session = getSession();
  if (session) store({ ...session, pinVerified: true });
}

// 저장된 세션 문자열 그대로(없으면 null). 화면이 저장소 변화를 구독할 때 쓴다.
export function readRawSession(): string | null {
  try {
    return localStorage.getItem(KEY);
  } catch {
    return null;
  }
}

// 저장 문자열을 세션으로 해석한다. 만료는 보지 않는다.
export function parseSession(raw: string | null): Session | null {
  try {
    const session = raw ? (JSON.parse(raw) as Session) : null;
    return session?.accessToken ? session : null;
  } catch {
    return null;
  }
}

// 액세스 토큰을 새로 받아야 하는지. 보내는 동안 만료되지 않도록 조금 일찍 본다
export const isExpired = (session: Session) => session.expiresAt - 5_000 <= Date.now();

// 로그인이 끝났거나 없으면 null. 끝난 세션은 지운다.
// 액세스 토큰만 만료된 세션은 요청할 때 새로 받을 수 있어 그대로 돌려준다.
export function getSession(): Session | null {
  const session = parseSession(readRawSession());
  if (session && Math.max(session.expiresAt, session.renewableUntil ?? 0) <= Date.now()) {
    clearSession();
    return null;
  }
  return session;
}

export function clearSession() {
  try {
    localStorage.removeItem(KEY);
  } catch {
    /* 저장 불가 환경 */
  }
}

// 사용자가 로그아웃을 눌렀을 때. 세션과 함께 이전에 입력한 QR 도 지운다(만료로 세션이 지워질 때는 QR 을 그대로 둔다).
export function logout() {
  // 서버의 리프레시 토큰을 폐기하고 쿠키를 지운다. 화면을 옮겨도 끝까지 가도록 keepalive 로 보내고 기다리지 않는다
  void fetch("/api/auth/logout", { method: "POST", keepalive: true }).catch(() => {});
  clearSession();
  clearQrTokens();
}
