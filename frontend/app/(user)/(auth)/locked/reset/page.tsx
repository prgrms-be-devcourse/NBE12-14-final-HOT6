import PinResetForm from "@/components/PinResetForm";

export default function PinResetPage() {
  return <PinResetForm audience="user" lockedHref="/locked" loginHref="/login" />;
}
