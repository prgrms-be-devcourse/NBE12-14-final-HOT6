import { audienceOfPath, clearSession, getSession, isExpired, LOCKED_PATH, LOGIN_API, LOGIN_PATH, logout, PIN_RESET_API, SIGNUP_CODE_API, SIGNUP_VERIFY_API, type Session } from "@/lib/auth";
import { refreshSession } from "@/lib/refresh";

// 백엔드 공통 응답: { success, code, message, data }
type ApiEnvelope<T> = { success: boolean; code: string | null; message: string | null; data: T | null };

export class ApiError extends Error {
  constructor(
    message: string,
    public status: number,
    public code?: string | null,
  ) {
    super(message);
  }
}

// stay401: 401 이 나도 로그인 화면으로 보내지 않고(세션만 지운다) 화면이 "로그인이 필요해요" 안내를 직접 보여 줄 때 쓴다
// stayLocked: 간편비밀번호가 잠겨도(AUTH-006) 잠금 화면으로 보내지 않고 화면이 안내 창을 직접 보여 줄 때 쓴다
type Options = { method?: string; body?: unknown; idempotencyKey?: string; stay401?: boolean; stayLocked?: boolean };

// 로그인 없이 부르는 요청. 만료된 토큰이 남아 있어도 다시 받지 않고 토큰 없이 보낸다
const PUBLIC_API = [
  ...Object.values(LOGIN_API),
  "/users/signup",
  "/owners/signup",
  ...Object.values(SIGNUP_CODE_API),
  SIGNUP_VERIFY_API,
  ...Object.values(PIN_RESET_API).flatMap((path) => [path, `${path}/code`]),
];
const OFFLINE = "백엔드에 연결할 수 없습니다. 서버가 켜져 있는지 확인해 주세요.";

export async function api<T>(path: string, options: Options = {}): Promise<T> {
  const { stay401 = false, stayLocked = false } = options;
  const isPublic = PUBLIC_API.includes(path);
  let session = getSession();
  if (session && isExpired(session)) session = isPublic ? null : await renew(session, stay401);

  let { res, json } = await send<T>(path, options, session);
  // 서버가 만료로 거절하면 새로 받아 한 번만 다시 보낸다. 거절된 요청은 처리되지 않았으므로 다시 보내도 안전하다
  if (session && !isPublic && res.status === 401 && json?.code === "COM-007") {
    session = await renew(session, stay401);
    ({ res, json } = await send<T>(path, options, session));
  }

  // 토큰이 없거나 만료·무효면 세션을 지우고 해당 앱의 로그인 화면으로 보낸다.
  // 토큰 없이 부르는 요청의 401(로그인·인증번호 요청의 자격 증명 오류)은 화면이 메시지로 보여 준다
  if (res.status === 401 && !isPublic) endSession(stay401);

  // 간편비밀번호가 잠긴 계정은 어느 요청이든 거절된다. 로그아웃하고 해당 앱의 잠금 화면으로 보낸다
  if (json?.code === "AUTH-006" && !stayLocked && typeof window !== "undefined") {
    logout();
    window.location.replace(LOCKED_PATH[audienceOfPath(window.location.pathname)]); // 뒤로가기로 방금 화면에 돌아가지 않게 바꾼다
  }

  if (!res.ok || !json?.success) {
    const fallback =
      res.status === 401 || res.status === 403
        ? `접근이 거부되었습니다 (${res.status}) — 이 계정의 역할로는 사용할 수 없는 기능일 수 있습니다`
        : `요청에 실패했습니다 (${res.status})`;
    throw new ApiError(json?.message ?? fallback, res.status, json?.code);
  }
  return json.data as T;
}

async function send<T>(path: string, { method = "GET", body, idempotencyKey }: Options, session: Session | null) {
  const headers: Record<string, string> = {};
  if (body !== undefined) headers["Content-Type"] = "application/json";
  if (idempotencyKey) headers["Idempotency-Key"] = idempotencyKey;
  if (session) headers["Authorization"] = `Bearer ${session.accessToken}`;

  let res: Response;
  try {
    res = await fetch(`/api${path}`, { method, headers, body: body === undefined ? undefined : JSON.stringify(body) });
  } catch {
    throw new ApiError(OFFLINE, 0);
  }

  let json: ApiEnvelope<T> | null = null;
  try {
    json = (await res.json()) as ApiEnvelope<T>;
  } catch {
    /* JSON 이 아닌 응답 (401 빈 본문 등) */
  }
  return { res, json };
}

// 만료된 액세스 토큰을 새로 받는다. 이 로그인을 더 이을 수 없으면 로그인 화면으로 보내고 만료(401)로 알린다
async function renew(stale: Session, stay401: boolean): Promise<Session> {
  let next: Session | null;
  try {
    next = await refreshSession(stale);
  } catch {
    throw new ApiError(OFFLINE, 0);
  }
  if (next) return next;
  const latest = getSession();
  if (!latest || latest.userId === stale.userId) endSession(stay401); // 그 사이 다른 계정의 로그인은 건드리지 않는다
  throw new ApiError("로그인이 만료됐어요. 다시 로그인해 주세요.", 401, "COM-007");
}

function endSession(stay401: boolean) {
  clearSession();
  if (!stay401 && typeof window !== "undefined") window.location.assign(LOGIN_PATH[audienceOfPath(window.location.pathname)]);
}
