import HistoryCard from "@/components/HistoryCard";
import { won } from "@/lib/format";
import { fmt } from "@/lib/history";
import type { UserPaymentItem } from "@/lib/types";

const day = (iso?: string | null) => fmt(iso).slice(0, 5); // "MM.DD"

// 결제 한 건. 누르면 영수증(ReceiptModal)을 연다
// kind="cancel" 은 취소한 시각에 따로 보이는 결제 취소 항목이다. 결제한 금액이 지갑으로 돌아온 것으로 보여 준다
export default function PaymentCard({ payment: p, kind = "payment", onClick }: { payment: UserPaymentItem; kind?: "payment" | "cancel"; onClick: () => void }) {
  if (kind === "cancel") {
    return (
      <HistoryCard
        title={p.merchantName ?? "알 수 없는 가맹점"}
        amount={`+${won(p.amount)}`}
        amountClass="amt-in"
        detail={`${fmt(p.canceledAt)} · ${day(p.completedAt)} 결제분`}
        badge="결제 취소"
        badgeClass="badge-bad"
        onClick={onClick}
      />
    );
  }
  const done = p.status === "COMPLETED";
  return (
    <HistoryCard
      title={p.merchantName ?? "알 수 없는 가맹점"}
      amount={won(p.amount)}
      amountClass={done ? "amt-out" : "text-slate-400 line-through"}
      detail={done ? fmt(p.completedAt) : `${fmt(p.completedAt)} · ${day(p.canceledAt)} 취소`}
      badge={done ? "완료" : "취소"}
      badgeClass={done ? "badge-ok" : "badge-bad"}
      onClick={onClick}
    />
  );
}
