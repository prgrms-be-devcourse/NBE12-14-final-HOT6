"use client";

import { useState } from "react";
import type { ReconciliationResultResponse } from "@/lib/types";
import { GUIDES, describeRef } from "./reconGuides";

// 불일치나 오류가 난 대사 한 줄 아래에 펼쳐 보는 해결 안내. 대사는 읽기 전용이라 고치는 것은 담당자가 확인 쿼리로 원인을 찾은 뒤에 한다
export default function ReconGuide({ result }: { result: ReconciliationResultResponse }) {
  const guide = GUIDES[result.type];
  const [copied, setCopied] = useState(false);

  const copy = async () => {
    try {
      await navigator.clipboard.writeText(guide.query);
      setCopied(true);
      setTimeout(() => setCopied(false), 1500);
    } catch {
      // 클립보드를 쓸 수 없는 환경에서는 쿼리를 직접 선택해서 복사한다
    }
  };

  const failed = result.status === "ERROR";
  const refs = (result.mismatchRefs ?? "").split(",").filter(Boolean);
  // 서버는 불일치 대상을 2000자까지만 남긴다. 건수보다 적게 왔으면 마지막 항목은 잘렸을 수 있어 뺀다
  const truncated = refs.length < result.mismatchCount;
  const shown = truncated ? refs.slice(0, -1) : refs;

  return (
    <details className="col-span-full mt-1 rounded-lg border border-red-200 bg-white sm:col-start-2">
      <summary className="cursor-pointer px-3 py-2 text-sm font-semibold text-red-700">
        {failed ? "오류 확인 방법 보기" : `불일치 ${result.mismatchCount}건 해결 방법 보기`}
      </summary>
      <div className="space-y-3.5 border-t border-red-100 px-3 py-3 text-sm leading-relaxed text-slate-700">
        {failed ? (
          <p>{result.errorMessage ?? "대사를 실행하는 중에 오류가 났어요"}</p>
        ) : (
          <>
            <section>
              <h4 className="font-bold text-slate-900">무엇을 비교하나요</h4>
              <p className="mt-1">{guide.meaning}</p>
            </section>
            <section>
              <h4 className="font-bold text-slate-900">불일치 대상</h4>
              <ul className="mt-1 list-disc space-y-0.5 pl-5">
                {shown.map((r) => (
                  <li key={r}>{describeRef(r)}</li>
                ))}
              </ul>
              {truncated && <p className="mt-1 text-slate-500">대상이 많아 일부만 보여요. 전체는 {result.mismatchCount}건이에요</p>}
            </section>
          </>
        )}
        <section>
          <h4 className="font-bold text-slate-900">{failed ? "확인할 것" : "가능한 원인"}</h4>
          <ul className="mt-1 list-disc space-y-0.5 pl-5">
            {(failed
              ? ["서버 로그에서 대사 실행 시각의 오류를 확인해요", "같은 기준일로 다시 실행해도 같은 오류면 개발자에게 오류 문구를 전달해요"]
              : guide.causes
            ).map((c) => (
              <li key={c}>{c}</li>
            ))}
          </ul>
        </section>
        {!failed && (
          <>
            <section>
              <h4 className="font-bold text-slate-900">확인하고 처리하는 순서</h4>
              <ol className="mt-1 list-decimal space-y-0.5 pl-5">
                {guide.steps.map((s) => (
                  <li key={s}>{s}</li>
                ))}
              </ol>
            </section>
            <section>
              <div className="flex items-center justify-between gap-2">
                <h4 className="font-bold text-slate-900">확인 쿼리 (조회만 해요)</h4>
                <button type="button" onClick={copy} className="btn btn-outline btn-sm !w-auto">{copied ? "복사했어요" : "복사"}</button>
              </div>
              <pre className="mt-1.5 overflow-x-auto rounded-lg bg-slate-900 px-3 py-2.5 text-[13px] leading-relaxed text-slate-100"><code>{guide.query}</code></pre>
              <p className="mt-1 text-[13px] text-slate-500">&lt;번호&gt;와 &lt;기준일&gt;은 위의 불일치 대상과 대사 기준일로 바꿔서 실행해요</p>
            </section>
          </>
        )}
      </div>
    </details>
  );
}
