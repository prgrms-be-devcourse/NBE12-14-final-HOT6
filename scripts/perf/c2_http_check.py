"""C2 공개 API 결제 전체 경로 확인(로컬 서버·로컬 측정 DB 에서만).

12월 월 예산을 SQL 로 정확한 값(적립액의 K배)에 맞춘 뒤, 이용자 N명이 동시에 결제해 적립이 기대만큼만 생기는지 본다.
환경 변수 LOAD_PASSWORD, LOAD_PIN 이 필요하다. 이용자 load-user201~, 점주 load-cb-owner1~20 이 준비돼 있어야 한다(scripts/load-seed).
"""
import os, sys, json, uuid, subprocess, threading, urllib.request
base="http://localhost:8080"; pw=os.environ["LOAD_PASSWORD"]; pin=os.environ["LOAD_PIN"]
N=30; K_NOMINAL=10; AMOUNT=10000; USER_START=201
def call(method, path, body=None, token=None, headers=None):
    h={"Content-Type":"application/json"}
    if token: h["Authorization"]="Bearer "+token
    if headers: h.update(headers)
    r=urllib.request.Request(base+path, json.dumps(body).encode() if body is not None else None, h, method=method)
    try:
        resp=urllib.request.urlopen(r); return resp.status, json.load(resp)
    except urllib.error.HTTPError as e:
        return e.code, json.load(e)
def sql(q):
    out=subprocess.run(["docker","exec","devpay-db","psql","-U","devpay","-d","devpay","-tAF","|","-c",q],capture_output=True,text=True).stdout.strip()
    return out
y,m=2026,12
# 1) 12월 월 예산을 정확한 값으로 맞춘다(로컬 측정 DB 에서만)
rate=float(sql(f"select base_rate from cashback_monthly_budget where budget_year={y} and budget_month={m}"))
earn=int(AMOUNT*rate)
alloc_needed=K_NOMINAL*earn
sql(f"update cashback_monthly_budget set allocated_amount = reserved_amount + paid_amount - carried_in_amount + carried_out_amount + {alloc_needed}, contingency_amount = {alloc_needed//10}, status='ACTIVE' where budget_year={y} and budget_month={m}")
before=sql(f"select reserved_amount from cashback_monthly_budget where budget_year={y} and budget_month={m}")
annual_before=sql(f"select reserved_amount from cashback_annual_budget where budget_year={y}")
rem=alloc_needed; line=(alloc_needed//10)*0.5; exp=0
while exp<N and rem>=earn:
    rem-=earn; exp+=1
    if rem<=line: break
print("rate",rate,"earn",earn,"alloc_needed",alloc_needed,"expected earned payments",exp)
# 2) 로그인, QR 만들기
users=[]; 
for i in range(USER_START, USER_START+N):
    s,r=call("POST","/api/auth/login",{"email":f"load-user{i}@load.local","password":pw}); users.append(r["data"]["accessToken"])
owners=[]
for i in range(1,21):
    s,r=call("POST","/api/auth/owner/login",{"email":f"load-cb-owner{i}@load.local","password":pw}); owners.append(r["data"]["accessToken"])
qrs=[]
for i in range(N):
    s,r=call("POST","/api/merchants/me/qr/dynamic",{"amount":AMOUNT},owners[i%20]); assert s==201,(s,r); qrs.append(r["data"]["token"])
# 3) 동시 결제
results=[None]*N; go=threading.Event(); ready=[]
def worker(i):
    ready.append(1); go.wait()
    results[i]=call("POST","/api/payments",{"qrToken":qrs[i],"cashbackUsed":0,"pin":pin},users[i],{"Idempotency-Key":str(uuid.uuid4())})
ths=[threading.Thread(target=worker,args=(i,)) for i in range(N)]
[t.start() for t in ths]
while len(ready)<N: pass
go.set(); [t.join() for t in ths]
status={}; earned=0; reasons={}
for s,r in results:
    d=r.get("data") or {}
    key=(s,d.get("status")); status[key]=status.get(key,0)+1
    e=d.get("cashbackEarnedAmount") or 0
    if e>0: earned+=1
    rs=d.get("cashbackExclusionReason"); reasons[rs]=reasons.get(rs,0)+1
after=int(sql(f"select reserved_amount from cashback_monthly_budget where budget_year={y} and budget_month={m}"))
annual_after=int(sql(f"select reserved_amount from cashback_annual_budget where budget_year={y}"))
st=sql(f"select status from cashback_monthly_budget where budget_year={y} and budget_month={m}")
print("HTTP status/결제상태:",status)
print("적립 있는 결제:",earned,"기대",exp,"| 제외 사유:",reasons)
print("월 예산 확보 증가:",after-int(before),"기대",exp*earn,"| 연 예산 확보 증가:",annual_after-int(annual_before),"| 월 상태:",st)
ok = all(k==(200,"COMPLETED") for k in status) and earned==exp and after-int(before)==exp*earn and annual_after-int(annual_before)==exp*earn
print("판정:", "PASS" if ok else "FAIL")
