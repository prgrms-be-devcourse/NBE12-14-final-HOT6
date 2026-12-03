#!/usr/bin/env python3
"""느린 메일 서버를 흉내 내는 로컬 전용 가짜 SMTP 서버. 메일은 어디로도 보내지 않고 내용도 남기지 않는다.

사용법: python3 k6/fake-smtp.py --delay 5
  SMTP  127.0.0.1:2525   (TLS 없음, 로그인은 아무 값이나 받는다)
  상태  http://127.0.0.1:2526/stats

--delay 는 메일 한 통을 보내는 데 걸리는 총 시간(초)이다. 응답 다섯 번(접속, EHLO, MAIL, RCPT, 본문 끝)에
나눠서 늦춘다. 한 번에 늦추면 백엔드의 응답 대기 제한(5초)에 걸려 '느린 발송'이 아니라 '발송 실패'가 되기 때문이다.
"""

import argparse
import asyncio
import json

HOST = "127.0.0.1"
DELAYED_REPLIES = 5

stats = {"delaySeconds": 0.0, "received": 0, "active": 0, "maxActive": 0}


async def handle_smtp(reader, writer):
    step = stats["delaySeconds"] / DELAYED_REPLIES

    async def reply(text, delayed=False):
        if delayed and step:
            await asyncio.sleep(step)
        writer.write((text + "\r\n").encode())
        await writer.drain()

    stats["active"] += 1
    stats["maxActive"] = max(stats["maxActive"], stats["active"])
    try:
        await reply("220 fake-smtp ready", delayed=True)
        while True:
            line = await reader.readline()
            if not line:
                break
            words = line.decode(errors="replace").strip().split()
            command = words[0].upper() if words else ""
            if command in ("EHLO", "HELO"):
                await reply("250-fake-smtp\r\n250-AUTH PLAIN LOGIN\r\n250 8BITMIME", delayed=True)
            elif command == "AUTH":
                mechanism = words[1].upper() if len(words) > 1 else ""
                if mechanism == "LOGIN":
                    if len(words) < 3:
                        await reply("334 VXNlcm5hbWU6")
                        await reader.readline()
                    await reply("334 UGFzc3dvcmQ6")
                    await reader.readline()
                elif len(words) < 3:
                    await reply("334 ")
                    await reader.readline()
                await reply("235 2.7.0 ok")
            elif command in ("MAIL", "RCPT"):
                await reply("250 2.1.0 ok", delayed=True)
            elif command == "DATA":
                await reply("354 end with .")
                while True:
                    body = await reader.readline()
                    if not body or body in (b".\r\n", b".\n"):
                        break
                await reply("250 2.0.0 queued", delayed=True)
                stats["received"] += 1
            elif command == "QUIT":
                await reply("221 2.0.0 bye")
                break
            else:
                await reply("250 2.0.0 ok")
    except (ConnectionError, asyncio.IncompleteReadError):
        pass
    finally:
        stats["active"] -= 1
        writer.close()


async def handle_stats(reader, writer):
    try:
        request = (await reader.readline()).decode(errors="replace")
        while (await reader.readline()) not in (b"\r\n", b"\n", b""):
            pass
        if request.startswith("POST /reset"):
            stats["received"] = 0
            stats["maxActive"] = stats["active"]
        body = json.dumps(stats).encode()
        head = f"HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: {len(body)}\r\nConnection: close\r\n\r\n"
        writer.write(head.encode() + body)
        await writer.drain()
    except ConnectionError:
        pass
    finally:
        writer.close()


async def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--delay", type=float, default=5.0, help="메일 한 통을 보내는 데 걸리는 총 시간(초)")
    parser.add_argument("--port", type=int, default=2525)
    parser.add_argument("--stats-port", type=int, default=2526)
    args = parser.parse_args()
    stats["delaySeconds"] = args.delay
    smtp = await asyncio.start_server(handle_smtp, HOST, args.port, backlog=512)
    http = await asyncio.start_server(handle_stats, HOST, args.stats_port)
    print(f"fake smtp {HOST}:{args.port} (지연 {args.delay}초), 상태 {HOST}:{args.stats_port}/stats", flush=True)
    async with smtp, http:
        await asyncio.gather(smtp.serve_forever(), http.serve_forever())


if __name__ == "__main__":
    try:
        asyncio.run(main())
    except KeyboardInterrupt:
        pass
