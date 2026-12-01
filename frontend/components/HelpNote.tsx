"use client";

import { useId, useState, type ReactNode } from "react";
import { HelpButton, HelpTip } from "@/components/Help";

// 말풍선 안의 설명은 한 줄에 한 가지씩 적는다
export function HelpList({ items }: { items: ReactNode[] }) {
  return (
    <ul className="list-disc space-y-1 pl-4">
      {items.filter(Boolean).map((item, i) => <li key={i}>{item}</li>)}
    </ul>
  );
}

// 긴 설명은 물음표 뒤에 둔다. 누르면 물음표 위로 말풍선이 뜬다
export default function HelpNote({ label, children }: { label: string; children: ReactNode }) {
  const [open, setOpen] = useState(false);
  const id = useId();
  return (
    <>
      <HelpButton open={open} onClick={() => setOpen((v) => !v)} controls={id} label={`${label} 설명 보기`} />
      <HelpTip id={id} open={open} className="!text-xs">
        {children}
      </HelpTip>
    </>
  );
}
