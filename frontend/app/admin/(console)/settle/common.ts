import type { MouseEvent } from "react";
import { ApiError } from "@/lib/api";
import { addDays, ymd } from "@/lib/dates";

export type Msg = { ok: boolean; text: string } | null;

// 한국 날짜 기준으로 하루 앞뒤로 옮긴다. 정오로 잡아 시간대 차이로 날짜가 어긋나지 않게 한다
export const shiftDay = (day: string, days: number) => ymd(addDays(new Date(`${day}T12:00:00+09:00`), days));

// "yyyy-MM" 을 n 개월 앞뒤로 옮긴다
export const shiftMonth = (month: string, months: number) => {
  const index = Number(month.slice(0, 4)) * 12 + (Number(month.slice(5, 7)) - 1) + months;
  return `${Math.floor(index / 12)}-${String((index % 12) + 1).padStart(2, "0")}`;
};

// 오늘과 이번 달(한국 날짜). 정산 조회는 오늘 이후와 이번 달 이후를 받지 않는다
export const todayKst = () => ymd(new Date());
export const thisMonthKst = () => todayKst().slice(0, 7);

// 날짜 이동 버튼(‹ ›)
export const STEP_BTN = "btn btn-outline btn-sm !w-auto shrink-0 px-3 disabled:opacity-40";

export const fmtTime = (iso: string) => iso.slice(0, 16).replace("T", " ");
export const fmtMonthDay = (date: string) => date.slice(5).replace("-", "/");
export const errText = (e: unknown, fallback: string) => (e instanceof ApiError ? e.message : fallback);

// 날짜 칸의 어느 곳을 눌러도 달력이 열리게 한다. 지원하지 않는 브라우저에서는 기본 동작(달력 아이콘)을 그대로 쓴다
export const openPicker = (e: MouseEvent<HTMLInputElement>) => {
  try {
    e.currentTarget.showPicker?.();
  } catch {
    // 일부 브라우저는 사용자 동작이 아니면 거절한다. 입력은 그대로 할 수 있다
  }
};

// 다른 운영 화면(적립 관리 등)과 같은 공용 클래스(card, field, label, btn)를 쓴다. 안쪽 여백은 구역마다 직접 준다
export const PANEL = "card !p-0";
export const INPUT = "field !w-44";
export const BTN_PRIMARY = "btn btn-primary !w-auto px-6 disabled:opacity-40";
export const BTN_OUTLINE = "btn btn-outline !w-auto px-4 disabled:opacity-40";
