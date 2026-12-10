<div align="center">

# 💳 DevPay

### 모의 계좌로 체험하는 믿을 수 있는 지역화폐 결제

**선불 지갑 + QR 결제 + 캐시백** | 돈이 움직이는 모든 흐름의 정합성을 직접 구현하고 검증하는 모의 간편결제 서비스

**HOT6** | 프로그래머스 데브코스 백엔드 12기 14회차 최종 프로젝트

<br>

![Java](https://img.shields.io/badge/Java_25-007396?style=for-the-badge&logo=openjdk&logoColor=white)
![Spring Boot](https://img.shields.io/badge/Spring_Boot_4.1-6DB33F?style=for-the-badge&logo=springboot&logoColor=white)
![PostgreSQL](https://img.shields.io/badge/PostgreSQL_17-4169E1?style=for-the-badge&logo=postgresql&logoColor=white)
![Flyway](https://img.shields.io/badge/Flyway-CC0200?style=for-the-badge&logo=flyway&logoColor=white)
![Next.js](https://img.shields.io/badge/Next.js_16-000000?style=for-the-badge&logo=nextdotjs&logoColor=white)
![React](https://img.shields.io/badge/React_19-61DAFB?style=for-the-badge&logo=react&logoColor=black)
![TypeScript](https://img.shields.io/badge/TypeScript-3178C6?style=for-the-badge&logo=typescript&logoColor=white)
<br>
![AWS](https://img.shields.io/badge/AWS_EC2_RDS_ECR_SSM-FF9900?style=for-the-badge&logo=amazonwebservices&logoColor=white)
![Terraform](https://img.shields.io/badge/Terraform-844FBA?style=for-the-badge&logo=terraform&logoColor=white)
![Docker](https://img.shields.io/badge/Docker-2496ED?style=for-the-badge&logo=docker&logoColor=white)
![GitHub Actions](https://img.shields.io/badge/GitHub_Actions-2088FF?style=for-the-badge&logo=githubactions&logoColor=white)
![k6](https://img.shields.io/badge/k6-7D64FF?style=for-the-badge&logo=k6&logoColor=white)

<br>

[핵심 기능](#-핵심-기능) &nbsp;|&nbsp; [아키텍처](#-아키텍처) &nbsp;|&nbsp; [테스트와 측정](#-테스트와-측정) &nbsp;|&nbsp; [실행 방법](#-실행-방법) &nbsp;|&nbsp; [문서 지도](#-문서-지도) &nbsp;|&nbsp; [Backend Team](#-backend-team)

</div>

<br>

> [!NOTE]
> 실제 은행·PG 연동 없이, 가입할 때 만들어지는 **모의계좌**와 **선불 지갑(데브머니)** 으로 결제와 캐시백을 체험합니다.
> 기술 목표는 동시 요청과 중복 요청 속에서도 **잔액, 예산, 정산 금액이 틀리지 않게** 하고, 어긋나면 **매일 대사로 드러나게** 하는 것입니다.
> 정책별 최종 결정과 결정 과정은 [정책 결정 종합](docs/total-policy-decisions.md)에 있습니다.

<br>

## ✨ 핵심 기능

<table>
<tr>
<td width="50%" valign="top">

### 🧾 결제

> **같은 요청은 한 번만, 돈은 틀리지 않게**

- 멱등키로 중복 결제를 막고, 재전송에는 저장된 결과를 돌려줍니다
- 락 순서를 결제 → QR → 지갑 → 예산으로 고정하고, 락 대기 2초·트랜잭션 3초를 넘기면 실패로 응답합니다
- 결과를 모르면 같은 멱등키로 최대 30초 재조회하고, 시간 초과만으로 실패 처리하지 않습니다
- 점주는 본인 가맹점의 결제를 전액 취소할 수 있습니다

[결제 기획서](docs/plan/payment-sy-1203.md)

</td>
<td width="50%" valign="top">

### 🪙 캐시백·예산

> **예산은 1원도 초과하지 않고, 결제는 멈추지 않는다**

- 데브머니 사용분 × 접수 시각의 요율로 적립하고(1원 미만 버림), 결제 다음 날부터 3일 뒤 지급합니다
- 연 예산을 월로 배정하고, 예산은 결제 순간에 전액 아니면 0원으로 확보합니다
- 대비금(월 배정의 10%)에 닿으면 공지 후 3일 뒤 중단하고, 대비금 절반 이하면 긴급 중단합니다
- 결제 전 캐시백 미리보기, 소진 예측, 월 적립 한도 5만원

[캐시백 기획서](docs/plan/cashback-mh-1118.md)

</td>
</tr>
<tr>
<td width="50%" valign="top">

### 🔐 회원·지갑

> **돈과 개인정보를 안전하게 다룬다**

- 이용자·점주 가입과 로그인을 나누고, JWT(30분)와 리프레시 토큰(14일)을 씁니다
- 간편 비밀번호(PIN 6자리)는 5회 실패 시 10분 잠금, 이메일 인증으로 재설정합니다
- 가입 시 모의계좌(이용자 500만원, 점주 0원)를 만들고, 충전·환불은 잔액과 원장을 한 트랜잭션에서 바꿉니다
- 탈퇴 회원의 개인정보는 암호화해 분리 보관하고, 1개월 뒤 재가입을 허용합니다

[회원·지갑 기획서](docs/plan/auth-ls-1126.md)

</td>
<td width="50%" valign="top">

### 🏬 가맹점·QR·정산

> **정산은 한 번만, 어긋나면 반드시 드러난다**

- 결제마다 금액이 담긴 동적 QR(3분 만료)을 만들고, 조건부 UPDATE로 한 번만 쓰이게 합니다
- 매일 일 정산(음수는 이월), 매월 점주 모의계좌로 지급, 해지하면 해지 정산 뒤 완료합니다
- 원장 대사 11종을 매일 실행하고, 불일치는 기록만 하고 자동으로 고치지 않습니다
- 주소를 좌표로 바꿔 지도에 표시하고, 연매출 증빙을 내면 적립 대상으로 승인합니다

[가맹점·정산 기획서](docs/plan/merchant-kj-1118.md)

</td>
</tr>
</table>

### 📐 공통 원칙

- **원장은 INSERT만**: 잔액 변경은 거래 단위로 추가만 하고, 취소는 새 행으로 기록합니다.
- **서버가 정한 값만 믿는다**: 결제 금액과 가맹점은 QR에서 서버가 읽고, 요율은 서버가 처음 접수한 시각의 것을 저장합니다.
- **운영자 화면**: 캐시백 정책·예산·한도 설정과 변경 이력, 공지, 적립 통계, 정산·해지 정산·대사 수동 실행을 제공합니다.

<br>

## 🧱 아키텍처

배포 단위 하나 안에서 도메인마다 패키지를 나눈 **모놀리스**입니다. 결제 한 건은 결제, QR, 지갑, 캐시백 도메인을 한 트랜잭션에서 거칩니다.

```mermaid
flowchart LR
    U([이용자 · 점주 · 운영자]) --> F[Next.js 프론트엔드]
    F -->|/api 프록시| APP

    subgraph APP[Spring Boot 애플리케이션]
        direction TB
        PAY[payment]
        subgraph CORE[돈이 머무는 곳]
            WALLET[auth, wallet]
            CB[cashback]
            MER[merchant, qr]
        end
        subgraph BATCH[매일 도는 배치]
            SET[settlement]
            REC[reconciliation]
        end
        PAY --> CORE
        SET --> CORE
        REC -.읽기만.-> CORE
    end

    APP --> DB[(PostgreSQL 17)]
    MER -->|주소 → 좌표| MAP[네이버 지도]

    classDef core fill:#EEF2FF,stroke:#6366F1,color:#1E1B4B
    classDef batch fill:#ECFDF5,stroke:#10B981,color:#064E3B
    classDef ext fill:#FFF7ED,stroke:#F97316,color:#7C2D12
    class PAY,WALLET,CB,MER core
    class SET,REC batch
    class DB,MAP ext
```

### 🌙 매일 도는 작업

| 시각 (KST) | 작업 |
|---|---|
| 00:10 | 일 정산: 가맹점별 순매출 + 전일 이월 |
| 00:30 | 월 정산: 점주 모의계좌로 지급 |
| 00:40 | 가맹점 해지 정산 |
| 00:50 | 원장 대사 11종 |
| 30초마다 | 60초 넘게 처리 중인 결제 정리 |

캐시백 지급, 예산 마감, 중단 판정 배치의 시각은 [캐시백 기획서](docs/plan/cashback-mh-1118.md)에 있습니다.

### 🛫 배포

```mermaid
flowchart LR
    U([사용자]) --> NG[EC2 nginx<br>80 / 443]
    NG -->|/api, /actuator/health| BE[backend<br>Docker]
    NG -->|그 외| FE[frontend<br>Docker]
    BE --> RDS[(RDS PostgreSQL<br>비공개 서브넷)]
```

```mermaid
flowchart LR
    PR[PR · dev 푸시] --> CI[GitHub Actions<br>백엔드 테스트 · 프론트 lint, build]
    MAIN[main 반영] --> CI2[같은 검사]
    CI2 --> ECR[이미지 빌드 · ECR 푸시]
    ECR --> OK{팀원 승인}
    OK --> SSM[SSM으로 서버 반영<br>헬스 체크]
    SSM -.실패.-> RB[직전 이미지로 되돌리기]
```

- `main`은 CI(백엔드 테스트, 프론트 lint·build)를 통과해야 머지할 수 있습니다.
- GitHub OIDC로 AWS 역할을 맡아 배포합니다. 서버와 GitHub 어디에도 AWS 액세스 키를 저장하지 않습니다.
- SSH 22번 포트는 닫혀 있고, 서버 접속과 배포 명령은 SSM으로 합니다.
- 인프라(VPC, EC2, RDS, ECR, IAM)는 `infra/`의 Terraform으로 만듭니다. 서버는 평일 낮에만 켜 둡니다.
- 운영 스키마는 Flyway 마이그레이션으로 관리하고, Hibernate는 `validate`로 검사만 합니다.

자세한 내용은 [AWS 배포 가이드](docs/deploy-aws.md)에 있습니다.

<br>

## 🧰 기술 스택

| 구분 | 기술 |
|---|---|
| 백엔드 | Java 25, Spring Boot 4.1, Spring Security, Spring Data JPA, Spring Mail, springdoc-openapi, Gradle |
| 데이터베이스 | PostgreSQL 17, Flyway |
| 프론트엔드 | Next.js 16 (App Router), React 19, TypeScript, Tailwind CSS 4 |
| 외부 API | 네이버 지도 (주소 → 좌표 변환, 지도 표시) |
| 테스트 | JUnit 5, Spring Boot Test, datasource-proxy, k6, JaCoCo |
| 인프라 | AWS EC2, RDS, ECR, SSM, Terraform, Docker Compose, nginx, Let's Encrypt, GitHub Actions |

<br>

## 📊 테스트와 측정

기능 테스트 외에 세 가지 도구로 도메인마다 정확성과 성능을 측정했습니다.

| 도구 | 확인한 것 |
|---|---|
| 하네스 (JUnit) | 서비스를 여러 스레드로 동시에 호출하고, 라운드마다 DB로 불변 조건(잔액 = 원장 합계, 중복 정산·중복 입금 0건 등)과 교착을 확인 |
| k6 | HTTP 부하를 걸어 응답 시간(p50·p95·p99), 처리량, 업무 실패와 시스템 실패를 구분해 측정 |
| 프록시 (datasource-proxy) | 요청 한 건 안의 쿼리 수, 트랜잭션 시간, 락 대기를 측정 |

- 결과는 도메인별로 [docs/perf/result/](docs/perf/result/)에 있습니다: `payment`, `wallet`, `auth`, `cashback`, `merchant`, `settlement`, `reconciliation`.
- 측정 방법과 폴더 규칙은 [docs/perf/README.md](docs/perf/README.md), k6 사용법은 [k6/README.md](k6/README.md)에 있습니다.
- 결과는 로컬 PC 한 대에서 잰 값이며, 측정 조건은 각 결과 문서에 적었습니다.

<br>

## 💻 실행 방법

```bash
# 1. PostgreSQL
docker compose up -d

# 2. .env 만들기 (저장소에 올라가지 않음). 이미 있으면 없는 줄만 추가한다
[ -f .env ] || {
  echo "JWT_SECRET=$(openssl rand -base64 48)"
  echo "WITHDRAWN_DATA_KEY=$(openssl rand -base64 32)"
  echo "WITHDRAWN_HASH_KEY=$(openssl rand -base64 32)"
} > .env

# 3. 백엔드 (시작할 때 Flyway가 스키마를 만든다)
./gradlew bootRun

# 4. 프론트엔드, /api 요청은 localhost:8080으로 프록시
cd frontend && npm ci && npm run dev

# 5. 전체 테스트, CI와 같음 (DB가 떠 있어야 함)
./gradlew test
```

- 준비물: JDK 25, Node.js 22, Docker
- 백엔드는 `http://localhost:8080`, 프론트엔드는 `http://localhost:3000`에서 열립니다.
- Swagger UI: 백엔드를 실행한 뒤 `http://localhost:8080/swagger-ui.html`
- IntelliJ에서는 `Nbe1214FinalHot6Application`을 실행해도 됩니다. 작업 디렉터리가 프로젝트 폴더여야 `.env`를 읽습니다.

<details>
<summary>환경 변수</summary>

로컬에서는 프로젝트 폴더의 `.env` 파일에서 읽습니다(`KEY=값` 한 줄씩, 따옴표·공백 없이).

| 이름 | 설명 | 기본값 (로컬 개발용) |
|---|---|---|
| `DB_PASSWORD` | PostgreSQL 비밀번호 | `devpay1234` |
| `JWT_SECRET` | JWT 서명 키(32바이트 이상) | 없음. **필수** |
| `WITHDRAWN_DATA_KEY` | 탈퇴 회원의 개인정보 암호화 키(Base64 32바이트) | 없음. **필수**. 한 번 정한 값은 바꾸지 않습니다 |
| `WITHDRAWN_HASH_KEY` | 재가입 확인용 비교값 키(Base64 32바이트) | 없음. **필수**. 한 번 정한 값은 바꾸지 않습니다 |
| `JWT_REFRESH_COOKIE_SECURE` | 리프레시 토큰 쿠키를 HTTPS에서만 보낼지(http 로컬에서만 `false`) | `true` |
| `MAIL_USERNAME`, `MAIL_PASSWORD` | 인증 메일을 보내는 Gmail 주소와 앱 비밀번호 | 없음. 선택. 없으면 인증번호 요청만 실패합니다 |
| `NAVER_MAP_CLIENT_ID`, `NAVER_MAP_CLIENT_SECRET` | 가맹점 주소를 좌표로 바꾸는 네이버 지도 키(서버) | 없음. 선택. 없으면 위치 없이 저장합니다 |
| `NEXT_PUBLIC_NAVER_MAP_CLIENT_ID` | 지도 표시용 네이버 지도 키(프론트) | 없음. 선택 |
| `BACKEND_URL` | 프론트가 `/api`를 넘길 백엔드 주소 | `http://localhost:8080` |
| `ADMIN_EMAIL`, `ADMIN_PASSWORD`, `ADMIN_NAME`, `ADMIN_PHONE`, `ADMIN_PIN` | 서버 시작 시 최초 운영자 계정 생성 | 없음. 다섯 값이 모두 있을 때만 만듭니다 |
| `DEMO_DATA_ENABLED`, `DEMO_PASSWORD`, `DEMO_PIN` | 빈 로컬 DB에 운영자 화면 확인용 데모 데이터 생성 | `false`. [demo-data.md](docs/demo-data.md) 참고 |

필수 세 값 중 하나라도 없거나 형식이 다르면 서버가 시작되지 않습니다. 로컬 DB 접속 정보는 `localhost:5432` / DB `devpay` / 사용자 `devpay`입니다. 배포 환경의 비밀번호와 비밀키는 저장소에 커밋하지 않고 서버 환경 변수로 관리합니다.

</details>

<br>

## 📑 문서 지도

| 문서 | 내용 |
|---|---|
| [정책 결정 종합](docs/total-policy-decisions.md) | 최종 정책 결정 24개, 정책별 결정 과정, 미결 사항, 하지 않기로 한 것 |
| [기획서](docs/project-spec.md) | 기능 목록, 캐시백·예산 정책, 원장 대사, ERD |
| [역할 분담](docs/team-roles.md) | 담당 영역과 담당 간 연동 |
| 개별 기획서 | [결제](docs/plan/payment-sy-1203.md) · [캐시백](docs/plan/cashback-mh-1118.md) · [회원·지갑](docs/plan/auth-ls-1126.md) · [가맹점·QR·정산](docs/plan/merchant-kj-1118.md) |
| [AWS 배포 가이드](docs/deploy-aws.md) | 인프라 구성, 배포 절차, 서버 접속 |
| [테스트·측정](docs/perf/README.md) | 측정 방법, 폴더 규칙, [도메인별 결과](docs/perf/result/) |
| 이용 가이드 | [이용자](docs/user-guide/user-guide.html) · [점주](docs/merchant-guide/merchant-guide.html) · [운영자](docs/admin-guide/admin-guide.html) |
| [프론트엔드](frontend/README.md) | 화면 목록과 실행 방법 |

<details>
<summary>디렉터리 구조</summary>

```text
.
├── src/main/java/com/back/nbe1214finalhot6
│   ├── domain
│   │   ├── auth, wallet        # 회원·인증·지갑
│   │   ├── payment             # 결제·취소·결과 재조회
│   │   ├── cashback            # 캐시백 정책·예산·적립·지급
│   │   ├── merchant, qr        # 가맹점·동적 QR·가맹점 해지
│   │   ├── settlement          # 일·월·해지 정산
│   │   └── reconciliation      # 원장 대사 11종
│   ├── common                  # 멱등키, 공통 에러 코드, 보안·응답 설정
│   └── setting                 # 운영자 설정값과 변경 이력
├── src/main/resources/db/migration   # Flyway 마이그레이션
├── frontend/       # Next.js (App Router), 이용자·점주·운영자 화면
├── infra/          # Terraform (VPC, EC2, RDS, ECR, IAM)
├── deploy/         # nginx 설정
├── .github/        # CI, 이미지 빌드·배포 워크플로
├── k6/, scripts/   # 부하 측정 시나리오, 시연·부하용 데이터
└── docs/           # 기획서, 정책 결정, 측정 결과, 이용 가이드
```

</details>

<details>
<summary>협업 규칙</summary>

- **흐름**: 이슈 등록 → 브랜치 생성 → 커밋 → PR → 리뷰 → 머지(이슈 자동 종료)
- **브랜치**: `main`(배포·제출용, 직접 푸시 금지) ← `dev`(통합 개발) ← `타입/#이슈번호-작업요약` (예: `feat/#114-daily-settlement`)
- **커밋·PR 제목**: `타입(도메인): 내용`, PR 본문에 `Closes #이슈번호`, 코드 최대 300줄(권장 150~200줄)
- **타입**: `feat`, `fix`, `refactor`, `test`, `docs`, `chore`
- **리뷰**: 모든 팀원이 댓글을 남깁니다. 머지는 Squash and merge입니다. `main`은 CI를 통과해야 머지할 수 있습니다.
- **배포**: `main` 반영 후 서버 반영은 팀원 승인을 거칩니다.
- **코드**: Google Java Style Guide를 따릅니다. 스키마 변경은 새 Flyway 마이그레이션 파일로 넣고, 이미 적용된 파일은 고치지 않습니다.

</details>

<br>

## 🤝 Backend Team

| <img src="https://avatars.githubusercontent.com/u/82699095?v=4.png" width="100"> | <img src="https://avatars.githubusercontent.com/u/101468397?v=4.png" width="100"> | <img src="https://avatars.githubusercontent.com/u/301535913?v=4.png" width="100"> | <img src="https://avatars.githubusercontent.com/u/301535938?v=4.png" width="100"> |
| :---: | :---: | :---: | :---: |
| 김신영 | 이문환 | 이슬 | 석경진 |
| 결제 | 캐시백·예산 | 회원·지갑 | 가맹점·QR·정산·배포 |
| [![GitHub](https://img.shields.io/badge/GitHub-kimssin1991-181717?logo=github)](https://github.com/kimssin1991) | [![GitHub](https://img.shields.io/badge/GitHub-imlmhn-181717?logo=github)](https://github.com/imlmhn) | [![GitHub](https://img.shields.io/badge/GitHub-seul43-181717?logo=github)](https://github.com/seul43) | [![GitHub](https://img.shields.io/badge/GitHub-ster1046--ux-181717?logo=github)](https://github.com/ster1046-ux) |
