"""캐시백 부하 측정용 준비. 로컬 DB에서만 실행한다.

기존 load-seed(seed.py)가 만든 계정은 건드리지 않는다. 그 점주들의 가맹점은 적립 대상이 아니라서(증빙 없이 등록)
결제해도 예산을 거치지 않는다. 여기서는 따로 적립 대상 점주·가맹점을 만들고, 운영자 계정으로 연·월 예산을 맞춘다.

  1) 적립 대상 점주·가맹점: load-cb-owner1~N@load.local (증빙을 넣어 등록하면 적립 대상으로 자동 승인된다)
  2) 연·월 예산: 이번 달 월 예산과 기본 요율을 옵션으로 맞춘다 (--annual/--monthly 를 주었을 때만)

이용자는 기존 load-seed 의 load-user*@load.local 을 그대로 쓴다(없으면 seed.py 로 먼저 만든다).
"""
import argparse
import datetime
import os
import sys

import importlib.util

HERE = os.path.dirname(os.path.abspath(__file__))


def _load(name, path):
    spec = importlib.util.spec_from_file_location(name, path)
    module = importlib.util.module_from_spec(spec)
    sys.modules[name] = module
    spec.loader.exec_module(module)
    return module


# demo-seed 와 load-seed 의 파일 이름이 둘 다 seed.py 라서 이름을 나눠 읽는다.
# load-seed/seed.py 는 `import seed` 로 demo-seed 를 가져오므로 demo-seed 를 먼저 "seed" 로 등록해 둔다.
demo = _load("seed", os.path.join(HERE, "..", "demo-seed", "seed.py"))
load = _load("load_seed", os.path.join(HERE, "seed.py"))


# 배포 서버에 만들 때의 상한(서버 담당자와 합의한 규모: 점주 2명)과 시험용으로 드러나는 가맹점 이름
REMOTE_MAX_OWNERS = 5
REMOTE_NAME_PREFIX = "부하테스트점"


def cb_owner_email(i):
    return f"load-cb-owner{i}@load.local"


def cb_owner_phone(i):
    return f"01097{i:06d}"


def seed_eligible_owners(api, count, password, pin, pool_skip, start=1, name_prefix=None):
    pool = load.candidate_pool()[pool_skip:]
    ready = 0
    for i in range(start, start + count):
        token = demo.signup_or_login(
            api, "/api/owners/signup", "/api/auth/owner/login",
            demo.owner_name(i + 80), cb_owner_email(i), cb_owner_phone(i), password, pin,
        )
        status, res = api.call("GET", "/api/merchants/me", token=token)
        if status == 200:
            ready += 1
            continue
        registered = False
        while pool and not registered:
            cand = pool.pop(0)
            name = f"{name_prefix}{i}" if name_prefix else cand["name"]
            body = {"name": name, "address": cand["address"], "revenueProof": "load-test"}
            status, res = api.call("POST", "/api/merchants", body, token=token)
            if status in (200, 201):
                registered = True
            else:
                print(f"  등록 실패 {cand['name']}: {res.get('code')} {res.get('message')}")
        if registered:
            ready += 1
        else:
            print(f"  점주 {i}: 등록할 후보가 없습니다.")
    print(f"적립 대상 점주·가맹점 {ready}/{count}곳 준비 완료 (load-cb-owner1~{count})")


def put_budget(api, admin_token, year, month, annual, monthly, base_rate):
    status, res = api.call("PUT", f"/api/admin/cashback/budget/annual/{year}", {"totalAmount": annual}, token=admin_token)
    if status != 200:
        print(f"  연 예산 실패: {status} {res.get('code')} {res.get('message')}")
        return False
    status, res = api.call(
        "PUT", f"/api/admin/cashback/budget/monthly/{year}/{month}",
        {"allocatedAmount": monthly, "baseRate": base_rate}, token=admin_token,
    )
    if status != 200:
        print(f"  월 예산 실패: {status} {res.get('code')} {res.get('message')}")
        return False
    print(f"예산 준비 완료: {year}년 총액 {annual:,}원, {month}월 배정 {monthly:,}원, 기본 요율 {base_rate}")
    return True


def main():
    parser = argparse.ArgumentParser(description="캐시백 부하 측정 준비(적립 대상 점주·예산). 로컬 DB에서만 실행한다.")
    parser.add_argument("--owners", type=int, default=None, help="적립 대상 점주 수(로컬 기본 20, 배포는 직접 지정)")
    parser.add_argument("--owner-start", type=int, default=1, help="점주 시작 번호(load-cb-owner<번호>)")
    parser.add_argument("--pool-skip", type=int, default=50, help="가맹점 후보 목록에서 건너뛸 수(기존 load-seed 점주와 겹치지 않게)")
    parser.add_argument("--annual", type=int, help="연 예산 총액(원). 주면 예산도 맞춘다")
    parser.add_argument("--monthly", type=int, help="이번 달 월 배정(원). 연 예산 총액 이하여야 한다")
    parser.add_argument("--base-rate", type=float, default=0.05, help="이번 달 기본 요율(소수 비율, 5%% = 0.05)")
    parser.add_argument("--owners-only", action="store_true", help="예산은 건드리지 않고 점주만 만든다")
    parser.add_argument("--allow-remote", metavar="HOST", help="배포 서버에 실행할 때만. 접속 호스트와 같은 값을 줘야 한다")
    parser.add_argument("--base-url", default=os.environ.get("SEED_BASE_URL", "http://localhost:8080"))
    args = parser.parse_args()

    remote = load.check_target(args.base_url, args.allow_remote)
    name_prefix = None
    owners = args.owners
    if remote:
        # 배포 서버: 점주만, 개수는 직접 지정, 예산은 건드리지 않는다, 가맹점 이름은 시험용으로
        if owners is None:
            print("배포 서버에서는 --owners 를 직접 지정해야 합니다(기본값을 쓰지 않습니다).")
            sys.exit(1)
        if not args.owners_only or args.annual is not None or args.monthly is not None:
            print("배포 서버에서는 --owners-only 만 허용하고 예산 옵션(--annual, --monthly)은 쓰지 않습니다.")
            sys.exit(1)
        if owners > REMOTE_MAX_OWNERS:
            print(f"배포 서버 상한을 넘었습니다(점주 {REMOTE_MAX_OWNERS}명). 담당자와 다시 상의하세요.")
            sys.exit(1)
        name_prefix = REMOTE_NAME_PREFIX
    elif owners is None:
        owners = 20

    api = demo.Api(args.base_url)
    password = demo.need("SEED_PASSWORD")
    pin = demo.need("SEED_PIN")
    print(f"대상 {args.base_url}: 적립 대상 점주 {owners}명({args.owner_start}번부터)" + (f", 가맹점 이름 {name_prefix}N" if name_prefix else ""))
    seed_eligible_owners(api, owners, password, pin, args.pool_skip, args.owner_start, name_prefix)

    if args.owners_only or (args.annual is None and args.monthly is None):
        return
    if args.annual is None or args.monthly is None:
        print("예산을 맞추려면 --annual 과 --monthly 를 함께 주세요.")
        sys.exit(1)
    admin_email = demo.need("ADMIN_EMAIL")
    admin_password = demo.need("ADMIN_PASSWORD")
    status, res = api.call("POST", "/api/auth/login", {"email": admin_email, "password": admin_password})
    if status != 200:
        print(f"운영자 로그인 실패: {status} {res.get('message')}")
        sys.exit(1)
    today = datetime.date.today()
    put_budget(api, res["data"]["accessToken"], today.year, today.month, args.annual, args.monthly, args.base_rate)


if __name__ == "__main__":
    main()
