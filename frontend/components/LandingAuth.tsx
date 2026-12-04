"use client";

// 첫 화면(/)에서 로그인 상태에 따라 달라지는 부분. 로그인 중이면 내 역할만 누를 수 있고, 다른 역할은 로그아웃해야 이용한다.
import Link from "next/link";
import { useSyncExternalStore, type ReactNode } from "react";
import { ICONS } from "@/components/icons";
import { type Audience, getSession, HOME_PATH, logout, type Role } from "@/lib/auth";

const AUDIENCE: Record<Role, Audience> = { USER: "user", OWNER: "merchant", ADMIN: "admin" };
// 로그인한 역할의 표시. as 는 "…로 로그인 중" 문장에 쓴다
const ME: Record<Audience, { name: string; as: string; icon: ReactNode }> = {
  user: { name: "회원", as: "회원으로", icon: ICONS.user },
  merchant: { name: "가맹점주", as: "가맹점주로", icon: ICONS.store },
  admin: { name: "운영팀", as: "운영팀으로", icon: ICONS.chart },
};
// "내 화면으로 가기"의 목적지. 점주는 간편비밀번호를 아직 확인하지 않았으면 OwnerPinGate 가 확인 화면으로 보낸다
const MY_PATH: Record<Audience, string> = { ...HOME_PATH, merchant: "/merchant/qr" };
const BLOCKED_HINT = "로그아웃한 뒤에 이용할 수 있어요";

const subscribe = (onChange: () => void) => {
  window.addEventListener("storage", onChange);
  return () => window.removeEventListener("storage", onChange);
};

const loggedInAs = (): Audience | null => {
  const session = getSession(); // 끝난 세션은 여기서 지워진다
  return session ? AUDIENCE[session.role] : null;
};

// 서버에서는 저장소를 읽을 수 없어 로그아웃 상태로 그리고, 브라우저에서 다시 그린다
const useLoggedInAs = () => useSyncExternalStore(subscribe, loggedInAs, () => null);

function logoutHere() {
  logout();
  // storage 이벤트는 다른 탭에만 가므로 이 탭의 화면에는 직접 알린다
  window.dispatchEvent(new Event("storage"));
}

function Blocked({ className, children }: { className: string; children: ReactNode }) {
  return (
    <span role="link" aria-disabled="true" title={BLOCKED_HINT} className={`cursor-not-allowed ${className}`}>
      {children}
    </span>
  );
}

type RoleLinkProps = { audience: Audience; href: string; className: string; blockedClassName: string; children: ReactNode };

// 하단의 역할 바로가기. 로그인 중이면 내 역할은 내 화면으로 보내고 다른 역할은 막는다
export function RoleLink({ audience, href, className, blockedClassName, children }: RoleLinkProps) {
  const me = useLoggedInAs();
  if (me && me !== audience) return <Blocked className={blockedClassName}>{children}</Blocked>;
  return <Link href={me ? MY_PATH[audience] : href} className={className}>{children}</Link>;
}

// 상단 오른쪽: 로그인 전에는 로그인·회원가입 바로가기, 로그인 중에는 내 역할과 로그아웃
export function HeaderActions() {
  const me = useLoggedInAs();
  if (!me) {
    return (
      <>
        <Link href="/merchant/login" className="hidden rounded-lg px-3 py-2 hover:bg-slate-100 md:block">가맹점주</Link>
        <Link href="/admin/login" className="hidden rounded-lg px-3 py-2 hover:bg-slate-100 md:block">운영팀</Link>
        <Link href="/login" className="ml-2 rounded-lg border border-slate-300 px-4 py-2 text-slate-900 hover:bg-slate-50">로그인</Link>
        <Link href="/signup" className="rounded-lg bg-brand-600 px-4 py-2 font-bold text-white hover:bg-brand-700">회원가입</Link>
      </>
    );
  }
  return (
    <>
      <span className="flex h-8 w-8 shrink-0 items-center justify-center rounded-full bg-brand-50 text-brand-600 sm:h-9 sm:w-9 [&>svg]:h-5 [&>svg]:w-5">{ME[me].icon}</span>
      <p className="whitespace-nowrap leading-tight sm:ml-1">
        <span className="block text-sm font-bold text-slate-900">{ME[me].name}</span>
        <span className="flex items-center gap-1 text-[11px] text-slate-500">
          <span className="h-1.5 w-1.5 rounded-full bg-brand-600" aria-hidden />
          로그인 중
        </span>
      </p>
      <button type="button" onClick={logoutHere} className="ml-1 whitespace-nowrap rounded-md border border-slate-300 px-2.5 py-1.5 text-xs text-slate-900 hover:bg-slate-50 sm:ml-2 sm:px-3">로그아웃</button>
    </>
  );
}

export function HeroActions() {
  const me = useLoggedInAs();
  if (me) return <Link href={MY_PATH[me]} className="btn btn-primary !w-auto px-8 !py-3.5 text-base">내 화면으로 가기</Link>;
  return (
    <>
      <Link href="/signup" className="btn btn-primary !w-auto px-8 !py-3.5 text-base">지금 시작하기</Link>
      <Link href="/login" className="btn btn-outline !w-auto px-8 !py-3.5 text-base">로그인</Link>
    </>
  );
}

export function BlockedNotice() {
  const me = useLoggedInAs();
  if (!me) return null;
  return <p className="mt-2 text-slate-600">{ME[me].as} 로그인 중이에요. 다른 역할로 이용하려면 먼저 로그아웃해 주세요.</p>;
}

type RoleActionsProps = { audience: Audience; href: string; cta: string; sub?: { href: string; label: string } };

// 역할 카드의 로그인·회원가입 버튼. 로그인 중에는 회원가입을 열지 않는다
export function RoleActions({ audience, href, cta, sub }: RoleActionsProps) {
  const me = useLoggedInAs();
  const subClassName = "text-center text-sm font-medium";
  if (me === audience) return <Link href={MY_PATH[audience]} className="btn btn-primary">내 화면으로 가기</Link>;
  if (me) {
    return (
      <>
        <button type="button" disabled title={BLOCKED_HINT} className="btn bg-slate-100 text-slate-400">{cta}</button>
        {sub && <Blocked className={`${subClassName} text-slate-400`}>{sub.label}</Blocked>}
      </>
    );
  }
  return (
    <>
      <Link href={href} className="btn btn-primary">{cta}</Link>
      {sub && <Link href={sub.href} className={`${subClassName} text-slate-600 underline-offset-2 hover:underline`}>{sub.label}</Link>}
    </>
  );
}
