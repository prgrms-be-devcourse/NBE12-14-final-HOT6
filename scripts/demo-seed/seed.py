import argparse
import csv
import json
import os
import random
import re
import sys
import urllib.error
import urllib.request
import uuid

HERE = os.path.dirname(os.path.abspath(__file__))

QUOTA = {
    "서구": 22,
    "남동구": 17,
    "연수구": 15,
    "부평구": 15,
    "미추홀구": 13,
    "계양구": 8,
    "중구": 5,
    "동구": 3,
    "강화군": 2,
}
KSIC_WEIGHTS = {"561": 0.34, "562": 0.20, "472": 0.12, "477": 0.08, "478": 0.08, "856": 0.10, "559": 0.04, "960": 0.04}

EXCLUDE_NAME = re.compile(r"주식회사|\(주\)|\(재단\)|주유소|충전소|모텔|금거래소")
ROAD_NUMBER = re.compile(r"(로|길)\s?\d+(-\d+)?$")

SURNAMES = ["김", "이", "박", "최", "정", "강", "조", "윤", "장", "임"]
GIVEN = ["민준", "서연", "지후", "하윤", "도윤", "서윤", "예준", "지우", "시우", "수아", "주원", "지안", "현우", "다은", "준서"]

USER_NAMES = ["홍길동", "김영희", "박철수"]
USER_COUNT = len(USER_NAMES)
CHARGE_AMOUNT = 300_000
PAYMENT_MERCHANT_SLOTS = [0, 12, 25, 38, 51, 64, 77, 90]
PAYMENT_COUNT = 30
PAYMENT_AMOUNTS = [5_000, 8_000, 12_000, 15_000, 20_000, 35_000, 50_000]
CANCEL_PAYMENT_INDEX = 4

NAMESPACE = uuid.UUID("5a0c7b1e-8c47-4b3a-9d52-0d8f6a1c3e77")


class Api:
    def __init__(self, base):
        self.base = base.rstrip("/")

    def call(self, method, path, body=None, token=None, headers=None):
        data = json.dumps(body).encode("utf-8") if body is not None else None
        req = urllib.request.Request(self.base + path, data=data, method=method)
        req.add_header("Content-Type", "application/json")
        if token:
            req.add_header("Authorization", "Bearer " + token)
        for k, v in (headers or {}).items():
            req.add_header(k, v)
        try:
            with urllib.request.urlopen(req, timeout=30) as res:
                return res.status, json.loads(res.read().decode("utf-8") or "{}")
        except urllib.error.HTTPError as e:
            raw = e.read().decode("utf-8")
            try:
                return e.code, json.loads(raw)
            except json.JSONDecodeError:
                return e.code, {"message": raw[:200]}


def need(name):
    value = os.environ.get(name)
    if not value:
        print(f"환경 변수 {name} 가 필요합니다.")
        sys.exit(1)
    return value


def load_candidates():
    path = os.path.join(HERE, "franchises.csv")
    by_gu = {gu: [] for gu in QUOTA}
    with open(path, encoding="utf-8-sig", newline="") as f:
        for row in csv.DictReader(f):
            name = row["name"].strip()
            address = re.sub(r"\s*\(.*$", "", row["address"]).strip()
            if row["gu"] not in by_gu or EXCLUDE_NAME.search(name) or not ROAD_NUMBER.search(address):
                continue
            if len(name) > 100 or len(address) > 200:
                continue
            by_gu[row["gu"]].append({"gu": row["gu"], "ksic": row["ksic"], "name": name, "address": address})
    return by_gu


def interleave_by_category(items):
    buckets = {}
    for item in items:
        buckets.setdefault(item["ksic"], []).append(item)
    order = []
    credit = {k: 0.0 for k in buckets}
    total = len(items)
    for _ in range(total):
        for k in credit:
            credit[k] += KSIC_WEIGHTS.get(k, 0.05)
        pick = max((k for k in credit if buckets[k]), key=lambda k: credit[k], default=None)
        if pick is None:
            break
        credit[pick] -= sum(KSIC_WEIGHTS.get(k, 0.05) for k in credit)
        order.append(buckets[pick].pop(0))
    return order


def build_slots(by_gu):
    slots = []
    for gu, quota in QUOTA.items():
        queue = interleave_by_category(by_gu[gu])
        slots.append((gu, quota, queue))
    return slots


def owner_name(i):
    return SURNAMES[i % len(SURNAMES)] + GIVEN[(i * 7 + i // len(SURNAMES)) % len(GIVEN)]


def owner_email(i):
    return f"demo-owner{i:03d}@devpay-demo.kr"


def owner_phone(i):
    return f"01070{i:06d}"


def user_email(i):
    return f"demo-user{i}@devpay-demo.kr"


def user_phone(i):
    return f"01080{i:06d}"


def signup_or_login(api, path_signup, path_login, name, email, phone, password, pin):
    body = {"name": name, "email": email, "password": password, "phone": phone, "pin": pin}
    status, res = api.call("POST", path_signup, body)
    if status not in (200, 201) and res.get("code") not in ("AUTH-001", "AUTH-002"):
        raise RuntimeError(f"가입 실패 {email}: {status} {res.get('message')}")
    status, res = api.call("POST", path_login, {"email": email, "password": password})
    if status != 200:
        raise RuntimeError(f"로그인 실패 {email}: {status} {res.get('message')}")
    return res["data"]["accessToken"]


def seed_merchants(api, password, pin, slots, accounts):
    index = 0
    registered = {}
    for gu, quota, queue in slots:
        used = 0
        while used < quota:
            index += 1
            token = signup_or_login(
                api, "/api/owners/signup", "/api/auth/owner/login",
                owner_name(index), owner_email(index), owner_phone(index), password, pin,
            )
            status, res = api.call("GET", "/api/merchants/me", token=token)
            if status == 200:
                registered[index] = (token, res["data"]["name"])
                accounts.append((owner_email(index), "점주", res["data"]["name"]))
                used += 1
                continue
            done = False
            while queue and not done:
                cand = queue.pop(0)
                body = {"name": cand["name"], "address": cand["address"]}
                if index % 10 < 7:
                    body["revenueProof"] = "demo-revenue-proof.pdf"
                status, res = api.call("POST", "/api/merchants", body, token=token)
                if status in (200, 201):
                    registered[index] = (token, cand["name"])
                    accounts.append((owner_email(index), "점주", cand["name"]))
                    done = True
                elif res.get("code") == "MER-002":
                    done = True
                else:
                    print(f"  등록 실패 {cand['name']} ({cand['address']}): {res.get('code')} {res.get('message')}")
            if not done:
                print(f"{gu}: 후보가 부족해 {used}곳만 등록했습니다.")
                break
            used += 1
        print(f"{gu}: {used}/{quota}")
    return registered


def seed_users(api, password, pin, accounts):
    tokens = {}
    for i in range(1, USER_COUNT + 1):
        token = signup_or_login(
            api, "/api/users/signup", "/api/auth/login",
            USER_NAMES[i - 1], user_email(i), user_phone(i), password, pin,
        )
        key = str(uuid.uuid5(NAMESPACE, f"charge-{i}"))
        status, res = api.call(
            "POST", "/api/wallet/charges", {"amount": CHARGE_AMOUNT}, token=token, headers={"Idempotency-Key": key}
        )
        if status not in (200, 201):
            print(f"  충전 응답 {user_email(i)}: {status} {res.get('code')} {res.get('message')}")
        tokens[i] = token
        accounts.append((user_email(i), "이용자", f"충전 {CHARGE_AMOUNT:,}원"))
    return tokens


def seed_payments(api, pin, merchants, user_tokens):
    rnd = random.Random(2026)
    owner_ids = sorted(merchants)
    targets = [owner_ids[s] for s in PAYMENT_MERCHANT_SLOTS if s < len(owner_ids)]
    if not targets:
        print("결제를 만들 가맹점이 없습니다.")
        return
    spent = {i: 0 for i in user_tokens}
    done = 0
    canceled = None
    for n in range(PAYMENT_COUNT):
        user = (n % USER_COUNT) + 1
        owner = targets[n % len(targets)]
        amount = rnd.choice(PAYMENT_AMOUNTS)
        if spent[user] + amount > CHARGE_AMOUNT:
            continue
        owner_token = merchants[owner][0]
        status, res = api.call("POST", "/api/merchants/me/qr/dynamic", {"amount": amount}, token=owner_token)
        if status not in (200, 201):
            print(f"  QR 생성 실패: {status} {res.get('code')} {res.get('message')}")
            continue
        qr_token = res["data"]["token"]
        key = str(uuid.uuid5(NAMESPACE, f"pay-{n}"))
        status, res = api.call(
            "POST", "/api/payments", {"qrToken": qr_token, "cashbackUsed": 0, "pin": pin},
            token=user_tokens[user], headers={"Idempotency-Key": key},
        )
        if status not in (200, 201):
            print(f"  결제 실패: {status} {res.get('code')} {res.get('message')}")
            continue
        spent[user] += amount
        done += 1
        if n == CANCEL_PAYMENT_INDEX:
            canceled = (owner_token, res["data"]["paymentId"])
    if canceled:
        status, res = api.call("POST", f"/api/payments/{canceled[1]}/cancel", token=canceled[0])
        print(f"취소 1건: {status} {res.get('code') or '성공'}")
    print(f"결제 {done}건 완료")


def write_accounts(path, accounts, password_note):
    with open(path, "w", encoding="utf-8") as f:
        f.write("이메일\t구분\t비고\n")
        for email, kind, note in accounts:
            f.write(f"{email}\t{kind}\t{note}\n")
        f.write(f"\n비밀번호와 PIN: {password_note}\n")
    print(f"계정 목록 저장: {path}")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--stage", choices=["merchants", "users", "payments", "all"], default="all")
    parser.add_argument("--base-url", default=os.environ.get("SEED_BASE_URL", "http://localhost:8080"))
    parser.add_argument("--out", default=os.path.expanduser("~/demo-seed-accounts.txt"))
    args = parser.parse_args()

    password = need("SEED_PASSWORD")
    pin = need("SEED_PIN")
    api = Api(args.base_url)
    accounts = []

    registered = {}
    if args.stage in ("merchants", "all", "payments"):
        registered = seed_merchants(api, password, pin, build_slots(load_candidates()), accounts)
    user_tokens = {}
    if args.stage in ("users", "all", "payments"):
        user_tokens = seed_users(api, password, pin, accounts)
    if args.stage in ("payments", "all"):
        seed_payments(api, pin, registered, user_tokens)

    write_accounts(args.out, accounts, "SEED_PASSWORD, SEED_PIN 환경 변수로 실행한 값")


if __name__ == "__main__":
    main()
