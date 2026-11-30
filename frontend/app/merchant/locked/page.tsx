import LockedNotice from "@/components/LockedNotice";

export default function MerchantLockedPage() {
  return <LockedNotice resetHref="/merchant/locked/reset" loginHref="/merchant/login" loginLabel="가맹점주 로그인" />;
}
