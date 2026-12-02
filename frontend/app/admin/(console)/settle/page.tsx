"use client";

import { Suspense } from "react";
import Tabs, { useTab, type TabItem } from "@/components/Tabs";
import ReconPanel from "./ReconPanel";
import SettlePanel from "./SettlePanel";

type TabId = "daily" | "monthly" | "closure" | "recon";
// 정산은 이 순서로 실행하고, 끝나면 원장 대사로 확인한다
const TABS: TabItem<TabId>[] = [
  { id: "daily", label: "1. 일 정산" },
  { id: "monthly", label: "2. 월 정산" },
  { id: "closure", label: "3. 해지 정산" },
  { id: "recon", label: "4. 원장 대사" },
];

function SettleBody() {
  const [tab, setTab] = useTab(TABS);
  return (
    <div className="mx-auto max-w-5xl space-y-5">
      <h1 className="text-2xl font-extrabold">정산 · 원장 대사</h1>
      <Tabs items={TABS} active={tab} onChange={setTab} label="정산 종류" />
      {/* 실행 결과와 조회 조건이 탭을 오가도 남도록 숨기기만 한다 */}
      <div hidden={tab !== "daily"}><SettlePanel kind="daily" /></div>
      <div hidden={tab !== "monthly"}><SettlePanel kind="monthly" /></div>
      <div hidden={tab !== "closure"}><SettlePanel kind="closure" /></div>
      <div hidden={tab !== "recon"}><ReconPanel /></div>
    </div>
  );
}

export default function AdminSettlePage() {
  return (
    <Suspense fallback={null}>
      <SettleBody />
    </Suspense>
  );
}
