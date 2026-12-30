"""Closed-loop HTTP draw benchmark. Only writes to local growth_bench_* databases."""
import argparse
import collections
import concurrent.futures
import http.client
import json
import math
import os
import secrets
import threading
import time

import pymysql
import redis


def shard(user):
    h = 0
    for ch in user:
        h = (31 * h + ord(ch)) & 0xffffffff
    return 1 + (((h ^ (h >> 16)) & 7) >> 2)


def seed(db, cache, activity, count, units):
    meta = db[0]
    meta.execute("insert into activity values(%s,'2025-01-01','2099-01-01',10,3,30,300,1000)", activity)
    meta.execute("insert into activity_pool values(%s,1,'TABLE')", activity)
    meta.execute("insert into pool_rule values(%s,1,'BLACKLIST',0,null),(%s,2,'DEFAULT',0,1)",
                 (activity, activity))
    meta.execute("insert into activity_award values(%s,%s,3,%s,%s,1),(%s,%s,1,-1,-1,null)",
                 (activity, activity, units, units, -activity, activity))
    meta.execute("insert into rule_node values(%s,1,'STOCK',0,null,2),(%s,2,'FALLBACK',%s,null,null)",
                 (activity, activity, -activity))
    meta.execute("insert into pool_award values(%s,1,%s,1)", (activity, activity))
    if not cache.set("{bench}:left:" + str(activity), units, nx=True):
        raise RuntimeError("unexpected existing inventory")
    users = [f"b{activity}-{i}" for i in range(count)]
    for number in (1, 2):
        rows = [(u,) for u in users if shard(u) == number]
        if rows:
            db[number].executemany("insert into wallet values(%s,0,false)", rows)
            db[number].executemany(
                "insert into account values(%s,%s,1,0,0,CURRENT_DATE,0,'0000-00',0)",
                [(u, activity) for u, in rows])
    return users


def drive(users, activity, args, requests):
    barrier = threading.Barrier(args.threads + 1)

    def worker(index):
        conn = http.client.HTTPConnection("127.0.0.1", args.port, timeout=15)
        samples = []
        barrier.wait(timeout=30)
        for i in range(index, requests, args.threads):
            user = users[i % len(users)]
            start = time.perf_counter_ns()
            try:
                conn.request("POST", f"/activities/{activity}/users/{user}/draw",
                             headers={"Idempotency-Key": "once"})
                response = conn.getresponse()
                body = response.read()
                elapsed = time.perf_counter_ns() - start
                result = json.loads(body) if response.status == 200 else {}
                samples.append((elapsed, str(response.status), user, result.get("orderId"), result.get("prize")))
            except (OSError, http.client.HTTPException, ValueError) as exc:
                samples.append((time.perf_counter_ns() - start, type(exc).__name__, user, None, None))
                conn.close()
        conn.close()
        return samples

    with concurrent.futures.ThreadPoolExecutor(max_workers=args.threads) as pool:
        jobs = [pool.submit(worker, i) for i in range(args.threads)]
        start = time.perf_counter()
        barrier.wait(timeout=30)
        records = [r for job in jobs for r in job.result()]
        end = time.perf_counter()
    timings = sorted(r[0] for r in records)
    status = collections.Counter(r[1] for r in records)
    info = dict(status=status, seconds=round(end-start, 3), ok_rps=round(status["200"]/(end-start), 2))
    for pct in (50, 95, 99):
        info[f"p{pct}_ms"] = round(timings[math.ceil(requests*pct/100)-1]/1e6, 2)
    return records, end, info


def scalar(cursor, sql, param):
    cursor.execute(sql, param)
    return cursor.fetchone()[0]


def verify(db, cache, activity, results, units, end):
    # Probe both independent async paths. Do not count a broker ACK as a paid prize.
    paid_at = stock_at = None
    while time.perf_counter() - end < 180:
        if paid_at is None:
            paid = sum(scalar(cur, "select count(*) from ledger where activity_id=%s and kind='AWARD'",
                              activity) for cur in db[1:])
            if paid == len(results):
                paid_at = time.perf_counter() - end
        if stock_at is None and scalar(db[0], "select remaining from activity_award where id=%s",
                                       activity) == 0 and not cache.zcard("{bench}:due"):
            stock_at = time.perf_counter() - end
        if paid_at is not None and stock_at is not None:
            break
        time.sleep(.2)
    else:
        raise RuntimeError(f"drain timeout: credited={paid}, stock_s={stock_at}")

    winners = {order for order, prize in results.values() if prize == activity}
    db[0].execute("select order_id from stock_receipt where prize_id=%s", activity)
    if (len(winners) != units or winners != {row[0] for row in db[0].fetchall()}
            or cache.get("{bench}:left:" + str(activity)) != b"0"):
        raise RuntimeError("stock mismatch")

    orders, balances = {}, {}
    for cur in db[1:]:
        for table in range(4):
            cur.execute(f"select user_id,id,result_id from draw_order_00{table} where activity_id=%s", activity)
            for u, order, prize in cur.fetchall():
                if u in orders:
                    raise RuntimeError("duplicate order")
                orders[u] = order, prize
        cur.execute("""select a.user_id, w.points, l.event_id from account a join wallet w using(user_id)
                    join ledger l on a.user_id=l.user_id and a.activity_id=l.activity_id
                    join outbox b on b.event_id=l.event_id and b.status='CONSUMED'
                    where a.activity_id=%s and a.tickets=0 and a.used_total=1 and a.completed=1
                    and l.points_delta=w.points and l.kind='AWARD'""", activity)
        balances.update({u: (points, event) for u, points, event in cur.fetchall()})
    expected = {u: (100 if p == activity else 1, "AWARD-"+o) for u, (o, p) in results.items()}
    if orders != results or balances != expected:
        raise RuntimeError("order, debit or credit mismatch")
    return dict(orders=len(orders), limited=units, fallback=len(orders)-units,
                credited=paid, credit_wait_s=round(paid_at, 2), stock_wait_s=round(stock_at, 2))


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--threads", type=int, default=32)
    parser.add_argument("--port", type=int, default=18087)
    parser.add_argument("--requests", type=int, default=2000)
    parser.add_argument("--rounds", type=int, default=2)
    args = parser.parse_args()
    if not (1 <= args.threads <= 128 and 4 <= args.requests <= 50000 and 1 <= args.rounds <= 10):
        parser.error("threads 1..128, requests 4..50000, rounds 1..10")
    db = [pymysql.connect(host="127.0.0.1", port=int(os.getenv("BENCH_MYSQL_PORT","13369")),
                          user=os.environ["MYSQL_USER"], password=os.getenv("MYSQL_PASSWORD",""),
                          database=f"growth_bench_{i}", autocommit=True).cursor() for i in range(3)]
    cache = redis.Redis(host="127.0.0.1", port=int(os.getenv("SPRING_DATA_REDIS_PORT","16389")),
                        password=os.getenv("SPRING_DATA_REDIS_PASSWORD"))
    scenarios = [("warmup", 512)] + [("sale", args.requests)]*args.rounds + [("replay", 512)]
    for stage, n in scenarios:
        activity = 1000000000 + secrets.randbelow(999999999)
        count = 1 if stage == "replay" else n
        units = max(1, count//4)
        users = seed(db, cache, activity, count, units)
        records, end, info = drive(users, activity, args, n)
        info.update(stage=stage, activity=activity, requests=n, threads=args.threads)
        results = {u: (o,p) for _, _, u, o, p in records}
        if (info["status"]["200"] != n or len(results) != count or
                any(not o or p not in (-activity,activity) or results[u] != (o,p)
                    for _, _, u, o, p in records)):
            print(json.dumps(info), flush=True)
            raise RuntimeError("request failure or non-idempotent response")
        info.update(verify(db, cache, activity, results, units, end))
        print(json.dumps(info), flush=True)


if __name__ == "__main__":
    main()
