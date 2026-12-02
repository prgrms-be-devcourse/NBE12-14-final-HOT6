// 저장·수정 뒤 잠깐 보이는 알림. 화면 위에 고정해 띄워 아래 내용이 밀리지 않고, 누르기도 가로막지 않는다.
// 보였다 사라지는 시간은 부르는 화면이 정한다
export default function Toast({ message }: { message: string }) {
  if (!message) return null;
  return (
    <div className="pointer-events-none fixed inset-x-0 top-4 z-[60] flex justify-center px-4">
      <p role="status" className="rounded-lg bg-brand-600 px-4 py-2.5 text-sm font-medium text-white shadow-lg ring-1 ring-white/30">{message}</p>
    </div>
  );
}
