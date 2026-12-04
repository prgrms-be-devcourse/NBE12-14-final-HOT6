#!/usr/bin/env bash
# 사용법: bash k6/sample-cpu.sh <출력 CSV>   k6 실행 전에 뒤에서 켜고, 끝나면 kill 한다.
# 로컬 백엔드와 k6 의 누적 CPU 시간(초)을 1초마다 적는다. 두 줄의 CPU 시간 차이 / 시각 차이 = 그동안 쓴 코어 수.
set -u
out="$1"
backend_pid="$(pgrep -f Nbe1214FinalHot6Application | head -1)"
if [ -z "$backend_pid" ]; then
  echo "로컬 백엔드 프로세스를 찾지 못했습니다." >&2
  exit 1
fi

# ps 의 time 은 [시:]분:초 형식이다. 초로 바꿔 더한다.
cpu_seconds() {
  [ -z "$1" ] && { echo 0; return; }
  ps -o time= -p "$1" 2>/dev/null | awk '{n=split($1,a,":"); s=0; for(i=1;i<=n;i++) s=s*60+a[i]; t+=s} END{printf "%.2f", t}'
}

echo "epoch,backend_cpu_s,k6_cpu_s" > "$out"
while kill -0 "$backend_pid" 2>/dev/null; do
  k6_pids="$(pgrep -x k6 | paste -sd, -)"
  echo "$(perl -MTime::HiRes=time -e 'printf "%.3f", time'),$(cpu_seconds "$backend_pid"),$(cpu_seconds "$k6_pids")" >> "$out"
  sleep 1
done
