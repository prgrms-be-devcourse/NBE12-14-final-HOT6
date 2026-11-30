import Link from "next/link";
import AuthGuard from "@/components/AuthGuard";
import LogoutLink from "@/components/LogoutLink";
import Logo from "@/components/Logo";
import AdminNav from "@/components/AdminNav";
import { ICONS } from "@/components/icons";

export default function AdminLayout({ children }: { children: React.ReactNode }) {
  return (
    <div className="web-zoom web-screen md:flex">
      <aside className="bg-brand-600 p-4 text-white md:w-60 md:shrink-0">
        <Logo inverse className="mb-1 text-lg text-white" />
        <p className="mb-5 text-xs text-white/75">운영팀 콘솔</p>
        <AdminNav />
        <LogoutLink href="/admin/login" className="mt-4 block rounded-lg px-3 py-2 text-sm text-white/80 hover:bg-white/10">로그아웃</LogoutLink>
      </aside>
      <main className="flex-1 p-5 md:p-8">
        <div className="mx-auto mb-3 flex max-w-5xl justify-end gap-1">
          {/* 신입 운영자용 사용 설명서(PDF). 원본은 docs/admin-guide/admin-guide.html */}
          <a href="/guide/admin-console-guide.pdf" target="_blank" rel="noopener noreferrer" className="flex items-center gap-1.5 rounded-lg px-3 py-1.5 text-sm font-medium text-slate-600 hover:bg-slate-200">
            <svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round" aria-hidden>
              <path d="M12 6.5C10.5 5.3 8.4 4.5 5 4.5v13c3.4 0 5.5.8 7 2 1.5-1.2 3.6-2 7-2v-13c-3.4 0-5.5.8-7 2Z" />
              <path d="M12 6.5v13" />
            </svg>
            사용 방법
          </a>
          <Link href="/" className="flex items-center gap-1.5 rounded-lg px-3 py-1.5 text-sm font-medium text-slate-600 hover:bg-slate-200">
            {ICONS.home}
            홈으로
          </Link>
        </div>
        <AuthGuard audience="admin">{children}</AuthGuard>
      </main>
    </div>
  );
}
