import SignupForm from "@/components/SignupForm";

export default function SignupPage() {
  return <SignupForm audience="user" title="회원가입" pinHref="/pin-setup" loginHref="/login" />;
}
