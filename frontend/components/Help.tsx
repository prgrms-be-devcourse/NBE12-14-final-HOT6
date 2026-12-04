"use client";

import { useLayoutEffect, useRef, type ReactNode } from "react";
import { createPortal } from "react-dom";

const GAP = 9; // 물음표와 말풍선 사이
const EDGE = 8; // 화면 좌우 끝에서 남기는 여백
const MAX_WIDTH = 300;

// 글자 옆의 물음표. 누를 때마다 같은 id 의 말풍선(HelpTip)을 열고 닫는다
export function HelpButton({ open, onClick, controls, label }: { open: boolean; onClick: () => void; controls: string; label: string }) {
  return (
    <button type="button" onClick={onClick} aria-expanded={open} aria-controls={controls} aria-label={label} className={`flex h-[18px] w-[18px] shrink-0 items-center justify-center rounded-full border border-slate-300 text-[11px] font-bold leading-none text-slate-500 ${open ? "bg-slate-100" : "bg-white"}`}>
      ?
    </button>
  );
}

// 물음표 위로 뜨는 말풍선. 화면 위에 겹쳐 띄워 주변 배치를 밀지 않고, 카드에 잘리지 않도록 body 에 그린다.
// 바깥을 누르거나 Esc 를 누르면 닫힌다
export function HelpTip({ id, open, className = "", children }: { id: string; open: boolean; className?: string; children: ReactNode }) {
  const bubble = useRef<HTMLDivElement>(null);
  const arrow = useRef<HTMLSpanElement>(null);

  useLayoutEffect(() => {
    const el = bubble.current;
    const button = document.querySelector<HTMLElement>(`[aria-controls="${CSS.escape(id)}"]`);
    if (!open || !el || !button) return;
    const place = () => {
      const at = button.getBoundingClientRect();
      // 확대한 화면(web-zoom)의 물음표면 말풍선도 같은 배율로 그린다. style 의 px 에도 배율이 곱해진다
      const zoom = at.width / button.offsetWidth || 1;
      el.style.zoom = String(zoom);
      el.style.left = "0px";
      el.style.maxWidth = `${Math.min(MAX_WIDTH, (window.innerWidth - EDGE * 2) / zoom)}px`;
      const width = el.offsetWidth * zoom;
      const center = at.left + at.width / 2;
      const left = Math.max(EDGE, Math.min(center - width / 2, window.innerWidth - EDGE - width));
      el.style.left = `${left / zoom}px`;
      el.style.bottom = `${(window.innerHeight - at.top) / zoom + GAP}px`;
      if (arrow.current) arrow.current.style.left = `${(center - left) / zoom}px`;
    };
    // 버튼을 다시 누른 것처럼 닫아, 여닫는 상태는 부른 쪽 하나로 둔다
    const onPointer = (e: PointerEvent) => {
      const target = e.target as Node;
      if (!el.contains(target) && !button.contains(target)) button.click();
    };
    const onKey = (e: KeyboardEvent) => e.key === "Escape" && button.click();
    place();
    window.addEventListener("resize", place);
    window.addEventListener("scroll", place, true);
    document.addEventListener("pointerdown", onPointer);
    document.addEventListener("keydown", onKey);
    return () => {
      window.removeEventListener("resize", place);
      window.removeEventListener("scroll", place, true);
      document.removeEventListener("pointerdown", onPointer);
      document.removeEventListener("keydown", onKey);
    };
  }, [id, open, children]);

  if (!open) return null;
  return createPortal(
    <div ref={bubble} id={id} role="note" className={`fixed z-[60] w-max rounded-xl border border-slate-300 bg-white px-3 py-2 text-left text-[11px] font-normal leading-normal text-slate-600 shadow-lg ${className} !m-0`}>
      {children}
      {/* 말풍선 꼬리: 아래 두 변만 테두리를 그려 물음표를 가리킨다 */}
      <span ref={arrow} aria-hidden className="absolute -bottom-[5px] h-2.5 w-2.5 -translate-x-1/2 rotate-45 border-b border-r border-inherit bg-white" />
    </div>,
    document.body,
  );
}
