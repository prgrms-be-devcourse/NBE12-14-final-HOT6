"use client";

import Link from "next/link";
import { usePathname, useSearchParams } from "next/navigation";
import { Suspense, useState } from "react";
import type { TabItem } from "@/components/Tabs";
import { ICONS } from "@/components/icons";
import { BUDGET_TABS, EARNINGS_TABS, POLICY_TABS } from "@/lib/adminTabs";

type Item = { href: string; label: string; icon: React.ReactNode; tabs?: TabItem<string>[] };

// 하는 일에 따라 묶는다. 묶음 이름은 넓은 화면에서만 보인다
const GROUPS: { title: string | null; items: Item[] }[] = [
  { title: null, items: [{ href: "/admin", label: "대시보드", icon: ICONS.chart }] },
  {
    title: "캐시백",
    items: [
      { href: "/admin/budget", label: "예산 관리", icon: ICONS.gauge, tabs: BUDGET_TABS },
      { href: "/admin/policy", label: "정책 관리", icon: ICONS.sliders, tabs: POLICY_TABS },
      { href: "/admin/earnings", label: "적립 관리", icon: ICONS.payout, tabs: EARNINGS_TABS },
      { href: "/admin/notices", label: "공지 관리", icon: ICONS.bell },
    ],
  },
  { title: "정산", items: [{ href: "/admin/settle", label: "정산 · 원장 대사", icon: ICONS.scale }] },
];

const linkClass = (active: boolean) => `flex items-center gap-2 rounded-lg px-3 py-2 text-sm ${active ? "bg-white font-bold text-brand-600" : "text-white/90 hover:bg-white/10"}`;

// 탭이 있는 메뉴는 넓은 화면에서 펼쳐 하위 항목을 고른다. 지금 보는 화면의 메뉴만 펼치고, 그 메뉴를 다시 누르면 접는다.
// 좁은 화면에서는 하위 항목 없이 화면 위의 탭 줄을 쓴다
function Menu() {
  const path = usePathname();
  const tab = useSearchParams().get("tab");
  const [collapsed, setCollapsed] = useState<string | null>(null); // 접어 둔 지금 화면의 메뉴

  return (
    <nav className="flex flex-wrap gap-1 md:flex-col md:gap-4" aria-label="운영팀 메뉴">
      {GROUPS.map((g) => (
        <div key={g.title ?? "home"} className="contents md:flex md:flex-col md:gap-1">
          {g.title && <p className="hidden px-3 text-xs font-bold text-white/60 md:block">{g.title}</p>}
          {g.items.map((i) => {
            const here = path === i.href;
            if (!i.tabs) return <Link key={i.href} href={i.href} aria-current={here ? "page" : undefined} className={linkClass(here)}>{i.icon}{i.label}</Link>;
            const open = here && collapsed !== i.href;
            const current = i.tabs.find((t) => t.id === tab)?.id ?? i.tabs[0].id;
            const listId = `sub-${i.href.split("/").pop()}`;
            return (
              <div key={i.href} className="contents md:block">
                <Link
                  href={i.href}
                  // 보고 있는 화면이면 이동하지 않고(고른 탭을 지킨다) 여닫는다
                  onClick={(e) => { if (here) { e.preventDefault(); setCollapsed(open ? i.href : null); } else setCollapsed(null); }}
                  aria-expanded={open}
                  aria-controls={listId}
                  className={`flex items-center gap-2 rounded-lg px-3 py-2 text-sm ${here ? "bg-white font-bold text-brand-600 md:bg-white/15 md:text-white" : "text-white/90 hover:bg-white/10"}`}
                >
                  {i.icon}{i.label}
                  <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2.4" strokeLinecap="round" strokeLinejoin="round" aria-hidden className={`ml-auto hidden transition-transform md:block ${open ? "rotate-180" : ""}`}>
                    <path d="m6 9 6 6 6-6" />
                  </svg>
                </Link>
                <ul id={listId} className={`mt-1 hidden space-y-1 ${open ? "md:block" : ""}`}>
                  {i.tabs.map((t) => (
                    <li key={t.id}>
                      <Link href={`${i.href}?tab=${t.id}`} aria-current={here && current === t.id ? "page" : undefined} className={`${linkClass(here && current === t.id)} !py-1.5 !pl-10 !text-[13px]`}>{t.label}</Link>
                    </li>
                  ))}
                </ul>
              </div>
            );
          })}
        </div>
      ))}
    </nav>
  );
}

// useSearchParams 를 쓰므로 Suspense 안에서 그린다
export default function AdminNav() {
  return (
    <Suspense fallback={null}>
      <Menu />
    </Suspense>
  );
}
