"use client";

import { useEffect, useRef, useState } from "react";
import Header from "@/components/Header";
import AddressSearch from "@/components/AddressSearch";
import NaverMap, { type MapPoint } from "@/components/NaverMap";
import RevenueProofCard from "@/components/RevenueProofCard";
import { ApiError } from "@/lib/api";
import { saveCtx } from "@/lib/devContext";
import { getMyMerchant, updateMerchant } from "@/lib/endpoints";

const toPoint = (lat: number | null | undefined, lng: number | null | undefined, title: string): MapPoint | null =>
  typeof lat === "number" && typeof lng === "number" ? { lat, lng, title } : null;

type Fields = { name: string; address: string };

// 가맹점 정보 수정. 마이페이지에서 들어오고, 이름·주소·위치·적립 대상 여부만 다룬다
export default function MerchantEditPage() {
  const [editing, setEditing] = useState(false);
  const [f, setF] = useState<Fields>({ name: "", address: "" });
  const [saved, setSaved] = useState<Fields>({ name: "", address: "" }); // 서버에 저장된 값. 취소하거나 바뀐 것이 있는지 볼 때 쓴다
  const [eligible, setEligible] = useState(true);
  const [pos, setPos] = useState<MapPoint | null>(null);
  const [loaded, setLoaded] = useState(false); // 서버에서 내 가맹점을 읽었을 때만 수정할 수 있다
  const [busy, setBusy] = useState(false);
  const [msg, setMsg] = useState<{ ok: boolean; text: string } | null>(null);
  const nameRef = useRef<HTMLInputElement>(null);

  // 이름·주소·위치·적립 대상 여부를 서버에서 읽는다. 다른 화면으로 나가면 이 화면은 숨겨질 뿐 사라지지 않아서(cacheComponents),
  // 정리 단계에서 수정 상태와 안내 문구를 비우고, 다시 들어오면 이 효과가 다시 실행되어 새로 읽는다
  useEffect(() => {
    let alive = true;
    getMyMerchant()
      .then((m) => {
        if (!alive) return;
        const values = { name: m.name, address: m.address };
        setF(values);
        setSaved(values);
        setEligible(m.cashbackEligible);
        setPos(toPoint(m.latitude, m.longitude, m.name));
        setLoaded(true);
      })
      .catch((err) => {
        if (alive) setMsg({ ok: false, text: err instanceof ApiError ? err.message : "가맹점 정보를 불러오지 못했어요" });
      });
    return () => {
      alive = false;
      setEditing(false);
      setMsg(null);
    };
  }, []);

  // 커서는 수정을 직접 누른 순간에만 가맹점명 칸에 둔다. 수정 상태가 아니면 포커스를 풀어서, 저장·취소 뒤나 숨겨졌던 화면이 다시 나타날 때 커서가 남지 않게 한다
  const focusName = useRef(false);
  useEffect(() => {
    if (!editing) {
      nameRef.current?.blur();
      return;
    }
    if (focusName.current) {
      focusName.current = false;
      nameRef.current?.focus();
    }
  }, [editing]);

  const startEdit = () => {
    setMsg(null);
    focusName.current = true;
    setEditing(true);
  };
  const cancelEdit = () => {
    setF(saved);
    setMsg(null);
    setEditing(false);
  };

  // 주소가 바뀌면 서버가 새 주소로 위치를 다시 정해 응답으로 돌려준다. 바뀐 것이 없으면 요청하지 않고 수정만 끝낸다
  const save = async () => {
    const next = { name: f.name.trim(), address: f.address.trim() };
    if (next.name === saved.name && next.address === saved.address) {
      setF(saved);
      setMsg(null);
      setEditing(false);
      return;
    }
    setBusy(true);
    setMsg(null);
    try {
      const res = await updateMerchant(next);
      const values = { name: res.name, address: res.address };
      saveCtx({ merchantName: res.name, merchantAddress: res.address, eligible: res.cashbackEligible });
      setF(values);
      setSaved(values);
      setEligible(res.cashbackEligible);
      setPos(toPoint(res.latitude, res.longitude, res.name));
      setEditing(false);
      setMsg({ ok: true, text: "가맹점 정보가 수정되었어요" });
    } catch (err) {
      setMsg({ ok: false, text: err instanceof ApiError ? err.message : "알 수 없는 오류가 발생했습니다" });
    } finally {
      setBusy(false);
    }
  };

  // 읽기 전용일 때는 눌러도 커서가 놓이지 않게 한다
  const lock = "pointer-events-none bg-slate-50 text-slate-600 caret-transparent select-none";

  return (
    <>
      <Header title="가맹점 정보 수정" back="/merchant/my" />
      <div className="space-y-3 px-5 pb-5">
        <div className="card !p-3.5">
          <div className="font-semibold">{saved.name}</div>
          <span className={`badge mt-1 ${eligible ? "badge-ok" : "badge-warn"}`}>{eligible ? "적립 가능 가맹점" : "적립 제외 가맹점"}</span>
        </div>
        {loaded && !eligible && <RevenueProofCard onApproved={() => { setEligible(true); setMsg({ ok: true, text: "증빙이 제출되어 적립 가능 가맹점이 되었어요" }); }} />}
        {/* 라벨로 감싸면 라벨을 눌렀을 때 읽기 전용인 칸에도 커서가 들어가서, 일반 영역으로 둔다 */}
        <div>
          <span className="label">가맹점명</span>
          <input ref={nameRef} aria-label="가맹점명" className={`field ${editing ? "" : lock}`} readOnly={!editing} tabIndex={editing ? undefined : -1} value={f.name} onChange={(e) => setF((x) => ({ ...x, name: e.target.value }))} />
        </div>
        <div>
          <span className="label">주소</span>
          <div className="flex flex-wrap items-center gap-2">
            <input className={`field min-w-0 flex-1 ${editing ? "" : lock}`} readOnly tabIndex={-1} value={f.address} aria-label="주소" />
            {editing && <AddressSearch onSelect={(a) => setF((x) => ({ ...x, address: a }))} />}
          </div>
        </div>
        <div>
          <span className="label">위치</span>
          {pos ? <NaverMap points={[pos]} /> : <p className="note">위치가 아직 없어요.</p>}
        </div>
        {msg && <p role={msg.ok ? "status" : "alert"} className={`rounded-lg px-3 py-2 text-[13px] font-medium ${msg.ok ? "bg-emerald-50 text-emerald-800" : "bg-red-50 text-red-600"}`}>{msg.text}</p>}
        {editing
          ? <div className="flex gap-2.5"><button type="button" onClick={cancelEdit} className="btn btn-outline">취소</button><button type="button" onClick={save} disabled={busy || !f.name.trim() || !f.address.trim()} className="btn btn-primary disabled:opacity-40">{busy ? "저장 중…" : "저장"}</button></div>
          : <button type="button" onClick={startEdit} disabled={!loaded} className="btn btn-outline disabled:opacity-40">수정</button>}
      </div>
    </>
  );
}
