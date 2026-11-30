#!/bin/bash
# ECR 에 올라간 이미지로 배포한다(서버에서 빌드하지 않는다). 사용법: ./deploy-ecr.sh <커밋 앞 12자리>
# 서버 .env 에 ECR_REGISTRY 가 있어야 한다. 서버 역할이 ECR 읽기 권한을 가지고 있다. 되돌릴 때는 ./deploy.sh 로 서버에서 직접 빌드한다.
set -euo pipefail

TAG="${1:?사용법: ./deploy-ecr.sh <커밋 앞 12자리>}"
COMPOSE="docker compose -f docker-compose.prod.yml"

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
export IMAGE_TAG="$TAG"

$COMPOSE pull backend frontend
$COMPOSE up -d

# nginx 설정 파일만 바뀐 경우에는 컨테이너가 다시 만들어지지 않으므로 설정을 다시 읽게 한다.
$COMPOSE exec -T nginx nginx -s reload

$COMPOSE ps
