import argparse
import os
import sys
import uuid

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(HERE, "..", "demo-seed"))

import seed as demo  # noqa: E402

LOAD_NAMESPACE = uuid.UUID("2c9e4d7a-3b61-4f08-8a55-9e1d7c4b6a20")
CHARGE_AMOUNT = 300_000


def user_email(i):
    return f"load-user{i}@load.local"


def owner_email(i):
    return f"load-owner{i}@load.local"


def user_phone(i):
    return f"01095{i:06d}"


def owner_phone(i):
    return f"01096{i:06d}"


def seed_users(api, count, password, pin, start=1):
    for i in range(start, start + count):
        token = demo.signup_or_login(
            api, "/api/users/signup", "/api/auth/login",
            demo.owner_name(i), user_email(i), user_phone(i), password, pin,
        )
        key = str(uuid.uuid5(LOAD_NAMESPACE, f"charge-{i}"))
        status, res = api.call(
            "POST", "/api/wallet/charges", {"amount": CHARGE_AMOUNT}, token=token, headers={"Idempotency-Key": key}
        )
        if status not in (200, 201):
            print(f"  충전 응답 {user_email(i)}: {status} {res.get('code')} {res.get('message')}")
    print(f"이용자 {start}~{start + count - 1}번 {count}명 준비 완료 (충전 {CHARGE_AMOUNT:,}원)")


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
    parser = argparse.ArgumentParser(description="부하 측정용 계정을 만든다. 로컬 DB에서만 실행한다.")
    parser.add_argument("--users", type=int, default=100)
    parser.add_argument("--user-start", type=int, default=1, help="이용자 시작 번호. 기존 계정 뒤에 이어서 만들 때 쓴다")
    parser.add_argument("--owners", type=int, default=20)
    parser.add_argument("--base-url", default=os.environ.get("SEED_BASE_URL", "http://localhost:8080"))
    args = parser.parse_args()

    if "localhost" not in args.base_url and "127.0.0.1" not in args.base_url:
        print("부하용 시드는 로컬 서버에만 실행합니다.")
        sys.exit(1)

    password = demo.need("SEED_PASSWORD")
    pin = demo.need("SEED_PIN")
    api = demo.Api(args.base_url)

    seed_owners(api, args.owners, password, pin)
    seed_users(api, args.users, password, pin, args.user_start)


if __name__ == "__main__":
    main()
