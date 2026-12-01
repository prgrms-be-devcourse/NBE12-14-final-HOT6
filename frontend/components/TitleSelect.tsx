// 카드 제목 자리에서 연도·달을 고른다. 제목처럼 보이고 오른쪽의 화살표로 선택 목록이 열린다
export default function TitleSelect({ label, value, options, onChange }: { label: string; value: number; options: { value: number; text: string }[]; onChange: (value: number) => void }) {
  return (
    <select
      aria-label={label}
      value={value}
      onChange={(e) => onChange(Number(e.target.value))}
      className="-ml-1 w-fit cursor-pointer rounded-md bg-transparent py-0.5 pl-1 pr-1 text-lg font-bold hover:bg-slate-100"
    >
      {options.map((o) => <option key={o.value} value={o.value}>{o.text}</option>)}
    </select>
  );
}
