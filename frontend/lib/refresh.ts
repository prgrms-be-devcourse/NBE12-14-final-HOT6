// 액세스 토큰 다시 받기. 리프레시 토큰은 HttpOnly 쿠키라 화면은 값을 모르고 브라우저가 알아서 보낸다.
// 같은 리프레시 토큰을 두 번 보내면 서버가 도난으로 보고 로그인을 끝낸다. 그래서 한 탭의 요청들은 재발급 하나를
// 함께 기다리고, 탭 사이에서는 Web Locks 로 한 번에 하나만 보낸다.
import { getSession, isExpired, renewSession, type Session } from "@/lib/auth";

let pending: Promise<Session | null> | null = null;

/**
 * stale 의 액세스 토큰을 새것으로 바꾼 세션을 돌려준다. 이 로그인을 더 이을 수 없으면 null.
 * 서버에 닿지 못하면 예외이며 세션은 그대로 둔다.
 */
export function refreshSession(stale: Session): Promise<Session | null> {
  pending ??= locked(() => rotate(stale)).finally(() => {
    pending = null;
  });
  return pending;
}

// Web Locks 는 https 와 localhost 에서만 쓸 수 있다
async function locked(task: () => Promise<Session | null>): Promise<Session | null> {
  return navigator.locks ? await navigator.locks.request("devpay.refresh", task) : task();
}

// 기다리는 동안 다른 탭이 같은 회원의 토큰을 이미 새로 받았으면 그 세션
function renewedElsewhere(stale: Session): Session | null {
  const latest = getSession();
  const renewed = latest && latest.userId === stale.userId && latest.accessToken !== stale.accessToken && !isExpired(latest);
  return renewed ? latest : null;
}

async function rotate(stale: Session): Promise<Session | null> {
  const current = getSession();
  if (!current || current.userId !== stale.userId) return null; // 그 사이 로그아웃했거나 다른 계정으로 로그인함
  const done = renewedElsewhere(stale);
  if (done) return done;

  const res = await fetch("/api/auth/refresh", { method: "POST" });
  if (res.status === 401) return renewedElsewhere(stale);
  const json = await res.json();
  if (!res.ok || !json?.success) throw new Error(`refresh failed: ${res.status}`);
  return renewSession(json.data);
}
