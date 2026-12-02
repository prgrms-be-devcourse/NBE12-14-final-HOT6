// 서버가 주는 한국 시각("2026-11-30T09:48:12")을 "11월 30일" 과 "09:48" 로 나눠 보여 준다
export const fmtDay = (iso?: string | null) => (iso ? `${Number(iso.slice(5, 7))}월 ${Number(iso.slice(8, 10))}일` : "-");
export const fmtTime = (iso?: string | null) => (iso ? iso.slice(11, 16) : "");
export const fmtFull = (iso?: string | null) => (iso ? iso.slice(0, 16).replace("T", " ") : "-");
export const payNo = (id: number) => `PAY-${String(id).padStart(4, "0")}`;
