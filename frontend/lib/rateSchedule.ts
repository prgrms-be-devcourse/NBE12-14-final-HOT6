import type { Policy } from "@/lib/adminApi";

const DAY_MS = 86_400_000;
// 시각대 없는 서버 시각끼리 길이만 비교하므로 같은 기준(UTC)으로 읽는다
const ms = (iso: string) => Date.parse(`${iso.slice(0, 16)}:00Z`);
const percent = (rate: number) => Math.round(rate * 1000) / 10;

// 그 시각의 요율(%). 인하 구간이 없으면 월 기본 요율이다
export function rateAt(policies: Policy[], at: string, baseRate: number): number {
  const t = ms(at);
  const p = policies.find((o) => ms(o.startsAt) <= t && (!o.endsAt || t < ms(o.endsAt)));
  return p ? percent(p.rate) : baseRate;
}

// 그 달의 날짜별 요율(%). 하루 안에서 바뀌면 시간 비중으로 평균 낸다. 구간끼리는 겹치지 않는다
export function dailyRates(policies: Policy[], year: number, month: number, baseRate: number): number[] {
  const days = new Date(year, month, 0).getDate();
  return Array.from({ length: days }, (_, i) => {
    const from = Date.UTC(year, month - 1, i + 1);
    return policies.reduce((rate, p) => {
      const end = p.endsAt ? ms(p.endsAt) : Infinity;
      const overlap = Math.max(0, Math.min(end, from + DAY_MS) - Math.max(ms(p.startsAt), from));
      return rate + (percent(p.rate) - baseRate) * (overlap / DAY_MS);
    }, baseRate);
  });
}
