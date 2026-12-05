"use client";

import Link from "next/link";
import BudgetGauge from "@/components/BudgetGauge";
import ForecastAccuracyTable from "@/components/ForecastAccuracyTable";
import ForecastChart, { ForecastInputs } from "@/components/ForecastChart";
import HelpNote from "@/components/HelpNote";
import SameMonthReference from "@/components/SameMonthReference";
import { ApiError } from "@/lib/api";
import {
  getAdminNotices, getAnnualBudget, getForecast, getMonthlyBudget, getPayoutStatus, getPolicies, getSettings, STATUS_TEXT, thisYearMonth,
} from "@/lib/adminApi";
import { LIMIT_NAME, mmdd, pctText, settingValueText } from "@/lib/cashbackApi";
import { ymd } from "@/lib/dates";
import { won } from "@/lib/format";
import { useLoad } from "@/lib/useLoad";

const NOTICE_SAMPLE = 100;
// 지금(한국 시간)을 서버 시각 문자열과 비교할 수 있는 "yyyy-MM-ddTHH:mm" 으로 만든다
const nowKst = () => new Date().toLocaleString("sv-SE", { timeZone: "Asia/Seoul" }).replace(" ", "T").slice(0, 16);

// 한눈에 보는 현황판: 이번 달 예산과 연 예산, 확인할 일, 현재 정책, 소진 예측. 바꾸는 일은 각 관리 화면에서 한다
export default function AdminDashboardPage() {
  // 이번 달 월 예산이 아직 없으면(CSH-004) 오류 대신 배정 화면 링크를 보여 준다
  const budget = useLoad(() => {
    const t = thisYearMonth();
    return getMonthlyBudget(t.year, t.month).catch((e: unknown) => {
      if (e instanceof ApiError && e.code === "CSH-004") return null;
      throw e;
    });
  }, []);
  const { year, month } = thisYearMonth();
  // 연 예산이 아직 없으면 null
  const annual = useLoad(() => getAnnualBudget(year), [year]);
  const forecast = useLoad(getForecast, []);
  const policies = useLoad(getPolicies, []);
  const settings = useLoad(getSettings, []);
  const payouts = useLoad(getPayoutStatus, []);
  const notices = useLoad(() => getAdminNotices(0, NOTICE_SAMPLE), []);

  const b = budget.data;
  const f = forecast.data;
  const now = nowKst();
  const current = policies.data?.find((p) => p.startsAt.slice(0, 16) <= now && (!p.endsAt || now < p.endsAt.slice(0, 16)));
  const upcoming = policies.data?.filter((p) => p.startsAt.slice(0, 16) > now).sort((a, c) => a.startsAt.localeCompare(c.startsAt))[0];
  const currentRate = current?.rate ?? b?.baseRate ?? null;

  const today = ymd(new Date());
  const onHome = notices.data?.content.filter((n) => n.status === "PUBLISHED" && n.showOnHome && (n.homeUntil ?? "") >= today).length;
  const rateCount = upcoming ? 1 : 0;
  const limitCount = settings.data?.filter((s) => s.scheduled).length;

  const total = b ? b.allocatedAmount + b.carriedInAmount - b.carriedOutAmount : 0;
  const a = annual.data;
  const annualTotal = a ? a.totalAmount + a.carriedInAmount - a.carriedOutAmount : 0;
  const errors = [annual.error, budget.error, policies.error, settings.error].filter(Boolean);

  const todos = [
    { k: "지급 가능", v: payouts.data ? `${payouts.data.dueCount.toLocaleString("ko-KR")}건` : "…", sub: payouts.data ? won(payouts.data.dueAmount) : "", href: "/admin/earnings?tab=payouts" },
    {
      k: "예약된 변경", v: limitCount != null && policies.data ? `${rateCount + limitCount}건` : "…",
      sub: limitCount != null && policies.data ? `적립률 ${rateCount} · 한도 ${limitCount}` : "",
      href: rateCount > 0 ? "/admin/policy?tab=rate" : "/admin/policy?tab=limits",
    },
    { k: "홈 팝업 공지", v: onHome != null ? `${onHome}건` : "…", sub: "게시 중", href: "/admin/notices" },
  ];

  return (
    <div className="mx-auto max-w-5xl space-y-5">
      <h1 className="text-2xl font-extrabold">
        운영팀 대시보드 <span className="text-base font-normal text-slate-500">{b ? `${b.budgetYear}년 ${b.budgetMonth}월 · ${STATUS_TEXT[b.status]}` : ""}</span>
      </h1>
      {errors.length > 0 && <p role="alert" className="rounded-xl bg-red-50 px-4 py-3 text-sm text-red-700">{errors[0]}</p>}
      {!budget.loading && !budget.error && !b && (
        <div role="alert" className="rounded-xl border border-amber-500 bg-amber-50 px-4 py-3 text-sm text-amber-900">
          {month}월 예산이 아직 없어요. <Link href="/admin/budget?tab=plan" className="font-bold underline">예산 관리에서 배정하기</Link>
        </div>
      )}
      {b && b.warning !== "NONE" && (
        <div role="alert" className="rounded-xl border border-amber-500 bg-amber-50 px-4 py-3 text-sm text-amber-900">
          {/* 이미 공지했거나 중단한 달에는 같은 조치를 다시 권하지 않는다 */}
          <b>주의</b>{" "}
          {b.status === "STOPPED"
            ? "적립이 중단된 상태입니다."
            : b.warning === "EMERGENCY_LINE"
              ? "남은 예산이 긴급선 이하입니다. 긴급 중단을 검토하세요."
              : b.status === "NOTICED"
                ? "남은 예산이 대비금 기준 이하입니다. 중단 공지가 나가 중단 예정입니다."
                : "남은 예산이 대비금 기준 이하입니다. 공지 후 중단을 검토하세요."}{" "}
          <Link href="/admin/budget?tab=month" className="font-bold underline">적립 중단 보기</Link>
        </div>
      )}

      {/* 이번 달을 넓게, 연 예산을 좁게 한 줄에 둔다. 한쪽만 있으면 전체 너비를 쓴다 */}
      {(b || a) && (
        <div className="grid gap-5 lg:grid-cols-3">
          {b && (
            <section className={`card space-y-3 !p-5 ${a ? "lg:col-span-2" : "lg:col-span-3"}`} aria-label={`${b.budgetMonth}월 예산`}>
              <div className="flex flex-wrap items-baseline justify-between gap-2">
                <h2 className="text-lg font-bold">{b.budgetMonth}월 예산 <span className="tabular-nums">{won(total)}</span></h2>
                <Link href="/admin/budget" className="text-[13px] font-medium text-brand-600 underline">예산 관리</Link>
              </div>
              <BudgetGauge total={total} paid={b.paidAmount} reserved={b.reservedAmount} remaining={b.remainingAmount} contingency={b.contingencyAmount} />
            </section>
          )}
          {a && (
            <section className={`card space-y-3 !p-5 ${b ? "" : "lg:col-span-3"}`} aria-label="연 예산">
              <div className="flex flex-wrap items-baseline justify-between gap-2">
                <h2 className="text-lg font-bold">{a.budgetYear}년 연 예산 <span className="tabular-nums">{won(annualTotal)}</span></h2>
                <Link href="/admin/budget?tab=plan" className="text-[13px] font-medium text-brand-600 underline">예산 관리</Link>
              </div>
              <BudgetGauge total={annualTotal} paid={a.paidAmount} reserved={a.reservedAmount} remaining={a.remainingAmount} />
            </section>
          )}
        </div>
      )}

      <section className="grid gap-3 sm:grid-cols-3" aria-label="확인할 일">
        {todos.map((t) => (
          <Link key={t.k} href={t.href} className="tile transition hover:border-brand-600">
            <div className="note">{t.k}</div>
            <div className="mt-1 text-2xl font-bold tabular-nums">{t.v}</div>
            <div className="note mt-0.5">{t.sub}</div>
          </Link>
        ))}
      </section>

      <section className="card !p-5">
        <div className="mb-2 flex flex-wrap items-baseline justify-between gap-2">
          <h2 className="text-lg font-bold">현재 정책</h2>
          <Link href="/admin/policy" className="text-[13px] font-medium text-brand-600 underline">정책 관리</Link>
        </div>
        <table className="table">
          <thead><tr><th>항목</th><th>현재 값</th><th>예정</th></tr></thead>
          <tbody>
            <tr>
              <td>적립률</td>
              <td className="font-bold tabular-nums">{currentRate != null ? pctText(currentRate) : "-"}</td>
              <td className="tabular-nums">{upcoming ? `${mmdd(upcoming.startsAt)}부터 ${pctText(upcoming.rate)}` : "-"}</td>
            </tr>
            {settings.data?.map((s) => (
              <tr key={s.key}>
                <td>{LIMIT_NAME[s.key] ?? s.description}</td>
                <td className="font-bold tabular-nums">{settingValueText(s.key, s.value)}</td>
                <td className="tabular-nums">{s.scheduled ? `${mmdd(s.scheduled.effectiveDate)}부터 ${settingValueText(s.key, s.scheduled.value)}` : "-"}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </section>

      <section className="card !p-5">
        <div className="mb-3 flex flex-wrap items-center gap-2">
          <h2 className="text-lg font-bold">소진 예측</h2>
          {f && (
            <HelpNote label="예측에 넣은 값">
              <ForecastInputs forecast={f} />
            </HelpNote>
          )}
        </div>
        {forecast.error && <p className="note">{forecast.error}</p>}
        {f && <ForecastChart forecast={f} emergencyRatio={b ? b.emergencyPercent / 100 : null} />}
        <SameMonthReference />
        <ForecastAccuracyTable />
      </section>
    </div>
  );
}
