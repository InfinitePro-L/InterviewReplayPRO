#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
InterviewReplay 压测脚本（stdlib only）

场景：
  A. 缓存命中读：GET /api/v1/interviews/{id}/transcript（走 Redis 缓存 + JWT 鉴权 + 网关转发）
  B. 数据库读：  GET /api/v1/interviews?page=1&size=10（未缓存，直接查 MySQL）
  C. 入口限流：  连续 20 次 POST /api/v1/interviews/{id}/jobs/retry（正常返回 409，超出令牌桶返回 429）

用法：
  python loadtest.py --base http://127.0.0.1:8088 --user demo --password demo1234 --interview 40
"""

import argparse
import json
import statistics
import threading
import time
import urllib.error
import urllib.request
from concurrent.futures import ThreadPoolExecutor


def http_json(url, method="GET", token=None, body=None, timeout=10):
    data = json.dumps(body).encode("utf-8") if body is not None else None
    req = urllib.request.Request(url, data=data, method=method)
    req.add_header("Content-Type", "application/json")
    if token:
        req.add_header("Authorization", f"Bearer {token}")
    start = time.perf_counter()
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            status = resp.status
            resp.read()
    except urllib.error.HTTPError as e:
        status = e.code
        e.read()
    except Exception:
        status = 0
    elapsed_ms = (time.perf_counter() - start) * 1000
    return status, elapsed_ms


def percentile(sorted_values, p):
    if not sorted_values:
        return 0.0
    idx = min(len(sorted_values) - 1, max(0, int(round((p / 100.0) * (len(sorted_values) - 1)))))
    return sorted_values[idx]


def run_load(name, url, method, token, body, threads, duration_sec):
    latencies = []
    statuses = {}
    lock = threading.Lock()
    deadline = time.perf_counter() + duration_sec

    def worker():
        local_lat = []
        local_status = {}
        while time.perf_counter() < deadline:
            status, ms = http_json(url, method=method, token=token, body=body)
            local_lat.append(ms)
            local_status[status] = local_status.get(status, 0) + 1
        with lock:
            latencies.extend(local_lat)
            for k, v in local_status.items():
                statuses[k] = statuses.get(k, 0) + v

    with ThreadPoolExecutor(max_workers=threads) as pool:
        futures = [pool.submit(worker) for _ in range(threads)]
        for f in futures:
            f.result()

    latencies.sort()
    total = len(latencies)
    elapsed = max(1e-6, duration_sec)
    result = {
        "name": name,
        "threads": threads,
        "duration_sec": duration_sec,
        "requests": total,
        "qps": total / elapsed,
        "avg_ms": statistics.mean(latencies) if latencies else 0,
        "p50_ms": percentile(latencies, 50),
        "p95_ms": percentile(latencies, 95),
        "p99_ms": percentile(latencies, 99),
        "statuses": statuses,
    }
    print(json.dumps(result, ensure_ascii=False))
    return result


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--base", default="http://127.0.0.1:8088")
    ap.add_argument("--user", default="demo")
    ap.add_argument("--password", default="demo1234")
    ap.add_argument("--interview", type=int, default=40)
    ap.add_argument("--threads", type=int, default=32)
    ap.add_argument("--duration", type=int, default=15)
    args = ap.parse_args()

    status, _ = http_json(f"{args.base}/api/v1/auth/login", method="POST",
                          body={"username": args.user, "password": args.password})
    # 登录需要拿到 token，单独请求一次
    req = urllib.request.Request(f"{args.base}/api/v1/auth/login",
                                 data=json.dumps({"username": args.user, "password": args.password}).encode(),
                                 method="POST")
    req.add_header("Content-Type", "application/json")
    with urllib.request.urlopen(req, timeout=10) as resp:
        token = json.loads(resp.read())["data"]["token"]

    results = []
    results.append(run_load("cache-hit-transcript",
                            f"{args.base}/api/v1/interviews/{args.interview}/transcript",
                            "GET", token, None, args.threads, args.duration))
    results.append(run_load("db-list-interviews",
                            f"{args.base}/api/v1/interviews?page=1&size=10",
                            "GET", token, None, args.threads, args.duration))

    # C. 入口限流：20 次快速请求，统计 429 数量
    burst_statuses = {}
    for _ in range(20):
        st, _ = http_json(f"{args.base}/api/v1/interviews/{args.interview}/jobs/retry",
                          method="POST", token=token)
        burst_statuses[st] = burst_statuses.get(st, 0) + 1
    print(json.dumps({"name": "ingress-rate-limit-burst", "requests": 20, "statuses": burst_statuses},
                     ensure_ascii=False))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
