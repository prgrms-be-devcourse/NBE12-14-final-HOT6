import argparse
import os
import sys
import uuid
from urllib.parse import urlparse

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(HERE, "..", "demo-seed"))

import seed as demo  # noqa: E402

LOAD_NAMESPACE = uuid.UUID("2c9e4d7a-3b61-4f08-8a55-9e1d7c4b6a20")
CHARGE_AMOUNT = 300_000
# 배포 서버에 만들 때의 상한(서버 담당자와 합의한 규모: 이용자 10명, 이용자당 4만 원). 이 이상은 담당자와 다시 상의한다
REMOTE_MAX_USERS = 20
REMOTE_MAX_CHARGE = 50_000


def check_target(base_url, allow_remote):
    """접속 대상을 확인한다. localhost 면 False, 배포 서버면 --allow-remote 로 준 호스트가 같을 때만 True, 아니면 종료한다."""
    host = urlparse(base_url).hostname or ""
    if host in ("localhost", "127.0.0.1"):
        return False
    if allow_remote and allow_remote == host:
        return True
    print(f"부하용 시드는 로컬 서버에만 실행합니다. 배포 서버({host})는 서버 담당자의 허가를 받은 뒤 --allow-remote {host} 를 함께 주세요.")
    sys.exit(1)


def user_email(i):
    return f"load-user{i}@load.local"


def owner_email(i):
    return f"load-owner{i}@load.local"


def user_phone(i):
    return f"01095{i:06d}"


def owner_phone(i):
    return f"01096{i:06d}"


def seed_users(api, count, password, pin, start=1, charge=CHARGE_AMOUNT):
    for i in range(start, start + count):
        token = demo.signup_or_login(
            api, "/api/users/signup", "/api/auth/login",
            demo.owner_name(i), user_email(i), user_phone(i), password, pin,
        )
        key = str(uuid.uuid5(LOAD_NAMESPACE, f"charge-{i}"))
        status, res = api.call(
            "POST", "/api/wallet/charges", {"amount": charge}, token=token, headers={"Idempotency-Key": key}
        )
        if status not in (200, 201):
            print(f"  충전 응답 {user_email(i)}: {status} {res.get('code')} {res.get('message')}")
    print(f"이용자 {start}~{start + count - 1}번 {count}명 준비 완료 (충전 {charge:,}원)")


def candidate_pool():
    pool = []
    for items in demo.load_candidates().values():
        pool.extend(items)
    pool.reverse()
    return pool


def seed_owners(api, count, password, pin):
    pool = candidate_pool()
    ready = 0
    for i in range(1, count + 1):
        token = demo.signup_or_login(
            api, "/api/owners/signup", "/api/auth/owner/login",
            demo.owner_name(i + 50), owner_email(i), owner_phone(i), password, pin,
        )
        status, _ = api.call("GET", "/api/merchants/me", token=token)
        if status == 200:
            ready += 1
            continue
        registered = False
        while pool and not registered:
            cand = pool.pop(0)
            status, res = api.call(
                "POST", "/api/merchants", {"name": cand["name"], "address": cand["address"]}, token=token
            )
            if status in (200, 201):
                registered = True
            else:
                print(f"  등록 실패 {cand['name']}: {res.get('code')} {res.get('message')}")
        if registered:
            ready += 1
        else:
            print(f"  점주 {i}: 등록할 후보가 없습니다.")
    print(f"점주·가맹점 {ready}/{count}곳 준비 완료")


def main():
    parser = argparse.ArgumentParser(description="부하 측정용 계정을 만든다. 기본은 로컬 DB 전용이고, 배포 서버는 --allow-remote 로만 허용한다.")
    parser.add_argument("--users", type=int, default=None, help="이용자 수(로컬 기본 100, 배포는 직접 지정)")
    parser.add_argument("--user-start", type=int, default=1, help="이용자 시작 번호. 기존 계정 뒤에 이어서 만들 때 쓴다")
    parser.add_argument("--owners", type=int, default=20)
    parser.add_argument("--users-only", action="store_true", help="이용자만 만든다(점주는 만들지 않는다)")
    parser.add_argument("--charge", type=int, default=CHARGE_AMOUNT, help="이용자당 충전액(원)")
    parser.add_argument("--allow-remote", metavar="HOST", help="배포 서버에 실행할 때만. 접속 호스트와 같은 값을 줘야 한다")
    parser.add_argument("--base-url", default=os.environ.get("SEED_BASE_URL", "http://localhost:8080"))
    args = parser.parse_args()

    remote = check_target(args.base_url, args.allow_remote)
    users = args.users
    if remote:
        if users is None:
            print("배포 서버에서는 --users 를 직접 지정해야 합니다(기본값을 쓰지 않습니다).")
            sys.exit(1)
        if not args.users_only:
            print("배포 서버에서는 --users-only 만 허용합니다(점주는 cashback_seed.py --owners-only 로 만듭니다).")
            sys.exit(1)
        if users > REMOTE_MAX_USERS or args.charge > REMOTE_MAX_CHARGE:
            print(f"배포 서버 상한을 넘었습니다(이용자 {REMOTE_MAX_USERS}명, 충전 {REMOTE_MAX_CHARGE:,}원). 담당자와 다시 상의하세요.")
            sys.exit(1)
    elif users is None:
        users = 100

    password = demo.need("SEED_PASSWORD")
    pin = demo.need("SEED_PIN")
    api = demo.Api(args.base_url)
    print(f"대상 {args.base_url}: 이용자 {users}명({args.user_start}번부터), 충전 {args.charge:,}원" + ("" if args.users_only else f", 점주 {args.owners}명"))

    if not args.users_only:
        seed_owners(api, args.owners, password, pin)
    seed_users(api, users, password, pin, args.user_start, args.charge)


if __name__ == "__main__":
    main()
