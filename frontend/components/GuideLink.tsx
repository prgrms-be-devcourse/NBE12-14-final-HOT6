// 초록 제목줄 오른쪽 위의 "사용 방법" 링크. 사용 설명서(PDF)를 새 탭으로 연다.
// 원본은 docs/user-guide, docs/merchant-guide 의 HTML 이고, PDF 는 frontend/public/guide 에 둔다
export default function GuideLink({ href }: { href: string }) {
  return (
    <a href={href} target="_blank" rel="noopener noreferrer" className="-mr-1 flex items-center gap-1 rounded-full px-2 py-1 text-[13px] font-medium text-white/90 hover:bg-white/10">
      <svg width="17" height="17" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round" aria-hidden>
        <path d="M12 6.5C10.5 5.3 8.4 4.5 5 4.5v13c3.4 0 5.5.8 7 2 1.5-1.2 3.6-2 7-2v-13c-3.4 0-5.5.8-7 2Z" />
        <path d="M12 6.5v13" />
      </svg>
      사용 방법
    </a>
  );
}
