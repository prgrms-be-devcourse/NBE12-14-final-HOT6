// 이용자·가맹점주 화면의 틀. 모바일은 화면 전체를 쓰고 페이지가 그대로 스크롤된다.
// PC(sm 이상)는 휴대폰 모양 틀의 높이를 고정하고 틀 안에서만 스크롤한다. 내용 길이에 따라 틀이 늘었다 줄었다 하지 않고,
// 위 제목줄(sticky top)과 아래 메뉴(sticky bottom)가 틀 안에 계속 보인다
export default function PhoneFrame({ children }: { children: React.ReactNode }) {
  return (
    <div className="relative mx-auto flex min-h-screen w-full max-w-[420px] flex-col bg-white sm:my-6 sm:h-[min(860px,calc(100dvh-48px))] sm:min-h-0 sm:overflow-y-auto sm:overscroll-contain sm:rounded-[30px] sm:border sm:border-slate-300 sm:shadow-xl sm:[scrollbar-width:thin]">
      {children}
    </div>
  );
}
