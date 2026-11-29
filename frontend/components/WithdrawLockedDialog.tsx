"use client";

import AlertDialog from "@/components/AlertDialog";

// 탈퇴하다가 간편비밀번호가 잠긴 경우의 안내. 잠금은 10분 뒤 자동으로 풀린다. 이메일 인증 해제가 생기면 문구를 바꾼다
export default function WithdrawLockedDialog({ onConfirm }: { onConfirm: () => void }) {
  return (
    <AlertDialog
      title="탈퇴할 수 없어요"
      message="간편비밀번호를 5번 틀려 잠겼어요. 10분 뒤에 다시 시도해 주세요."
      onConfirm={onConfirm}
    />
  );
}
