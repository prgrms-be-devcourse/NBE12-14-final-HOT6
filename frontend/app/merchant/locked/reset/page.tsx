import PinResetForm from "@/components/PinResetForm";

export default function MerchantPinResetPage() {
  return <PinResetForm audience="merchant" lockedHref="/merchant/locked" loginHref="/merchant/login" />;
}
