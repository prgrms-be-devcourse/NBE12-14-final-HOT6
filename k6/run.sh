#!/usr/bin/env bash
# 사용법: k6/run.sh <시나리오 파일> [k6 옵션...]
#   예) k6/run.sh k6/scenarios/m1-payment.js -e PROFILE=measure -e ROUND=1
# 결과 JSON의 environment 항목(하네스와 같은 항목)을 채워서 k6를 실행한다. 저장소 루트에서 실행한다.
set -euo pipefail

scenario="$1"
shift

commit="$(git rev-parse --short HEAD)"
if [ -n "$(git status --porcelain -- src build.gradle build.gradle.kts 2>/dev/null)" ]; then
  dirty=true
else
  dirty=false
fi

pg_version="$(docker exec devpay-db psql -U devpay -d devpay -tAc 'show server_version' 2>/dev/null | tr -d '\r' || true)"
java_version="$(java -version 2>&1 | head -1 | sed -E 's/.*"([^"]+)".*/\1/' || true)"
# Windows는 NUMBER_OF_PROCESSORS, Linux는 nproc, Mac은 sysctl로 코어 수를 읽는다.
cpus="${NUMBER_OF_PROCESSORS:-$(nproc 2>/dev/null || sysctl -n hw.ncpu 2>/dev/null || echo '')}"
# 백엔드에 커넥션 풀 설정이 없어 HikariCP 기본값(10)이다. 설정을 바꿨다면 POOL_SIZE로 덮어쓴다.
pool_size="${POOL_SIZE:-10}"

# k6는 결과 파일의 폴더를 만들지 못한다. git에 올리지 않는 연습 실행(smoke, small) 결과 폴더를 미리 만든다.
mkdir -p build/k6-practice/M1-payment build/k6-practice/P1-throughput build/k6-practice/C1-payment-cashback build/k6-practice/WK1-wallet-mixed build/k6-practice/WK2-wallet-hot build/k6-practice/WK3-wallet-home build/k6-practice/AU1-login build/k6-practice/Q1-qr
mkdir -p docs/perf/data/wallet/WK/WK3-wallet-home/measure docs/perf/data/wallet/WK/WK3-wallet-home/stress docs/perf/data/wallet/WK/WK3-wallet-home/limit
mkdir -p docs/perf/data/auth/AU/AU1-login/measure docs/perf/data/auth/AU/AU1-login/stress docs/perf/data/auth/AU/AU1-login/limit
mkdir -p build/k6-practice/AU2-mail-slow docs/perf/data/auth/AU/AU2-mail-slow/measure
mkdir -p build/k6-practice/D1-deploy-payment build/k6-practice/D2-deploy-read build/k6-practice/D3-deploy-sse
mkdir -p docs/perf/data/qr/Q1/Q1-qr/measure docs/perf/data/qr/Q1/Q1-qr/stress docs/perf/data/reconciliation/R4/R4-consistency/after

exec k6 run \
  -e COMMIT="$commit" \
  -e DIRTY="$dirty" \
  -e PG_VERSION="$pg_version" \
  -e JAVA_VERSION="$java_version" \
  -e CPUS="$cpus" \
  -e POOL_SIZE="$pool_size" \
  "$@" "$scenario"
