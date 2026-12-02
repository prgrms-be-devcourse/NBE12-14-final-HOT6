import type { MouseEvent } from "react";
import { ApiError } from "@/lib/api";

export type Msg = { ok: boolean; text: string } | null;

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
