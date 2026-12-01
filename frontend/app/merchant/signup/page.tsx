import SignupForm from "@/components/SignupForm";

export default function MerchantSignupPage() {
  return (
    <SignupForm audience="merchant" title="점주 회원가입" pinHref="/merchant/signup/pin" loginHref="/merchant/login"
                retentionNote="가맹점 정보는 해지 뒤 5년 동안 보관해요." />
  );
}
