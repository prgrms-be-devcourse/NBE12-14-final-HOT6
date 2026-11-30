import LockedNotice from "@/components/LockedNotice";

export default function LockedPage() {
  return <LockedNotice resetHref="/locked/reset" loginHref="/login" loginLabel="로그인" />;
}
