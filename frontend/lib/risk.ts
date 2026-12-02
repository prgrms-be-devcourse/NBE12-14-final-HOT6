// 대비금 도달 예상의 단계. 월말까지 도달하지 않으면 안전, 3일 안이면 위험(시뮬레이션 경고 기준), 그 밖에는 주의
export type Risk = { label: "안전" | "주의" | "위험"; badge: string; text: string; box: string };

const SAFE: Risk = { label: "안전", badge: "badge-ok", text: "text-emerald-700", box: "bg-emerald-50" };
const WARN: Risk = { label: "주의", badge: "badge-warn", text: "text-amber-800", box: "bg-amber-50" };
const DANGER: Risk = { label: "위험", badge: "badge-bad", text: "text-red-700", box: "bg-red-50" };

/** @param daysLeft 오늘부터 대비금 도달 예상일까지의 날 수. 월말까지 도달하지 않으면 null */
export const riskOf = (daysLeft: number | null): Risk => (daysLeft == null ? SAFE : daysLeft < 3 ? DANGER : WARN);
