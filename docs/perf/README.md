# 성능·동시성 측정 사용법

`@Tag("perf")` 테스트는 일반 `./gradlew test`에서 빠지고 `./gradlew perfTest`로만 돈다. 결과 JSON은 `docs/perf/data/`에 쌓이고, `scripts/perf/summarize.js`가 이를 사람이 읽는 요약(`summary.md`)과 그래프로 `docs/perf/result/`에 만든다. 폴더는 같은 모양으로 맞춘다.

```
docs/perf/data/<도메인>/<묶음>/<시나리오>/        예: data/cashback/C1/C1-budget/
docs/perf/result/<도메인>/<묶음>/<시나리오>/      예: result/cashback/C1/C1-budget/
```

기존 P1~P6(`data/P1-accuracy` 처럼 도메인 폴더 없이 시나리오 바로 아래)도 그대로 읽는다.

```
측정 실행(perfTest) → docs/perf/data/<도메인>/<묶음>/<시나리오>/*.json → summarize.js → docs/perf/result/<도메인>/<묶음>/<시나리오>/summary.md
```

## 1. 준비

- Docker 의 PostgreSQL 컨테이너(`docker-compose.yml`, 컨테이너 이름 `devpay-db`)가 떠 있어야 한다. 측정 DB 는 `devpay_test`(테스트 설정)이고, 개발 DB 는 건드리지 않는다.
- 락 대기 로그 측정(`-PperfLockLog=true`)은 `docker logs devpay-db` 를 읽는다. 컨테이너 이름이 다르면 `LockWaitLog` 가 읽는 시스템 속성 `perf.dbContainer` 를 `build.gradle` 의 `perfTest` 에 `systemProperty` 로 넘겨야 한다(지금은 넘기지 않아 이름이 고정이다).
- 잠그는 행 수 측정은 `pageinspect` 확장이 필요하다(테스트가 `create extension` 을 직접 실행). 슈퍼유저여야 하므로 compose 의 `devpay` 계정이면 된다. 다른 PostgreSQL 이면 권한을 확인한다.
- 요약 스크립트는 Node 만 있으면 된다(외부 패키지 없음).

## 2. 실행

```
./gradlew perfTest                                   # 전체 (스레드 2,10,50 / 5라운드)
./gradlew perfTest --tests '*CashbackReservePerfTest*' -PperfThreads=1,10,50,100 -PperfRounds=5 -PperfRun=20261202-01
```

| 옵션 | 뜻 |
| --- | --- |
| `-PperfThreads=` | 동시 스레드 수 목록 |
| `-PperfRounds=` | 라운드 수(앞에 워밍업 1라운드가 따로 있고 결과에는 안 들어간다) |
| `-PperfRun=` | 실행 번호. 측정 실행과 진단 실행의 파일을 짝지을 때 쓴다(없으면 실행 시각) |
| `-PperfProxy=true` | **진단 실행**: 문장 계측(구간별 시간·락 보유·락 순서·쿼리 수·잠그는 행 수) |
| `-PperfLockLog=true` | **락 대기 로그 실행**: DB 서버 로그로 락 대기 시간을 직접 잰다(`-PperfLockLogMs=5` 임계값) |
| `-PperfVariant=` | 보호 장치를 뺀 실험 등의 이름(시나리오 이름에 붙는다) |

**세 가지 실행을 섞지 않는다.** 지연·처리량은 계측을 모두 끈 *측정 실행*의 값만 쓴다. 진단 실행과 락 대기 로그 실행은 지연을 키우므로 구간·락 값을 보는 용도다. 한 시나리오의 전체 자료를 얻으려면 같은 시나리오를 세 번 돈다.

```
./gradlew perfTest --tests '*CashbackReservePerfTest*' -PperfThreads=1,10,50,100 -PperfRun=20261202-01                  # 측정
./gradlew perfTest --tests '*CashbackReservePerfTest*' -PperfThreads=1,10,50,100 -PperfRun=20261202-01 -PperfProxy=true  # 진단 (같은 번호)
./gradlew perfTest --tests '*CashbackReservePerfTest*' -PperfThreads=1,10,50,100 -PperfRun=20261202-02 -PperfLockLog=true # 락 로그
```

## 3. 요약 만들기

```
node scripts/perf/summarize.js C1-budget --run 20261202-01 --lock 20261202-02 --with C1-excluded
node scripts/perf/summarize.js C1-pay-path --run 20261202-01 --lock 20261202-02 --compare C1-budget
node scripts/perf/summarize.js P1-accuracy        # 번호를 안 주면 가장 최근 실행
```

시나리오는 이름만 줘도 `data/` 아래에서 찾는다(`C1-budget` → `cashback/C1/C1-budget`). `cashback/C1/C1-budget` 처럼 경로로 줘도 된다. 결과는 같은 위치 구조로 `result/` 아래에 만들어진다.

```
```

| 옵션 | 뜻 |
| --- | --- |
| `--run` | 측정 실행 번호(기본: 가장 최근) |
| `--diag` | 진단 실행 번호(기본: 측정과 같은 번호, 없으면 가장 최근) |
| `--lock` | 락 대기 로그 실행 번호(기본: 가장 최근) |
| `--desc` | 1번 표 위에 쓸 설명 문장 |
| `--with` | 비교 시나리오. 같은 조건의 표를 더하고 그래프에 선을 더한다 |
| `--compare` | 다른 시나리오와 락 보유 시간(p50)을 나란히 비교하는 절을 더한다 |
| `--rows` | 잠그는 행 수 JSON 폴더 이름(기본: 시나리오 이름의 앞부분 + `-locked-rows`, 예 `C1-locked-rows`. 시나리오와 같은 묶음 폴더 안에서 찾는다) |
| `--data` `--out` | 입력·출력 폴더(기본 `docs/perf/data`, `docs/perf/result`) |

요약은 **측정 지표별 번호 절**로 나오고, 절 구성은 시나리오와 관계없이 항상 같다. **측정하지 않았거나 측정할 수 없는 값은 빈칸**으로 두고(0 과 다르다), 절 전체가 비면 이유를 한 줄 적는다. 그래서 시나리오끼리 같은 틀로 비교할 수 있다.

| 절 | 내용 | 필요한 자료 |
| --- | --- | --- |
| 응답 시간 · 처리량 · 오류율 · 불변 조건 · 풀 대기 스레드 수 · 락 대기 비율 · 교착 | 하네스가 한 번에 내는 값 | 측정 실행 |
| 락 대기 시간 | 2-1 DB 로그로 직접 측정, 2-2 구간 시간 차로 추정 | 락 로그 실행, 진단 실행 |
| 커넥션 풀 대기 시간 | 연결을 얻는 데 걸린 시간 | 진단 실행 |
| 구간별 소요 시간 · 트랜잭션 길이 · 요청당 쿼리 수 · 경로별 락 순서 | 한 표에 같이 | 진단 실행 |
| 락 보유 시간 | 락 순서대로 | 진단 실행 |
| 잠그는 행 수 | 커밋 직전에 잡은 행 | `*-locked-rows` 폴더 |
| 기대 한계 처리량 대 측정 처리량 | 병목 락의 1 ÷ 보유 시간 | 진단 실행(2스레드 이상 조건) |
| 비교 | `--compare` 를 준 경우 | 비교 시나리오의 진단 실행 |

빈칸이 생기는 경우: 진단·락 로그 실행을 안 했다 / 1스레드 조건이 없어 "구간 시간 차로 추정"을 못 낸다 / `recordLockedRows` 를 안 불렀다 / 1스레드는 경합이 없어 병목 락이 없다. **병목 락**은 가장 건수가 많은 락 경로에서 문장 시간(락 대기 포함)이 가장 큰 락 테이블이고, 모든 요청이 그 테이블의 같은 행을 쓸 때만 "기대 한계"로 읽는다(`summarize.js` 가 문장 계측 파일로 계산한다).

결과를 해석한 문장은 사람이 쓴다. 스크립트는 값과 표만 만든다.

## 4. 결과 파일

- `docs/perf/data/<도메인>/<묶음>/<시나리오>/<시각>-t<스레드>-r<라운드>.json`: 하네스 결과. 모든 시나리오가 같은 구조(`PerfReport`)이고, 시나리오별 값은 `checks` 안에 있다. 조건(`conditions`)에 실행 번호·계측 여부가 남는다.
- `docs/perf/data/<도메인>/<묶음>/<시나리오>/proxy-<실행>-t<N>-r<K>.json`: 진단 실행의 구간·락 보유(같은 실행 번호의 하네스 파일과 짝).
- `docs/perf/data/cashback/C1/C1-*-locked-rows/*-rows.json`: 잠그는 행 수.
- `docs/perf/result/<도메인>/<묶음>/<시나리오>/summary.md`, `threads-p50.svg`, `threads-throughput.svg`: `summarize.js` 의 출력.
- `docs/perf/data/<도메인>/<run>/measure|limit/<시각>-<label>.json`: k6 결과(하네스와 최상위 항목은 같고 `groups`, `limit`, `steps` 가 더해진다). 요약은 `node scripts/perf/summarize-k6.js <도메인>/<run>` 이 `docs/perf/result/<도메인>/<run>/summary.md` 로 만든다. 사용법과 캐시백(적립 대상) 준비는 `k6/README.md`.

## 5. 새 시나리오에 지표 붙이기 (팀원용)

기본 하네스(`PerfRounds.measure`)만 쓰면 지연(p50·p95·최대)과 불변 조건 결과가 나온다. 풀 대기·락 대기·교착·문장 계측까지 같은 키 이름으로 얻으려면 `PerfObserver` 를 쓴다. 예시는 `PaymentPathSegmentPerfTest`(결제 경로), `CashbackReservePerfTest`(`reserve`)이다.

```java
@Tag("perf")
@IntegrationTest
@Import({PerfFixture.class, StatementProxyConfig.class})        // 문장 계측(진단 실행)을 쓰려면
@TestPropertySource(properties = {
    "spring.datasource.hikari.maximum-pool-size=10",
    "spring.datasource.hikari.connection-init-sql=${perf.lockLog.init:select 1}"   // 락 로그 실행을 쓰려면
})
class MyScenarioPerfTest {

  @Autowired DataSource dataSource;
  PerfObserver observer;

  @BeforeEach void setUp() { observer = new PerfObserver(dataSource, "cashback/C1"); }   // 결과 폴더의 앞부분(<도메인>/<묶음>)

  @Test void 시나리오() {
    observer.reset();
    for (int n : PerfRounds.threads()) {
      Map<String, Object> conditions = PerfObserver.conditions(n, "amount", AMOUNT);   // threads·variant·run·proxy·lock_log 공통
      PerfRounds.measure(observer.scenario("C1-my-scenario"), "t" + n, conditions, PerfRounds.rounds(), true, TIMEOUT, env, () -> round(n));
    }
  }

  Round round(int n) {
    List<Task> tasks = ...;                         // 라운드 준비(측정 시간에 안 들어간다)
    PerfObserver.Session session = observer.begin(); // 동시 실행 직전에
    return Round.of(tasks, result -> {
      boolean ok = ...;                              // 시나리오의 불변 조건
      Map<String, Object> checks = new LinkedHashMap<>(PerfRounds.checks(ok, "completed", completed));
      checks.putAll(session.finish("MyScenario", n, result, completed));   // 공통 지표
      return checks;
    });
  }
}
```

결과 폴더는 `observer.scenario(이름)` 이 정한다(`<perf.outputDir>/cashback/C1/C1-my-scenario/`). 하네스 결과의 `scenario` 값도 이 경로(`cashback/C1/C1-my-scenario`)가 된다. 잠그는 행 수처럼 파일을 직접 쓰는 경우도 같은 폴더 아래에 쓴다.

`finish` 가 넣는 키: `throughput_rps, ms_per_req, error_rate_pct, pool_pending_max, pool_active_max, pool_size, pool_samples, lock_wait_ratio_pct, lock_wait_sample_pct, db_samples, deadlocks, top_blockers`, 락 로그 실행이면 `lock_wait_log_*`. 진단 실행이면 문장 계측 파일도 같은 번호·라벨로 저장한다(워밍업 라운드는 저장하지 않는다). 그 결과를 `summarize.js` 가 그대로 읽는다.

**잠그는 행 수**는 `observer.recordLockedRows("C1-my-scenario", "설명 문장", () -> 요청 1건 실행)` 을 부른다. 진단 실행(`-PperfProxy=true`)에서만 세고, 테이블 전체를 읽으므로 요청 1건으로 한다. 결과는 `<폴더>/C1-my-scenario-locked-rows/` 에 쌓이고 요약의 "잠그는 행 수" 절이 읽는다. 진단 실행이 아니면 아무것도 하지 않아 요약에 빈칸으로 남는다. 월 한도처럼 "처음이면 새로 만드는 행"은 요청을 한 번 미리 실행해 둔 상태에서 센다.

개별 도구(`PoolSampler`, `DbSampler`, `LockWaitLog`, `StatementCapture`, `LockedRowCounter`)를 따로 쓸 수도 있다.

주의:

- 구간은 **테이블** 단위다. JPA 가 SQL 을 flush·커밋 시점에 보내서 메서드 경계로 나눌 수 없다.
- 락 대기 로그는 임계값(5ms) 미만의 대기를 기록하지 않는다. 구간 시간의 차로 구한 추정과 함께 본다.
- 풀은 Hikari 여야 한다(`PoolSampler`, `DbSampler`).
- 값은 이 PC 에서 잰 것이다. 다른 PC 와 비교하지 않는다(`environment` 에 CPU·DB 버전이 남는다).
- 측정 도구 자체의 검증 테스트(`*SamplerTest`, `StatementProxyTest`, `LockWaitLogTest`)도 `perfTest` 로 돈다.
- 락 대기 로그는 임계값 미만의 짧은 대기를 기록하지 않아, 락 대기가 많아도 건수가 0 으로 나올 수 있다(지갑 50스레드 예). 이때는 "구간 시간 차로 추정"과 1번 표의 락 대기 비율을 같이 본다.
