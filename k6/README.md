# k6 부하 측정

팀 공통 측정 구조에 맞춘 k6 세팅이다. 결제 시나리오(`R1-payment`)로 값이 나오는지 먼저 확인한다.

## 구조

| 위치 | 내용 |
|---|---|
| `lib/auth.js` | 이용자·점주 로그인. `setup()`에서 한 번만 하고 부하 구간에서는 토큰을 재사용한다 |
| `lib/request.js` | 환경 변수, 요청 옵션(이름 태그, 10초 시간 제한), UUID 멱등키 |
| `lib/tags.js` | 결과 분류: 완료 / 업무 실패 / 시스템 실패(5xx, 시간 초과) |
| `lib/thresholds.js` | 팀 공통 합격 기준과 표본 수 기준 |
| `lib/summary.js` | 측정·스트레스 결과 JSON 작성과 콘솔 요약 |
| `lib/limit.js` | 한계 TPS 측정용 단계 구성, 단계별 판정, 결과 JSON 작성 |
| `scenarios/` | 시나리오. 파일 이름은 run 번호(`r1-payment.js`, 한계 TPS는 `r1-payment-limit.js`) |

측정(도착률 고정) 결과는 `docs/perf/data/<도메인>/<run>/measure/`, 스트레스(이용자 수 고정) 결과는 `stress/`, 한계 TPS 결과는 `limit/`에 JSON으로 저장된다(도메인은 담당 영역 이름이며 이 시나리오는 `merchant`). 표와 그래프는 그 JSON으로 `docs/perf/result/<도메인>/<run>/`에 정리한다.

## 결과 JSON 형식

하네스(`PerfReport`)와 같은 최상위 항목을 쓴다: `scenario`, `label`, `description`, `focus`, `environment`, `conditions`, `wallMs`, `counts`, `latencyMs`, `groups`, `checks`. 파일 이름은 `<실행일시>-<label>.json`이다.

- `environment`는 `k6/run.sh`가 채운다(commit, dirty, postgresVersion, poolSize, javaVersion, cpus). 직접 `k6 run`으로 실행하면 "미기록"으로 남는다. `javaVersion`과 `cpus`는 백엔드가 아니라 `run.sh`를 실행한 PC 기준이고, `poolSize`는 설정이 없는 HikariCP 기본값(10)이다.
- 최상위 `counts`, `latencyMs`는 마지막 API(결제) 값이고, API별 값은 `groups`에 있다. 하네스에 없는 `latencyMs.p99`, `throughputRps`, `verdict`는 k6에서 더한 항목이다.
- 한계 TPS 결과는 `limit`(한계 판정, `valid`가 false면 무효 실행)과 `steps`(단계별 결과)를 더한다.
- 반복 횟수는 `-e ROUNDS=3`(기본 3), 회차는 `-e ROUND=n`으로 지정한다.

## 합격 기준

- 사용자 대기 요청 p99 3초 이하. p99는 표본 1,000건 이상, p95는 200건 이상일 때만 기록하고 미만이면 "측정하지 않음 (표본 부족)"으로 적는다. 이때 지연 판정은 최대값을 기준으로 한다.
- 시스템 실패(5xx, 시간 초과) 0건. 잔액 부족 같은 업무 실패는 따로 센다.
- 정확성(`checks.invariantsOk`)은 k6가 재지 않는다. 실행 뒤 사후 SQL과 대사로 확인한다.

## 준비 (로컬 DB 전용)

- k6를 설치한다. Mac은 `brew install k6`, Windows는 `winget install --id GrafanaLabs.k6`이다.
- 아래 명령은 bash 문법이다. Mac 기본 셸(zsh)에서는 `read -rsp`가 동작하지 않으므로 터미널에서 먼저 `bash`를 입력해 bash로 바꾼 뒤 같은 창에서 입력한다.
- 비밀번호와 PIN은 각자 로컬에서 정한다(PIN은 숫자 6자리). 시드할 때와 실행할 때 같은 값을 써야 한다.
- 점주 가맹점 등록이 주소 검색(네이버 지오코딩)을 쓰므로 로컬 백엔드에 네이버 API 키가 설정되어 있어야 한다.
- `run.sh`는 `docker exec devpay-db`로 DB 버전을 읽는다. 컨테이너 이름이 다르면 `-e PG_VERSION=...`을 직접 넘긴다.

1. 백엔드를 로컬에서 띄운다.
2. 부하용 계정을 만든다. 비밀번호와 PIN은 환경 변수로만 받는다.

```bash
read -rsp "비밀번호: " SEED_PASSWORD; echo; export SEED_PASSWORD
read -rsp "PIN(숫자 6자리): " SEED_PIN; echo; export SEED_PIN
python3 scripts/load-seed/seed.py --users 100 --owners 20
```

이용자는 `load-user1~100@load.local`(각 300,000원 충전), 점주는 `load-owner1~20@load.local`이다. 시연 계정과 이메일 도메인이 달라서 정리할 때 `load.local`만 지우면 된다.

## 실행

저장소 루트에서 실행한다. 결과 파일 경로가 루트 기준이다.

```bash
read -rsp "비밀번호: " LOAD_PASSWORD; echo; export LOAD_PASSWORD
read -rsp "PIN(숫자 6자리): " LOAD_PIN; echo; export LOAD_PIN
bash k6/run.sh k6/scenarios/r1-payment.js -e PROFILE=smoke
```

| PROFILE | 이용자 x 반복 | 용도 |
|---|---|---|
| `smoke` | 1 x 1 | 로그인과 결제 한 번이 되는지 확인 |
| `small` | 5 x 5 | 스크립트와 서버가 정상인지 확인 |
| `measure` | 도착률 50/s x 60초 (3,000건), 이용자 100명 | 본 측정. 정해진 사용량에서 합격 여부를 본다 |
| `stress` | 이용자 100명 x 30회 연속 (3,000건) | 스트레스. 최대 처리량과 그때의 응답 시간을 본다 |

두 방식의 차이는 다음과 같다.

- `measure`는 응답이 느려도 정해진 속도로 새 요청을 계속 시작한다. 서버가 목표 속도를 감당하지 못하면 요청이 밀려 지연이 늘거나, VU가 모자라 시작하지 못한 요청(`dropped_iterations`)이 생긴다. 시작하지 못한 요청이 0건이어야 합격이다.
- `stress`는 이용자가 응답을 받은 뒤에 다음 요청을 보내므로, 서버가 느려지면 요청 수도 함께 줄어든다. 그래서 목표를 못 채운 서버도 지연만 보면 통과할 수 있다.

같은 조건을 3회 이상 반복하고 `-e ROUND=2`처럼 회차를 지정한다. 다른 값은 `BASE_URL`(기본 `http://localhost:8080`), `OWNERS`(기본 20), `USER_START`(이용자 시작 번호, 기본 1), `AMOUNT`(결제 금액 고정, 기본은 1,000~5,000원 순환)로 바꾼다.

```bash
bash k6/run.sh k6/scenarios/r1-payment.js -e PROFILE=measure -e AMOUNT=10 -e USER_START=601 -e ROUND=1
```

3,000건 결제가 나가므로 이용자는 회차마다 잔액이 줄어든다. 반복 측정은 `AMOUNT=10`처럼 작은 금액으로 고정하고, 잔액이 부족해지면 `seed.py --user-start`로 새 이용자를 만들어 `USER_START`를 바꾼다.

## 한계 TPS 측정 (`r1-payment-limit.js`)

도착률(초당 요청 수)을 20/s부터 20/s씩, 단계당 30초로 올린다. 기본값은 20~200/s 10단계이며 결제는 약 33,000건이 나가므로 이용자 계정을 따로 만든다(본 측정용 1~100번과 분리).

```bash
python3 scripts/load-seed/seed.py --users 500 --user-start 101 --owners 20
read -rsp "비밀번호: " LOAD_PASSWORD; echo; export LOAD_PASSWORD
read -rsp "PIN(숫자 6자리): " LOAD_PIN; echo; export LOAD_PIN
bash k6/run.sh k6/scenarios/r1-payment-limit.js
```

- 한계 TPS는 아래 기준을 처음 넘는 단계의 바로 앞 단계의 목표 도착률이다.
  - 단계별 p99 3초 이하(표본 1,000건 미만이면 최대값 기준)
  - 시스템 실패 0건
  - 계획한 도착 건수의 95% 이상이 실제로 시작됨
- 시스템 실패가 한 건이라도 나오면 실행을 중단한다. 그 단계는 기준 초과로 판정한다.
- 환경 변수: `USERS`(기본 500), `USER_START`(기본 101), `RAMP_START`(20), `RAMP_STEP`(20), `RAMP_COUNT`(10), `STEP_SEC`(30), `ROUND`, `AMOUNT`(결제 금액 고정, 기본은 1,000~5,000원 순환). 반복 측정은 `-e AMOUNT=1000`으로 고정하면 잔액이 덜 들고 조건도 같아진다.
- 한계값은 실행한 PC 기준이다. 같은 PC, 같은 커밋, 같은 조건에서 3회 반복해 중앙값 [최소~최대]로 적는다.
- 이용자 100명이 쓴 계정(1~100번)은 잔액이 줄었으므로 재사용하지 않는다.

## 결제 도메인 시나리오 (`p1-payment.js`)

결제 담당(`payment`)의 `P1-throughput`이다. 흐름(QR 생성 → 결제)과 라이브러리는 `r1-payment.js`와 같고 차이는 아래와 같다.

| 항목 | `r1-payment.js` (merchant) | `p1-payment.js` (payment) |
|---|---|---|
| 점주·가맹점 | 20 (`OWNERS`) | 1 (`OWNERS` 기본 1) |
| 결제 금액 | 1,000~5,000원 순환 | 1,000원 고정 (`AMOUNT`). 개선 전후를 같은 조건으로 비교하려고 고정한다 |
| 정확성 | 측정하지 않음 | 실행 뒤 이용자별 원장 대사로 `checks.invariantsOk`를 채운다 (`lib/ledger.js`) |
| 결과 위치 | `docs/perf/data/merchant/R1-payment/{measure,stress}/` | `docs/perf/data/payment/P1-throughput/{measure,stress}/` |

```bash
bash k6/run.sh k6/scenarios/p1-payment.js -e PROFILE=measure -e ROUND=1
```

### 프로필 (측정 실행, 스트레스 실행)

| PROFILE | 방식 | 내용 | 답하는 질문 |
|---|---|---|---|
| `smoke` | 닫힌 모델 | 1명 x 1건 | 로그인과 결제 한 번이 되는지 |
| `small` | 닫힌 모델 | 5명 x 5건 | 스크립트와 서버가 정상인지 |
| `measure` | **열린 모델** (`constant-arrival-rate`) | 초당 50건을 60초(총 3,000건), 이용자 100명이 돌아가며 요청 | 정해진 사용량에서 p99 3초 이하를 지키는가 (**본 측정**) |
| `stress` | 닫힌 모델 (`per-vu-iterations`) | 100명이 응답을 받으면 바로 다음 요청, 30건씩 | 동시 100명일 때 최대 처리량은 얼마인가 |

- 닫힌 모델은 서버가 느려지면 요청 수도 함께 줄어 지연이 덜 드러난다. `measure`는 응답과 상관없이 정해진 속도로 새 요청을 시작하므로, 서버가 감당하지 못하면 지연이 늘거나 시작하지 못한 요청(`dropped_iterations`)으로 드러난다. 순간 몰림이나 재시도는 반영하지 못한다(요청이 고르게 들어온다).
- 이전의 `full`은 `stress`로 이름을 바꿨다(#421). 이전 이름을 주면 오류로 멈춘다. 한계 TPS 측정은 `r1-payment-limit.js`가 맡는다.
- 한 번에 시작하는 요청은 계획(초당 건수 x 초)보다 1건 많을 수 있다. k6가 시작 시각의 한 건을 더 내보내기 때문이며, 이용자별 잔액 대사에는 영향이 없다.
- `USERS`, `ARRIVAL_RATE`, `DURATION_SEC`, `MAX_VUS`(기본은 이용자 수의 2배, `r1-payment.js`와 같다)로 `measure` 조건을 바꿀 수 있지만 동작 확인용이다. 정식 측정은 기본값으로 하고, 바꾼 값은 결과 `conditions`에 남는다. `USER_START`는 이용자 시작 번호(기본 1)다.
- 결과 label은 `measure`가 `a50x60-r1`(속도 x 시간), `stress`가 `u100x30-r1`이다(`r1-payment.js`와 같은 규칙). 요약이 label로 묶으므로 두 방식이 한 표에 섞이지 않는다. smoke, small 결과는 저장소에 올리지 않는 `build/k6-practice/P1-throughput/`에 남는다.

### 결과의 합격 판정

최상위 `verdict`에 종합(`passed`)과 항목별 판정이 남고, 콘솔에도 같은 줄이 나온다. 공통 라이브러리가 지연, 시스템 실패, 시작하지 못한 요청으로 정한 `passed`에 이 시나리오가 원장 대사를 더해 다시 정한다.

| 항목 | 기준 |
|---|---|
| `latencyOk` | API별 p99 3초 이하 (표본이 모자라면 최대값 기준) |
| `systemFailOk` | 시스템 실패(5xx, 시간 초과) 0건 |
| `allStartedOk` | (`measure`만) 시작하지 못한 요청 `dropped_iterations` 0건. 닫힌 모델은 "해당 없음" |
| `ledgerOk` | 원장 대사 일치 (`checks.invariantsOk`) |

지연, 시스템 실패, 시작하지 못한 요청, 잔액이 어긋난 이용자 중 하나라도 기준을 넘으면 k6가 종료 코드 99로 끝난다. 시작하지 못한 요청 수는 `load.droppedIterations`에 있다. 서버가 센 완료 수와 k6가 센 완료 수만 다른 경우는 종료 코드에 반영되지 않고 `checks.invariantsOk`와 `verdict.passed`가 false로 남는다.

- 서버가 시간 제한으로 끊은 결제 응답은 `checks.payTimeouts`에 따로 센다. 락 대기 초과(`PAY-005`, 503)는 공통 분류에서 시스템 실패에, 처리 시간 초과(`PAY-004`, 408)는 업무 실패에 이미 들어 있는 건수라서, 어느 쪽 때문에 실패했는지 알려면 이 값을 본다. 시간 제한이 없던 개선 전 서버는 0이다.

- 계정은 위 "준비"의 시드 스크립트로 만든다(점주는 1번 한 명만 쓴다). 이용자는 각자 30만 원이 충전돼 있고 한 번 실행에 30,000원(1,000원 x 30건)을 쓴다. 잔액이 모자라면 시작 전에 멈춘다.
- 원장 대사는 시작 전과 끝난 뒤의 지갑 잔액과 완료 결제 수를 API로 읽어 "잔액 감소 = 완료 결제 수 × 금액"과 "서버가 센 완료 수 = k6가 본 완료 수"를 확인한다. 잔액이 어긋난 이용자가 있으면 k6가 실패(종료 코드 99)하고, 완료 수만 다르면 `checks.invariantsOk`와 `verdict.passed`가 false로 남는다. 부하용 계정을 실행 중에 다른 곳에서 쓰지 않는다는 전제다.
- 예열은 `-e ROUND=0`으로 한 번 돌리고 표에서 뺀다.
- 결과 폴더(`measure/`, `stress/`)는 k6가 만들어 주지 않아 미리 있어야 한다(`.gitkeep`). 연습 실행(smoke, small) 폴더는 `run.sh`가 만든다.

## 지킬 것

- 쓰기 부하는 로컬 DB에서만 건다. 배포 서버에는 걸지 않는다(시드 스크립트도 localhost가 아니면 멈춘다).
- 측정 실행과 진단 실행의 숫자를 섞지 않는다. 진단 실행 결과는 `diag/`에 둔다.
- 개선 전후는 같은 PC, 같은 커밋, 같은 부하 조건에서만 비교한다.
- 비밀번호와 PIN은 저장소에 올리지 않는다.
