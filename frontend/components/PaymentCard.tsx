import HistoryCard from "@/components/HistoryCard";
import { won } from "@/lib/format";
import { fmt } from "@/lib/history";
import type { UserPaymentItem } from "@/lib/types";

const day = (iso?: string | null) => fmt(iso).slice(0, 5); // "MM.DD"

// 결제 한 건. 누르면 영수증(ReceiptModal)을 연다
// 취소한 결제는 금액에 취소선을 긋고, 취소한 시각 뒤에 결제한 날을 괄호로 붙인다: "11.24 14:46 (11.24 결제분)"
export default function PaymentCard({ payment: p, onClick }: { payment: UserPaymentItem; onClick: () => void }) {
  const done = p.status === "COMPLETED";
  return (
    <HistoryCard
      title={p.merchantName ?? "알 수 없는 가맹점"}
      amount={won(p.amount)}
      amountClass={done ? "amt-out" : "text-slate-400 line-through"}
      detail={done ? fmt(p.completedAt) : `${fmt(p.canceledAt)} (${day(p.completedAt)} 결제분)`}
      badge={done ? "완료" : "취소"}
      badgeClass={done ? "badge-ok" : "badge-bad"}
      onClick={onClick}
    />
  );
}
