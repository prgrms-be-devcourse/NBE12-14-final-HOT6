#!/bin/bash
# ECR 에 올라간 이미지로 배포한다(서버에서 빌드하지 않는다). 사용법: ./deploy-ecr.sh <커밋 앞 12자리>
# 서버 .env 에 ECR_REGISTRY 가 있어야 한다. 서버 역할이 ECR 읽기 권한을 가지고 있다.
# 기동 뒤 헬스 체크가 실패하면 직전에 성공한 태그(.deployed-tag)로 되돌리고 실패(종료 코드 1)로 끝낸다.
# 되돌릴 수 없는 첫 배포이거나 문제가 계속되면 ./deploy.sh 로 서버에서 직접 빌드한다.
set -euo pipefail

TAG="${1:?사용법: ./deploy-ecr.sh <커밋 앞 12자리>}"
COMPOSE="docker compose -f docker-compose.prod.yml"
STATE_FILE=".deployed-tag"
HEALTH_RETRIES=18   # 5초 간격으로 최대 90초. 기동 직후 20~30초는 502 가 나올 수 있다
HEALTH_INTERVAL=5

cd "$(dirname "$0")"

REGISTRY="$(grep -E '^ECR_REGISTRY=' .env | head -n 1 | cut -d= -f2-)"
if [ -z "$REGISTRY" ]; then
  echo ".env 에 ECR_REGISTRY 가 없습니다" >&2
  exit 1
fi
if ! command -v aws > /dev/null; then
  echo "aws CLI 가 없습니다. sudo snap install aws-cli --classic 으로 설치하세요" >&2
  exit 1
fi

# 서버 역할(인스턴스 프로파일)의 임시 자격 증명으로 로그인한다. 저장된 키는 없다.
aws ecr get-login-password --region ap-northeast-2 | docker login --username AWS --password-stdin "$REGISTRY"

export ECR_REGISTRY="$REGISTRY"

# 두 번째 인자가 local 이면 ECR 에서 받지 않고 서버에 있는 이미지로 기동한다(되돌릴 때 쓴다)
deploy_tag() {
  export IMAGE_TAG="$1"
  echo "== ${IMAGE_TAG} 배포"
  if [ "${2:-pull}" = "local" ]; then
    # ECR 은 오래된 이미지를 수명 주기 규칙으로 지우므로, 이전 이미지가 ECR 에 없을 수 있다. 서버에 남은 이미지를 쓴다
    $COMPOSE up -d --pull never
  else
    $COMPOSE pull backend frontend
    $COMPOSE up -d
  fi
  # nginx 설정 파일만 바뀐 경우에는 컨테이너가 다시 만들어지지 않으므로 설정을 다시 읽게 한다.
  $COMPOSE exec -T nginx nginx -s reload
}

# compose 네트워크 안에서 백엔드의 헬스 체크와 프론트의 응답을 확인한다
healthy() {
  local i
  for i in $(seq 1 "$HEALTH_RETRIES"); do
    if $COMPOSE exec -T nginx wget -qO- http://backend:8080/actuator/health 2> /dev/null | grep -q '"status":"UP"' \
      && $COMPOSE exec -T nginx wget -q --spider http://frontend:3000/ 2> /dev/null; then
      return 0
    fi
    echo "헬스 체크 대기 (${i}/${HEALTH_RETRIES})"
    sleep "$HEALTH_INTERVAL"
  done
  return 1
}

PREVIOUS="$(cat "$STATE_FILE" 2> /dev/null || true)"

deploy_tag "$TAG"
if healthy; then
  echo "$TAG" > "$STATE_FILE"
  $COMPOSE ps
  echo "== 배포 성공: ${TAG}"
  exit 0
fi

echo "== 헬스 체크 실패: ${TAG}" >&2
$COMPOSE logs backend --tail 40 >&2 || true

if [ -n "$PREVIOUS" ] && [ "$PREVIOUS" != "$TAG" ]; then
  echo "== 이전 태그(${PREVIOUS})로 되돌립니다(서버에 있는 이미지 사용)" >&2
  if deploy_tag "$PREVIOUS" local && healthy; then
    echo "== 되돌렸습니다: ${PREVIOUS}. 이번 배포(${TAG})는 실패입니다" >&2
  else
    echo "== 되돌리지 못했습니다(이전 이미지가 서버에 없거나 헬스 체크가 실패). 서버가 실패한 버전일 수 있으니 직접 확인하세요(./deploy.sh 로 직접 빌드할 수 있습니다)" >&2
  fi
else
  echo "== 되돌릴 이전 태그가 없습니다. 서버에서 직접 확인하세요" >&2
fi
exit 1
