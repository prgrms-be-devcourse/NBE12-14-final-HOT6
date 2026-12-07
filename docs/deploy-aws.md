# AWS 배포 가이드

EC2 1대에서 Docker로 nginx, 백엔드, 프론트엔드를 실행하고, DB는 RDS PostgreSQL을 사용합니다. 인프라는 Terraform으로 만들고, 서버 안의 구성(Docker, nginx, 인증서)은 직접 설정합니다.

```
인터넷 → [탄력적 IP] → EC2 (nginx 80/443)
                        ├─ /api, /actuator/health → backend:8080 → RDS(5432)
                        └─ 그 외 → frontend:3000
```

| 자원 | 사양 |
|---|---|
| EC2 | t3.medium 1대, Ubuntu 24.04, gp3 20GB, 스왑 2GB |
| RDS | PostgreSQL 17, db.t4g.micro (부족하면 small), gp3 20GB, 단일 AZ, 비공개 서브넷 |
| 네트워크 | VPC `10.6.0.0/16`, 공개 서브넷 1개, 비공개 서브넷 2개, NAT 없음 |
| 보안 그룹 | web-sg(80, 443은 전체, 22번은 닫음: 접속은 SSM 세션), db-sg(5432는 web-sg만) |

모든 리소스에 `Team: devcos-team06` 태그가 붙습니다. 비밀번호, 키, 상태 파일은 저장소에 올리지 않습니다. 아래의 값은 모두 예시입니다.

## 1. 사전 준비 (처음 한 번)

1. 콘솔에서 키 페어를 만들고 `.pem`을 저장소 밖(`~/.ssh/`)에 보관합니다. 이름은 `devcos-team06-key`이고 `Team` 태그를 붙입니다.
2. 콘솔에서 탄력적 IP를 할당합니다. 태그는 `Name = devcos-team06-eip`, `Team = devcos-team06`입니다. 키 페어와 탄력적 IP는 `terraform destroy`를 해도 남도록 Terraform이 아니라 콘솔에서 만들고, Terraform은 이름으로 찾아서 연결만 합니다.
3. Terraform과 AWS CLI를 설치하고, 내 터미널에서 `aws configure --profile devcos-team06`로 접속 정보를 설정합니다.
4. 루트 `.gitignore`에 `*.pem`, `*.tfstate`, `*.tfstate.*`, `.terraform/`, `*.tfvars`가 들어 있는지 확인합니다.
5. 서버 접속용으로 [Session Manager 플러그인](https://docs.aws.amazon.com/systems-manager/latest/userguide/session-manager-working-with-install-plugin.html)을 설치하고, 운영 역할로 전환하는 프로필을 만듭니다. `세션 이름`은 본인의 GitHub 아이디이고, 접속 기록에 남습니다.

```bash
aws configure set role_arn arn:aws:iam::<계정 번호>:role/devcos-team06--ops-role --profile devcos-ops
aws configure set source_profile devcos-team06 --profile devcos-ops
aws configure set role_session_name <GitHub 아이디> --profile devcos-ops
aws configure set region ap-northeast-2 --profile devcos-ops
```

## 2. 인프라 생성 (Terraform)

```bash
cd infra
cp terraform.tfvars.example terraform.tfvars   # 지금은 채울 값이 없다
read -rs -p "DB 비밀번호: " TF_VAR_db_password; export TF_VAR_db_password; echo
terraform init
terraform plan
terraform apply
```

- `plan`에서 변경과 삭제가 0개이고, 모든 리소스 이름에 `devcos-team06`이 들어 있는지 확인한 뒤 `apply`합니다. 공유 계정이므로 다른 팀 자원이 대상이 아니어야 합니다.
- RDS 생성에 10~15분이 걸립니다.
- 완료되면 `server_ip`, `ssm_command`, `db_endpoint`가 출력됩니다.
- `terraform.tfstate`는 저장소에 올리지 않고, 저장소 밖에 백업해 둡니다.
- DB 비밀번호는 `terraform apply`를 다시 실행할 때마다 같은 값으로 입력해야 합니다.

## 3. 서버 확인

```bash
aws ssm start-session --target <서버 인스턴스 ID> --profile devcos-ops   # SSH 22번은 닫혀 있다
sudo -iu ubuntu                 # 배포는 ubuntu 사용자의 홈에서 한다
cloud-init status --wait        # status: done
swapon --show                   # /swapfile 2G
docker --version
docker compose version
timeout 5 bash -c '</dev/tcp/<RDS 주소>/5432' && echo "연결 가능"
```

## 4. 앱 기동 (HTTP)

서버에서 저장소를 받고 `.env`를 작성합니다. `.env`는 서버 안에서만 작성하고 권한을 600으로 줄입니다.

```bash
git clone https://github.com/prgrms-be-devcourse/NBE12-14-final-HOT6.git
cd NBE12-14-final-HOT6
cp .env.example .env
nano .env        # SPRING_DATASOURCE_URL과 DB_PASSWORD를 실제 값으로 수정
chmod 600 .env
```

| 변수 | 설명 |
|---|---|
| `SPRING_DATASOURCE_URL` | `jdbc:postgresql://<RDS 주소>:5432/devpay` |
| `DB_PASSWORD` | Terraform에 넣은 DB 비밀번호와 같은 값 |
| `SPRING_JPA_SHOW_SQL` | 운영에서는 `false` |
| `ADMIN_EMAIL`, `ADMIN_PASSWORD`, `ADMIN_NAME`, `ADMIN_PHONE`, `ADMIN_PIN` | (선택) 최초 운영자 계정. 다섯 값이 모두 있으면 서버가 시작할 때 한 번 만든다. 회원가입과 같은 규칙이다: 비밀번호는 8~15자(영문·숫자·`!@#%^&*` 포함), 전화번호는 하이픈 없이 숫자만, PIN은 숫자 6자리다. 규칙에 어긋나면 서버가 시작되지 않는다. 같은 이메일·전화번호의 사용자가 있으면 건드리지 않고, 한 번 만든 뒤에는 `.env`에서 지워도 계정은 남는다 |

메모리가 작으므로 백엔드와 프론트를 한 번에 하나씩 빌드합니다.

```bash
docker compose -f docker-compose.prod.yml build backend
docker compose -f docker-compose.prod.yml build frontend
docker compose -f docker-compose.prod.yml up -d
docker compose -f docker-compose.prod.yml ps
```

`curl http://<탄력적 IP>/actuator/health`가 `{"status":"UP"}`이면 정상입니다.

## 5. HTTPS 적용 (DuckDNS + certbot)

1. duckdns.org에서 서브도메인을 만들고 IP를 탄력적 IP로 지정합니다. 토큰은 서버에 두지 않습니다.
2. `deploy/nginx/default.conf`의 `server_name`과 인증서 경로의 도메인이 내 도메인과 같은지 확인합니다.
3. 인증서 파일이 없으면 nginx가 시작되지 않으므로, 처음에는 443 서버 블록 없이 80번 서버 블록과 `/.well-known/acme-challenge/` 경로만 둔 설정으로 기동합니다.
4. 스테이징(연습)으로 발급해서 절차를 확인한 뒤, 삭제하고 실제 인증서를 발급합니다.

```bash
# 연습 발급
sudo docker run --rm -v /etc/letsencrypt:/etc/letsencrypt -v /var/www/certbot:/var/www/certbot \
  certbot/certbot certonly --webroot -w /var/www/certbot -d <도메인> \
  --staging --register-unsafely-without-email --agree-tos

# 연습 인증서 삭제 후 실제 발급
sudo docker run --rm -v /etc/letsencrypt:/etc/letsencrypt \
  certbot/certbot delete --cert-name <도메인> --non-interactive
sudo docker run --rm -v /etc/letsencrypt:/etc/letsencrypt -v /var/www/certbot:/var/www/certbot \
  certbot/certbot certonly --webroot -w /var/www/certbot -d <도메인> \
  --register-unsafely-without-email --agree-tos
```

5. 443 서버 블록이 들어 있는 설정으로 nginx를 다시 시작합니다.

```bash
docker compose -f docker-compose.prod.yml restart nginx
```

6. 90일마다 만료되므로 매일 새벽 3시에 갱신을 시도하도록 예약합니다. 먼저 `certbot renew --dry-run`으로 연습한 뒤 등록합니다.

```bash
(sudo crontab -l 2>/dev/null; echo '0 3 * * * docker run --rm -v /etc/letsencrypt:/etc/letsencrypt -v /var/www/certbot:/var/www/certbot certbot/certbot renew --quiet && docker exec devpay-nginx nginx -s reload') | sudo crontab -
```

인증서는 서버의 `/etc/letsencrypt`에만 보관하고 저장소에 올리지 않습니다.

## 6. 재배포

서버에서 `deploy.sh`를 실행하면 코드 받기, 빌드, 컨테이너 재시작이 한 번에 진행됩니다.

```bash
./deploy.sh <브랜치>     # 기본값은 main
```

- 확인할 때는 `./deploy.sh dev`로 `dev`를 배포하고, 최종 제출 때는 `dev`를 `main`에 머지한 뒤 인자 없이 `./deploy.sh`로 `main`을 배포합니다.
- 서버는 GitHub에 올라간 브랜치를 받아 오므로, 로컬에서 고친 내용은 push한 뒤에 배포됩니다.

### ECR 이미지로 배포 (서버에서 빌드하지 않음)

`main`에 푸시되면 GitHub Actions(`.github/workflows/image.yml`)가 이미지를 빌드해서 ECR 저장소 `devcos-team06-app`에 `backend-<커밋 앞 12자리>`, `frontend-<커밋 앞 12자리>` 태그로 올립니다. 서버는 이 이미지를 받아 실행합니다. 서버에 AWS 액세스 키는 없고, 서버 역할(읽기 전용)의 임시 자격 증명을 씁니다.

처음 한 번 준비합니다.

1. 서버에 AWS CLI를 설치합니다: `sudo snap install aws-cli --classic`
2. 서버 `.env`에 ECR 주소를 추가합니다. 값은 `terraform output ecr_registry`에서 확인하고, 저장소와 채팅에는 올리지 않습니다.
3. GitHub 저장소의 Settings > Secrets and variables > Actions > Variables에 `AWS_ROLE_ARN`(`terraform output gha_push_role_arn`), `AWS_DEPLOY_ROLE_ARN`(`terraform output gha_deploy_role_arn`), `NAVER_MAP_CLIENT_ID`(브라우저에 보이는 지도 Client ID, Secret이 아님)를 추가합니다.

```bash
./deploy-ecr.sh <커밋 앞 12자리>
```

- 기동 뒤 백엔드 헬스 체크(`UP`)와 프론트 응답을 최대 90초 확인하고, 실패하면 직전에 성공한 태그(서버의 `.deployed-tag`)로 되돌린 뒤 실패로 끝납니다. 되돌릴 때는 ECR에서 받지 않고 **서버에 남아 있는 이전 이미지**를 씁니다(ECR은 오래된 이미지를 규칙으로 지우므로 이전 이미지가 없을 수 있습니다). 서버에서 이미지를 정리(`docker image prune` 등)하면 되돌릴 수 없으니 하지 않습니다. 되돌릴 이전 태그가 없는 첫 배포이거나 되돌린 뒤에도 실패하면 `./deploy.sh`로 서버에서 직접 빌드합니다.
- 되돌릴 때는 서버에서 직접 빌드하는 `./deploy.sh`를 그대로 쓸 수 있습니다.

### 자동 배포 (GitHub Actions + SSM)

`main`에 푸시되면 테스트(CI)와 이미지 빌드까지는 자동으로 진행하고, 서버 배포는 **승인 대기**에서 멈춥니다. 승인자가 승인하면 배포 job이 OIDC로 배포 역할을 맡아 SSM 문서 `devcos-team06--deploy`를 서버에서 실행합니다. 이 문서는 커밋 앞 12자리만 받아 서버 코드를 그 커밋으로 맞춘 뒤 `./deploy-ecr.sh`를 실행합니다. 서버에 비밀 키는 없고, 배포 역할은 이 문서와 태그가 붙은 서버에만 명령을 보낼 수 있습니다.

- **승인**: Actions의 해당 실행 화면에서 **Review deployments**를 눌러 `production` 환경을 선택하고 승인합니다. 승인하기 전에는 배포되지 않으므로 `main`에 실수로 머지해도 서버는 바뀌지 않습니다. 거절하면 배포 job이 실패로 끝납니다.
- **환경 설정**(처음 한 번, 저장소 관리자): Settings > Environments > New environment, 이름은 `production`. **Required reviewers**에 승인자를 추가하고(본인 승인 가능), **Deployment branches**를 `main`만 허용합니다. 환경을 코드보다 먼저 만들어야 합니다(없으면 GitHub가 보호 규칙 없는 환경을 자동으로 만들어서 승인 단계가 생기지 않습니다).
- 배포 역할(AWS)도 이 환경에서 도는 job만 맡을 수 있습니다. 환경 이름을 바꾸면 `infra/variables.tf`의 `github_deploy_environment`도 함께 바꾸고 `apply`합니다.
- 승인을 기다리는 동안에도 다음 `main` 머지의 CI와 이미지 빌드는 바로 진행됩니다. 배포만 한 번에 하나씩 순서대로 기다리고, 대기 중에 더 새로운 배포가 오면 대기 중이던 것은 취소됩니다. 오래된 커밋의 배포 대기가 남아 있으면 승인하지 말고 **거절**한 뒤 최신 커밋의 배포를 승인합니다(오래된 것을 먼저 승인하면 옛 버전이 배포됩니다).
- 서버가 꺼진 시간(평일 18시 이후, 주말)에는 승인하지 말고 서버를 켠 뒤 승인합니다. 이미 승인했는데 서버가 꺼져 있으면 배포 job이 실패합니다. 서버가 켜진 뒤 Actions 화면에서 **Re-run failed jobs**를 누르면 이미지를 다시 빌드하지 않고 배포만 다시 실행합니다.
- 실패 알림은 GitHub Actions의 실패 메일이고, 서버의 출력은 실행 요약(Summary)에서 볼 수 있습니다.
- 서버 `.env`에 필요한 비밀 키가 없으면 새 이미지의 백엔드가 시작하지 않아 헬스 체크가 실패하고 이전 태그로 되돌아갑니다. 처음 자동 배포를 하기 전에 키를 넣습니다.
- 서버 `.env`에 필요한 비밀 키(`WITHDRAWN_DATA_KEY`, `WITHDRAWN_HASH_KEY` 등)가 없으면 새 이미지를 받아도 백엔드가 시작하지 않으므로, 키를 넣은 뒤에 배포합니다.

## 7. 접속 확인

| 확인 | 주소 | 기대 결과 |
|---|---|---|
| 헬스 체크 | `https://<도메인>/actuator/health` | `{"status":"UP"}` |
| 프론트 | `https://<도메인>/` | 메인 화면, 주소창에 자물쇠 |
| HTTP | `http://<도메인>/` | HTTPS로 자동 이동 |

## 문제 해결

| 증상 | 확인할 것 |
|---|---|
| 서버에 접속이 안 됨 | SSH(22번)는 닫혀 있으므로 SSM 세션을 씁니다. 서버가 꺼져 있으면 먼저 켭니다. `aws ssm describe-instance-information --profile devcos-ops`에서 서버가 `Online`인지, 플러그인이 설치되어 있는지(`session-manager-plugin --version`), 프로필의 세션 이름이 맞는지 확인합니다. `docker` 명령은 `ssm-user`에게 권한이 없으므로 `sudo`를 붙이거나 `sudo -iu ubuntu`로 전환합니다. |
| 백엔드가 계속 재시작됨 | `logs backend`에서 DB 연결 오류를 확인합니다. `.env`의 주소와 비밀번호, RDS 보안 그룹을 점검합니다. |
| nginx가 계속 재시작됨 | `logs nginx`의 `[emerg]` 줄을 확인합니다. 인증서 파일이 없으면 발급이 먼저 필요합니다. |
| 빌드 중 `Killed` 또는 종료 코드 137 | 메모리 부족이므로 `free -h`로 스왑이 켜져 있는지 확인하고, 빌드를 한 번에 하나씩 실행합니다. |
| 프론트의 API 호출이 실패함 | 프론트의 `BACKEND_URL`은 빌드할 때 확정되므로, 변경하면 프론트를 다시 빌드합니다. |

## 정리 (삭제)

불필요해진 자원은 중지가 아니라 삭제해야 완전히 정리됩니다. 순서는 다음과 같습니다.

1. `infra`에서 `terraform plan -destroy`로 대상이 우리 팀 리소스뿐인지 확인한 뒤 `terraform destroy`를 실행합니다. EC2, RDS(최종 스냅샷 없음), 네트워크, 보안 그룹이 삭제됩니다.
2. 콘솔에서 탄력적 IP를 해제하고, 키 페어를 삭제합니다.
3. 남은 스냅샷과 볼륨이 없는지 확인합니다.

## 알려진 사항

- 스키마는 Flyway가 `src/main/resources/db/migration`의 버전 파일로 관리합니다(#503). 서버가 시작할 때 아직 적용하지 않은 버전 파일을 실행하고, Hibernate는 `ddl-auto: validate`로 엔티티와 테이블이 맞는지만 검사합니다. 맞지 않으면 서버가 시작되지 않습니다.
- 엔티티를 바꾸거나 enum 값을 늘리면 `V2__설명.sql`처럼 새 버전 파일을 함께 추가합니다. 체크 제약(enum에 허용하는 값)도 이 파일에서 지우고 다시 만듭니다. 운영 DB를 손으로 고치지 않습니다.
- Flyway 도입 전의 운영 DB는 V1을 실행하지 않고 버전 1로 표시됩니다(`baseline-on-migrate`). 그 전에 손으로 고친 체크 제약은 아래 쿼리로 확인합니다. `docs/deploy-closure-types.sql`, `docs/deploy-notice-types.sql`은 Flyway 도입 전의 수동 스크립트라 더 이상 실행하지 않습니다.

  ```sql
  SELECT conrelid::regclass AS 테이블, conname, pg_get_constraintdef(oid) AS 규칙
  FROM pg_constraint WHERE contype = 'c' AND conname LIKE '%_check';
  ```

- nginx가 HTTPS 응답에 HSTS(1년), `X-Content-Type-Options`, `X-Frame-Options`, `Referrer-Policy` 헤더를 붙입니다. CSP는 Next.js의 인라인 스크립트와 지도 타일 때문에 설정하지 않았습니다.
- 인증(JWT)이 적용되어 있습니다. 이용자(`USER`), 점주(`OWNER`), 운영자(`ADMIN`) 역할에 따라 접근할 수 있는 경로가 나뉘고, 토큰이 없으면 401입니다. 그래도 실제 개인정보나 계좌 정보는 입력하지 않습니다.
- 운영자 API(`/api/admin`)는 nginx에서 막지 않고 백엔드의 인증(`ADMIN` 역할)에 맡깁니다. 운영자 계정은 가입으로 만들 수 없어서, 아래 "운영자 계정 만들기"의 방법으로 만듭니다.
- 운영 환경에서는 Swagger(API 명세)를 끄고, 프론트의 개발용 화면(`/dev`)도 nginx에서 막습니다. API 명세는 로컬에서 앱을 실행해 `http://localhost:8080/swagger-ui/index.html`로 확인합니다.
- 상태 파일은 로컬에 보관합니다. 팀 공유가 필요해지면 S3 버킷으로 옮깁니다.

### 운영자 계정 만들기

가입은 항상 이용자(`USER`)로만 되므로, 가입한 뒤 DB에서 역할을 바꿉니다.

1. 가입 API로 계정을 만듭니다(`POST /api/users/signup`). 비밀번호는 8~15자에 영문, 숫자, 특수문자(`!@#%^&*`)를 모두 포함하고, 전화번호는 하이픈 없이 숫자만, PIN은 6자리 숫자입니다.
2. RDS는 비공개 서브넷에 있어서 EC2에서 접속합니다. 비밀번호는 `.env`의 `DB_PASSWORD`를 프롬프트에 직접 입력합니다.

   ```bash
   docker run --rm -it postgres:17-alpine psql -h <RDS 주소> -U devpay -d devpay \
     -c "update users set role = 'ADMIN' where email = '<운영자 이메일>';"
   ```

3. 역할은 로그인할 때 토큰에 담기므로 다시 로그인합니다. 운영자는 가맹점을 등록하거나 이용자 기능(결제, 지갑)을 쓸 수 없어서, 이용자 계정과 따로 만듭니다.