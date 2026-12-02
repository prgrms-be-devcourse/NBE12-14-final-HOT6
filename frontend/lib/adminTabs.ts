import type { TabItem } from "@/components/Tabs";

// 운영자 화면의 탭. 화면 위의 탭 줄과 왼쪽 메뉴의 하위 항목이 같은 목록을 쓴다. 첫 항목이 기본 탭이다
export type BudgetTab = "month" | "plan";
export const BUDGET_TABS: TabItem<BudgetTab>[] = [
  { id: "month", label: "이번 달" },
  { id: "plan", label: "연간 계획" },
];

export type PolicyTab = "rate" | "limits" | "history";
export const POLICY_TABS: TabItem<PolicyTab>[] = [
  { id: "rate", label: "적립률" },
  { id: "limits", label: "한도" },
  { id: "history", label: "변경 이력" },
];

export type EarningsTab = "list" | "payouts" | "stats";
export const EARNINGS_TABS: TabItem<EarningsTab>[] = [
  { id: "payouts", label: "지급 배치" },
  { id: "list", label: "적립 내역" },
  { id: "stats", label: "적립 통계" },
];
