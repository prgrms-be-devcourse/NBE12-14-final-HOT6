"use client";

import AlertDialog from "@/components/AlertDialog";

// 탈퇴하다가 간편비밀번호가 잠긴 경우의 안내. 확인을 누르면 잠금 화면으로 가고, 거기서 이메일 인증으로 풀 수 있다(그대로 두면 10분 뒤 자동 해제)
export default function WithdrawLockedDialog({ onConfirm }: { onConfirm: () => void }) {
  return (
    <AlertDialog
      title="탈퇴할 수 없어요"
      message="간편비밀번호를 5번 틀려 잠겼어요. 이메일 인증으로 풀거나 10분 뒤에 다시 시도해 주세요."
      onConfirm={onConfirm}
    />
  );
}
