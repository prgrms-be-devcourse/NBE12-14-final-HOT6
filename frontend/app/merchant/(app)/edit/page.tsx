import { redirect } from "next/navigation";

// 마이페이지를 /merchant/my 로 옮겼다. 예전 주소로 들어와도 새 마이페이지로 보낸다
export default function MerchantEditRedirect() {
  redirect("/merchant/my");
}
