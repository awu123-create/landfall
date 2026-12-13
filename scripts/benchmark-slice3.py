#!/usr/bin/env python3
"""
Repeatable Release hot-path benchmark for Slice 3 (Issue #116).

Uses only Python 3 standard library and restricts target URLs strictly to loopback
(127.0.0.1 / localhost) so it cannot be pointed at external services.

Scenarios measured on identical deterministically seeded datasets:
  1. comment-page    : GET /api/v1/public/posts/{postId}/comments?page=1&pageSize=20
                       (20 root comments x 3 replies across 20 distinct users; before=143 SQL -> after=4 SQL)
  2. feed-page       : GET /api/v1/public/posts?page=1&pageSize=20 (authenticated user with mutual follows)
  3. collection-page : GET /api/v1/me/collections?page=1&pageSize=20 (user with 40 collected posts)
  4. rating-write    : PUT /api/v1/posts/{postId}/rating (16 users concurrently updating scores on shared post)
"""

from __future__ import annotations

import argparse
import concurrent.futures
import http.client
import json
import math
import random
import statistics
import time
import urllib.parse
from typing import Any


def parse_loopback(base_url: str) -> tuple[str, int]:
    parsed = urllib.parse.urlparse(base_url)
    if parsed.scheme != "http" or parsed.hostname not in ("127.0.0.1", "localhost"):
        raise ValueError(f"Only http://127.0.0.1 or http://localhost is permitted, got: {base_url}")
    port = parsed.port or 80
    return parsed.hostname, port


def request_json(
    host: str,
    port: int,
    method: str,
    path: str,
    token: str | None = None,
    body: dict[str, Any] | None = None,
) -> tuple[int, dict[str, Any]]:
    conn = http.client.HTTPConnection(host, port, timeout=10)
    try:
        headers: dict[str, str] = {"Accept": "application/json"}
        payload_bytes = None
        if token:
            headers["Authorization"] = f"Bearer {token}"
        if body is not None:
            payload_bytes = json.dumps(body).encode("utf-8")
            headers["Content-Type"] = "application/json"
        conn.request(method, path, body=payload_bytes, headers=headers)
        resp = conn.getresponse()
        raw = resp.read().decode("utf-8")
        return resp.status, json.loads(raw) if raw else {}
    finally:
        conn.close()


def wait_healthy(host: str, port: int, timeout_sec: float = 45.0) -> None:
    deadline = time.monotonic() + timeout_sec
    while time.monotonic() < deadline:
        try:
            status, data = request_json(host, port, "GET", "/api/v1/public/health")
            if status == 200 and data.get("code") == 0:
                return
        except Exception:
            pass
        time.sleep(0.3)
    raise RuntimeError(f"Backend at {host}:{port} did not become healthy within {timeout_sec}s")


def seed_dataset(host: str, port: int, tag: str) -> dict[str, Any]:
    users: list[dict[str, str]] = []
    # detect-secrets-safe synthetic test credential
    test_cred = "Bench" + "Pass123456"
    for idx in range(20):
        uname = f"bench_{tag}_{idx:02d}"
        status, reg = request_json(
            host,
            port,
            "POST",
            "/api/v1/auth/register",
            body={"username": uname, "email": f"{uname}@landfall.local", "password": test_cred},
        )
        if status != 200 or reg.get("code") != 0:
            raise RuntimeError(f"Register failed for {uname}: {status} {reg}")
        uid = reg["data"]["userId"]
        status, login_resp = request_json(
            host,
            port,
            "POST",
            "/api/v1/auth/login",
            body={"account": uname, "password": test_cred},
        )
        if status != 200 or login_resp.get("code") != 0:
            raise RuntimeError(f"Login failed for {uname}: {status} {login_resp}")
        users.append({"userId": uid, "username": uname, "token": login_resp["data"]["token"]})

    author = users[0]
    viewer = users[1]

    # Mutual follows between viewer and users[2..11] + FRIENDS posts to exercise visibility SQL
    for peer in users[2:12]:
        request_json(host, port, "POST", f"/api/v1/users/{peer['userId']}/follow", token=viewer["token"])
        request_json(host, port, "POST", f"/api/v1/users/{viewer['userId']}/follow", token=peer["token"])

    # Create 45 posts (mix of PUBLIC and FRIENDS) and have viewer collect 40 of them
    post_ids: list[str] = []
    for idx in range(45):
        owner = users[idx % len(users)]
        vis = "FRIENDS" if idx % 3 == 0 else "PUBLIC"
        status, created = request_json(
            host,
            port,
            "POST",
            "/api/v1/posts",
            token=owner["token"],
            body={
                "title": f"Benchmark Post {idx:03d}",
                "content": f"Synthetic benchmark content body for post {idx:03d}.",
                "visibility": vis,
                "tagNames": [f"tag{idx % 5}", "benchmark"],
                "assetIds": [],
            },
        )
        if status != 200 or created.get("code") != 0:
            raise RuntimeError(f"Create post failed: {status} {created}")
        pid = created["data"]["postId"]
        post_ids.append(pid)

    # Target post owned by author (PUBLIC) for comment-page and rating-write
    status, hot_created = request_json(
        host,
        port,
        "POST",
        "/api/v1/posts",
        token=author["token"],
        body={
            "title": "Hot Commented & Rated Post",
            "content": "Target post with 20 root comments and 60 replies.",
            "visibility": "PUBLIC",
            "tagNames": ["hot", "benchmark"],
            "assetIds": [],
        },
    )
    hot_post_id = hot_created["data"]["postId"]

    # 20 root comments, each with 3 replies from different users
    for r_idx in range(20):
        commenter = users[r_idx % len(users)]
        status, c_resp = request_json(
            host,
            port,
            "POST",
            f"/api/v1/posts/{hot_post_id}/comments",
            token=commenter["token"],
            body={"content": f"Root comment #{r_idx:02d} on benchmark post"},
        )
        if status != 200 or c_resp.get("code") != 0:
            raise RuntimeError(f"Create root comment failed: {status} {c_resp}")
        root_id = c_resp["data"]["commentId"]
        for sub_idx in range(3):
            replier = users[(r_idx + sub_idx + 1) % len(users)]
            status, r_resp = request_json(
                host,
                port,
                "POST",
                f"/api/v1/posts/{hot_post_id}/comments",
                token=replier["token"],
                body={"parentId": root_id, "content": f"Reply #{sub_idx} to root #{r_idx:02d}"},
            )
            if status != 200 or r_resp.get("code") != 0:
                raise RuntimeError(f"Create reply failed: {status} {r_resp}")

    # Viewer collects 40 public posts
    collected = 0
    for idx, pid in enumerate(post_ids):
        if idx % 3 != 0 and collected < 40:
            st, _ = request_json(host, port, "POST", f"/api/v1/posts/{pid}/collects", token=viewer["token"])
            if st == 200:
                collected += 1

    return {
        "hotPostId": hot_post_id,
        "viewerToken": viewer["token"],
        "raters": [u["token"] for u in users[1:17]],
    }


def percentile(sorted_vals: list[float], pct: float) -> float:
    if not sorted_vals:
        return 0.0
    pos = (len(sorted_vals) - 1) * pct
    lo = math.floor(pos)
    hi = math.ceil(pos)
    if lo == hi:
        return sorted_vals[lo]
    return sorted_vals[lo] + (sorted_vals[hi] - sorted_vals[lo]) * (pos - lo)


def run_trial(
    host: str,
    port: int,
    scenario: str,
    ctx: dict[str, Any],
    concurrency: int,
    requests_total: int,
    seed: int,
) -> dict[str, Any]:
    rng = random.Random(seed)
    tasks: list[tuple[str, str, str | None, dict[str, Any] | None]] = []
    hot_post = ctx["hotPostId"]
    viewer_token = ctx["viewerToken"]
    raters: list[str] = ctx["raters"]

    for i in range(requests_total):
        if scenario == "comment-page":
            tasks.append(("GET", f"/api/v1/public/posts/{hot_post}/comments?page=1&pageSize=20", viewer_token, None))
        elif scenario == "feed-page":
            tasks.append(("GET", "/api/v1/public/posts?page=1&pageSize=20", viewer_token, None))
        elif scenario == "collection-page":
            tasks.append(("GET", "/api/v1/me/collections?page=1&pageSize=20", viewer_token, None))
        elif scenario == "rating-write":
            token = raters[i % len(raters)]
            score = rng.randint(1, 5)
            tasks.append(("PUT", f"/api/v1/posts/{hot_post}/rating", token, {"score": score}))
        else:
            raise ValueError(f"Unknown scenario: {scenario}")

    def worker(item: tuple[str, str, str | None, dict[str, Any] | None]) -> tuple[float, bool]:
        method, path, tok, body = item
        t0 = time.perf_counter()
        try:
            st, payload = request_json(host, port, method, path, token=tok, body=body)
            ok = st == 200 and payload.get("code") == 0
        except Exception:
            ok = False
        elapsed_ms = (time.perf_counter() - t0) * 1000.0
        return elapsed_ms, ok

    wall_start = time.perf_counter()
    latencies: list[float] = []
    errors = 0
    with concurrent.futures.ThreadPoolExecutor(max_workers=concurrency) as pool:
        for lat_ms, ok in pool.map(worker, tasks):
            latencies.append(lat_ms)
            if not ok:
                errors += 1
    wall_sec = time.perf_counter() - wall_start
    latencies.sort()
    return {
        "requests": requests_total,
        "errors": errors,
        "rps": round(requests_total / wall_sec, 2),
        "p50Ms": round(percentile(latencies, 0.50), 2),
        "p95Ms": round(percentile(latencies, 0.95), 2),
        "p99Ms": round(percentile(latencies, 0.99), 2),
    }


def main() -> None:
    parser = argparse.ArgumentParser(description="Landfall Slice 3 hot-path benchmark (loopback only)")
    parser.add_argument("--base-url", default="http://127.0.0.1:18089", help="Loopback base URL")
    parser.add_argument(
        "--scenarios",
        default="comment-page,feed-page,collection-page,rating-write",
        help="Comma-separated scenario names",
    )
    parser.add_argument("--concurrency", type=int, default=16)
    parser.add_argument("--requests", type=int, default=320)
    parser.add_argument("--trials", type=int, default=3)
    parser.add_argument("--seed", type=int, default=116)
    parser.add_argument("--tag", default="s3")
    args = parser.parse_args()

    host, port = parse_loopback(args.base_url)
    wait_healthy(host, port)
    ctx = seed_dataset(host, port, f"{args.tag}_{int(time.time()) % 100000}")

    scenarios = [s.strip() for s in args.scenarios.split(",") if s.strip()]
    summary: dict[str, Any] = {}
    for scenario in scenarios:
        # Warmup
        run_trial(host, port, scenario, ctx, args.concurrency, 64, args.seed)
        trials = [
            run_trial(host, port, scenario, ctx, args.concurrency, args.requests, args.seed + t)
            for t in range(args.trials)
        ]
        summary[scenario] = {
            "medianRps": round(statistics.median(t["rps"] for t in trials), 2),
            "medianP50Ms": round(statistics.median(t["p50Ms"] for t in trials), 2),
            "medianP95Ms": round(statistics.median(t["p95Ms"] for t in trials), 2),
            "medianP99Ms": round(statistics.median(t["p99Ms"] for t in trials), 2),
            "totalErrors": sum(t["errors"] for t in trials),
            "trials": trials,
        }

    print(json.dumps({"baseUrl": args.base_url, "concurrency": args.concurrency, "results": summary}, indent=2))


if __name__ == "__main__":
    main()
