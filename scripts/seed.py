#!/usr/bin/env python3
"""Landfall（见屿）全链路演示数据注入脚本（仅依赖 Python 3 标准库）。

通过真实后端 HTTP API 与对象存储预签名 PUT 直传注入：
  - 5 个演示账号（seed_yufeng / seed_haiyan / seed_linjian / seed_moderator / seed_smoke）及角色授权
  - 3 条分级敏感词（HIGH 硬拦截 + NORMAL 阿瓦隆影子隐藏）
  - 17 张 JPEG 图片 + 1 段 H.264 MP4 短视频（附首帧 JPEG 封面）两步预签名直传与魔数核验
  - 21 篇作品（含多标签交叉作品、单图、三图、短视频、纯文本、FRIENDS 仅互关好友可见、PRIVATE 私密作品）
  - 互关/单向关注、点赞、收藏、满足 >=3 人门槛的多作品评分、两级评论、评论点赞/举报及影子隐藏/后台下架样本
  - 末尾可选通过 docker compose exec -T postgres psql 回拨部分注册、发帖与互动流水时间至近 1~6 天，点亮后台 7 日趋势与活跃用户榜
"""

from __future__ import annotations

import argparse
import hashlib
import http.client
import json
import os
import re
import shutil
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path
from typing import Any

if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")

REPO_ROOT = Path(__file__).resolve().parent.parent
SEED_DIR = REPO_ROOT / "seed"
SEED_PASSWORD = "Seed" + "@12345"


def load_dotenv(path: Path) -> dict[str, str]:
    env: dict[str, str] = {}
    if not path.is_file():
        return env
    for raw_line in path.read_text(encoding="utf-8").splitlines():
        line = raw_line.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        key, value = line.split("=", 1)
        value = value.split("#", 1)[0].strip().strip("'\"")
        env[key.strip()] = value
    return env


def parse_jpeg_dimensions(data: bytes) -> tuple[int, int]:
    """从 JPEG SOF 段解析真实宽高，无法解析时回退 800x1067。"""
    if len(data) < 4 or data[0] != 0xFF or data[1] != 0xD8:
        return 800, 1067
    idx = 2
    sof_markers = {
        0xC0, 0xC1, 0xC2, 0xC3, 0xC5, 0xC6, 0xC7,
        0xC9, 0xCA, 0xCB, 0xCD, 0xCE, 0xCF,
    }
    while idx + 4 < len(data):
        if data[idx] != 0xFF:
            idx += 1
            continue
        while idx < len(data) and data[idx] == 0xFF:
            idx += 1
        if idx >= len(data):
            break
        marker = data[idx]
        idx += 1
        if marker in (0xD8, 0xD9) or 0xD0 <= marker <= 0xD7:
            continue
        if idx + 2 > len(data):
            break
        seg_len = (data[idx] << 8) | data[idx + 1]
        if seg_len < 2 or idx + seg_len > len(data):
            break
        if marker in sof_markers and seg_len >= 7:
            height = (data[idx + 3] << 8) | data[idx + 4]
            width = (data[idx + 5] << 8) | data[idx + 6]
            if width > 0 and height > 0:
                return width, height
        idx += seg_len
    return 800, 1067


class ApiClient:
    def __init__(self, base_url: str, timeout: float = 15.0) -> None:
        self.base_url = base_url.rstrip("/")
        self.timeout = timeout

    def request_json(
        self,
        method: str,
        path: str,
        *,
        body: dict[str, Any] | None = None,
        token: str | None = None,
    ) -> tuple[int, dict[str, Any]]:
        url = self.base_url + path
        headers = {"Accept": "application/json"}
        raw_body: bytes | None = None
        if body is not None:
            raw_body = json.dumps(body, ensure_ascii=False).encode("utf-8")
            headers["Content-Type"] = "application/json; charset=utf-8"
        if token:
            headers["Authorization"] = f"Bearer {token}"
        req = urllib.request.Request(url, data=raw_body, headers=headers, method=method)
        try:
            with urllib.request.urlopen(req, timeout=self.timeout) as resp:
                payload = json.loads(resp.read().decode("utf-8") or "{}")
                return resp.status, payload
        except urllib.error.HTTPError as err:
            text = err.read().decode("utf-8", errors="replace")
            try:
                payload = json.loads(text) if text else {}
            except json.JSONDecodeError:
                payload = {"raw": text}
            return err.code, payload

    def must_ok(
        self,
        method: str,
        path: str,
        *,
        body: dict[str, Any] | None = None,
        token: str | None = None,
    ) -> Any:
        status, payload = self.request_json(method, path, body=body, token=token)
        if status != 200 or not isinstance(payload, dict) or payload.get("code") != 0:
            raise RuntimeError(f"{method} {path} 失败: HTTP {status}, payload={payload}")
        return payload.get("data")

    def wait_healthy(self, wait_seconds: float) -> None:
        deadline = time.monotonic() + wait_seconds
        last_err = "未响应"
        while time.monotonic() < deadline:
            try:
                status, payload = self.request_json("GET", "/api/v1/public/health")
                data = payload.get("data") if isinstance(payload, dict) else None
                if status == 200 and payload.get("code") == 0 and isinstance(data, dict) and data.get("status") == "UP":
                    return
                last_err = f"HTTP {status} {payload}"
            except Exception as exc:
                last_err = str(exc)
            time.sleep(1.0)
        raise RuntimeError(f"等待后端就绪超时 ({wait_seconds}s): {self.base_url}/api/v1/public/health ({last_err})")

    def presigned_put(self, target: dict[str, Any], content: bytes) -> None:
        url = target["url"]
        method = target.get("method", "PUT")
        signed_headers: dict[str, str] = dict(target.get("headers") or {})
        parsed = urllib.parse.urlsplit(url)
        conn_cls = http.client.HTTPSConnection if parsed.scheme == "https" else http.client.HTTPConnection
        conn = conn_cls(parsed.hostname, parsed.port, timeout=self.timeout)
        try:
            path_with_query = parsed.path + (f"?{parsed.query}" if parsed.query else "")
            conn.request(method, path_with_query, body=content, headers=signed_headers)
            resp = conn.getresponse()
            resp_body = resp.read()
            if resp.status not in (200, 201, 204):
                raise RuntimeError(
                    f"对象存储预签名直传失败: HTTP {resp.status} {url} body={resp_body[:300]!r}"
                )
        finally:
            conn.close()

    def upload_media(
        self,
        token: str,
        file_path: Path,
        content_type: str,
        *,
        derived_path: Path | None = None,
        width: int | None = None,
        height: int | None = None,
        duration_seconds: float | None = None,
    ) -> str:
        raw_bytes = file_path.read_bytes()
        sha256_hex = hashlib.sha256(raw_bytes).hexdigest()
        create_body: dict[str, Any] = {
            "fileName": file_path.name,
            "contentType": content_type,
            "sizeBytes": len(raw_bytes),
            "sha256": sha256_hex,
        }

        derived_bytes: bytes | None = None
        if derived_path is not None:
            derived_bytes = derived_path.read_bytes()
            create_body["derived"] = {
                "contentType": "image/jpeg",
                "sizeBytes": len(derived_bytes),
                "sha256": hashlib.sha256(derived_bytes).hexdigest(),
            }

        created = self.must_ok("POST", "/api/v1/media/uploads", body=create_body, token=token)
        session_id: str = created["sessionId"]
        self.presigned_put(created["originalUpload"], raw_bytes)
        if derived_bytes is not None:
            derived_target = created.get("derivedUpload")
            if not derived_target:
                raise RuntimeError(f"服务端未返回派生封面预签名目标: sessionId={session_id}")
            self.presigned_put(derived_target, derived_bytes)

        if content_type == "image/jpeg" and (width is None or height is None):
            width, height = parse_jpeg_dimensions(raw_bytes)

        complete_body: dict[str, Any] = {"derivedUploaded": derived_bytes is not None}
        if width is not None:
            complete_body["width"] = width
        if height is not None:
            complete_body["height"] = height
        if duration_seconds is not None:
            complete_body["durationSeconds"] = duration_seconds

        completed = self.must_ok(
            "POST", f"/api/v1/media/uploads/{session_id}/complete", body=complete_body, token=token
        )
        return completed["assetId"]


ACCOUNTS = [
    ("seed_yufeng", "yufeng@landfall.local", "屿风", "喜欢拍照和咖啡，常在城市里乱走。"),
    ("seed_haiyan", "haiyan@landfall.local", "海盐", "骑行、做饭、读书，周末尽量不看手机。"),
    ("seed_linjian", "linjian@landfall.local", "林间", "露营和徒步爱好者，偶尔记录一些私人备忘。"),
    ("seed_moderator", "moderator@landfall.local", "审核员", "负责内容复审、敏感词治理与基础运维。"),
    ("seed_smoke", "smoke@landfall.local", "冒烟测试", "仅供自动化冒烟使用，请勿用于课堂演示。"),
]

SENSITIVE_WORDS = [
    ("违禁词样本", "HIGH", "DEMO"),
    ("广告词样本", "NORMAL", "DEMO"),
    ("敏感样本", "NORMAL", "DEMO"),
]

# 按发布时间从早到晚排列，使真实创建后的 LATEST 倒序与预期演示顺序一致。
POST_SPECS: list[dict[str, Any]] = [
    {
        "key": "private_memo",
        "author": "seed_linjian",
        "title": "私人备忘：明年想去的地方",
        "content": "私人备忘：明年想去的地方。先记下来，能不能去再说。",
        "visibility": "PRIVATE",
        "tags": ["旅行"],
        "media": [],
    },
    {
        "key": "friends_camping",
        "author": "seed_yufeng",
        "title": "只有互关好友能看到的露营补给清单",
        "content": "只有互关好友能看到的露营补给清单：气罐、头灯、折叠椅、防潮垫，还有两包泡面。",
        "visibility": "FRIENDS",
        "tags": ["旅行", "周末计划"],
        "media": [("images/post-14.jpg", "image/jpeg", None)],
    },
    {
        "key": "lake_camping",
        "author": "seed_linjian",
        "title": "周末露营：把帐篷搭在湖边",
        "content": "周末露营：把帐篷搭在湖边。夜里风把外帐吹得哗哗响，但星星特别多。",
        "visibility": "PUBLIC",
        "tags": ["旅行"],
        "media": [("images/post-13.jpg", "image/jpeg", None)],
    },
    {
        "key": "workday_ritual",
        "author": "seed_haiyan",
        "title": "给自己的工作日加一点仪式感",
        "content": "给自己的工作日加一点仪式感：早上十分钟不看手机，只喝茶。坚持了一周，好像有点用。",
        "visibility": "PUBLIC",
        "tags": ["周末计划"],
        "media": [],
    },
    {
        "key": "film_grain",
        "author": "seed_haiyan",
        "title": "老相机拍出来的颗粒感",
        "content": "用老相机拍了一卷，颗粒感很重。有些照片糊了，但糊得挺好看。",
        "visibility": "PUBLIC",
        "tags": ["摄影"],
        "media": [("images/post-12.jpg", "image/jpeg", None)],
    },
    {
        "key": "failed_summit",
        "author": "seed_haiyan",
        "title": "记录一次失败的登顶",
        "content": "记录一次失败的登顶。走到三分之二开始下雨，路滑，果断下撤。遗憾但不后悔。",
        "visibility": "PUBLIC",
        "tags": ["旅行"],
        "media": [],
    },
    {
        "key": "three_books",
        "author": "seed_haiyan",
        "title": "这周读完的三本书",
        "content": "这周读完的三本书，一本小说、一本随笔、一本讲设计的。随笔那本划了很多线。",
        "visibility": "PUBLIC",
        "tags": ["读书"],
        "media": [("images/post-11.jpg", "image/jpeg", None)],
    },
    {
        "key": "tomato_pasta",
        "author": "seed_haiyan",
        "title": "一人食：十五分钟的番茄意面",
        "content": "一人食：十五分钟的番茄意面。番茄要炒到出沙，最后加一点煮面水收汁。",
        "visibility": "PUBLIC",
        "tags": ["周末计划"],
        "media": [("images/post-10.jpg", "image/jpeg", None)],
    },
    {
        "key": "coast_cycling",
        "author": "seed_haiyan",
        "title": "海边骑行 30 公里，风很大但很值",
        "content": "海边骑行 30 公里，风很大但很值。中途在防波堤上休息，看了一会儿别人钓鱼。",
        "visibility": "PUBLIC",
        "tags": ["旅行", "城市漫游"],
        "media": [("images/post-09.jpg", "image/jpeg", None)],
    },
    {
        "key": "desk_setup",
        "author": "seed_yufeng",
        "title": "我的桌面改造：从凌乱到顺手",
        "content": "桌面改造完成：显示器抬高，线材收进桌下，只留键盘和一杯水。顺手程度提升明显。",
        "visibility": "PUBLIC",
        "tags": ["设计"],
        "media": [("images/post-08.jpg", "image/jpeg", None)],
    },
    {
        "key": "rainy_cafe",
        "author": "seed_yufeng",
        "title": "雨天咖啡馆里的手写笔记",
        "content": "下雨天不想回家，在咖啡馆写了两个小时笔记。写完发现全是废话，但心情好多了。",
        "visibility": "PUBLIC",
        "tags": ["咖啡"],
        "media": [("images/post-07.jpg", "image/jpeg", None)],
    },
    {
        "key": "friendly_cat",
        "author": "seed_yufeng",
        "title": "拍到了一只很配合的猫",
        "content": "在小区门口遇到一只很配合的猫。蹲下来它就自己凑过来，还换了个角度让我拍。",
        "visibility": "PUBLIC",
        "tags": ["摄影"],
        "media": [("images/post-06.jpg", "image/jpeg", None)],
    },
    {
        "key": "friday_movies",
        "author": "seed_yufeng",
        "title": "周五晚上的电影清单",
        "content": "周五晚上的电影清单：一部老片，一部动画，一部没看完的纪录片。零食是微波炉爆米花。",
        "visibility": "PUBLIC",
        "tags": ["周末计划"],
        "media": [("images/post-05.jpg", "image/jpeg", None)],
    },
    {
        "key": "bookshelf_color",
        "author": "seed_yufeng",
        "title": "书架整理计划：把读过的书按颜色排",
        "content": "把读过的书按书脊颜色重新排了一遍。找书变麻烦了，但每天看到那一排颜色会开心。",
        "visibility": "PUBLIC",
        "tags": ["读书", "设计"],
        "media": [("images/post-04.jpg", "image/jpeg", None)],
    },
    {
        "key": "slow_down",
        "author": "seed_yufeng",
        "title": "关于「慢一点」这件事",
        "content": "最近在想「慢一点」这件事。不是效率的反面，而是把注意力从下一件事收回来，放回手上这一件。",
        "visibility": "PUBLIC",
        "tags": ["读书"],
        "media": [],
    },
    {
        "key": "old_town",
        "author": "seed_yufeng",
        "title": "城市漫游：老城区的三个转角",
        "content": "老城区的好处是可以随便走。今天绕了三个转角，遇到修表铺、旧书店和一只很凶的橘猫。",
        "visibility": "PUBLIC",
        "tags": ["城市漫游", "摄影"],
        "media": [("images/post-03.jpg", "image/jpeg", None)],
    },
    {
        "key": "pour_over",
        "author": "seed_yufeng",
        "title": "周末手冲咖啡记录：从磨豆到出杯",
        "content": "周末在家试了新的手冲参数：15g 粉，240ml 水，92 度。前段花香很明显，尾段有点苦，下次把水温降一度。",
        "visibility": "PUBLIC",
        "tags": ["咖啡", "手冲"],
        "media": [("images/post-02.jpg", "image/jpeg", None)],
    },
    {
        "key": "qingdao_sea",
        "author": "seed_yufeng",
        "title": "第一次去青岛，海风比想象中咸",
        "content": "第一次去青岛，海风比想象中咸。栈桥边站了半小时，风把头发吹得乱七八糟，却很舒服。晚上在台东吃了烤鱿鱼。",
        "visibility": "PUBLIC",
        "tags": ["旅行", "摄影"],
        "media": [("images/post-01.jpg", "image/jpeg", None)],
    },
    {
        "key": "sunset_video",
        "author": "seed_haiyan",
        "title": "短片：海边的日落",
        "content": "用手机拍的一段海边日落，四秒钟，没有配乐。",
        "visibility": "PUBLIC",
        "tags": ["短片", "旅行"],
        "media": [("videos/demo-01.mp4", "video/mp4", "images/post-18.jpg")],
    },
    {
        "key": "camping_trio",
        "author": "seed_yufeng",
        "title": "周末露营的三张照片",
        "content": "同一个周末的三张照片：湖边的第一张、帐篷和天幕、还有夜里亮起来的那盏灯。",
        "visibility": "PUBLIC",
        "tags": ["旅行", "多图"],
        "media": [
            ("images/post-15.jpg", "image/jpeg", None),
            ("images/post-16.jpg", "image/jpeg", None),
            ("images/post-17.jpg", "image/jpeg", None),
        ],
    },
    {
        "key": "tag_cross",
        "author": "seed_yufeng",
        "title": "把旅行、摄影和城市漫游放进同一条路线",
        "content": "这次路线把旅行、摄影和城市漫游串在一起：先去老城巷子拍一组街角，再去河边等一场日落，最后在书店收尾。",
        "visibility": "PUBLIC",
        "tags": ["旅行", "摄影", "城市漫游"],
        "media": [],
    },
]


def try_seed_login(client: ApiClient, username: str) -> tuple[str, str] | None:
    status, payload = client.request_json(
        "POST",
        "/api/v1/auth/login",
        body={"account": username, "password": SEED_PASSWORD},
    )
    if status == 200 and isinstance(payload, dict) and payload.get("code") == 0:
        data = payload.get("data") or {}
        token = data.get("token") or ""
        user_id = (data.get("user") or {}).get("userId") or ""
        if token and user_id:
            return token, user_id
    return None


def ensure_seed_account(
    client: ApiClient,
    username: str,
    email: str,
    nickname: str,
    bio: str,
) -> dict[str, str]:
    """已存在则复用登录；缺失则注册。恢复半途中断的种子而不重复建号。"""
    session = try_seed_login(client, username)
    if session is None:
        status, payload = client.request_json(
            "POST",
            "/api/v1/auth/register",
            body={"username": username, "email": email, "password": SEED_PASSWORD, "nickname": nickname},
        )
        if status != 200 or not isinstance(payload, dict) or payload.get("code") not in (0, 20101, 20102):
            raise RuntimeError(f"注册演示账号失败 {username}: HTTP {status}, payload={payload}")
        session = try_seed_login(client, username)
        if session is None:
            raise RuntimeError(f"演示账号 {username} 已存在但无法用种子口令登录，请先 make reset")
    token, user_id = session
    client.must_ok("PUT", "/api/v1/auth/profile", body={"nickname": nickname, "bio": bio}, token=token)
    return {"userId": user_id, "token": token}


def fetch_my_posts(client: ApiClient, token: str) -> list[dict[str, Any]]:
    items: list[dict[str, Any]] = []
    page = 1
    while True:
        data = client.must_ok("GET", f"/api/v1/posts/mine?page={page}&pageSize=100", token=token)
        batch = data.get("items") or []
        items.extend(batch)
        if not data.get("hasMore"):
            return items
        page += 1


def fetch_admin_comments(client: ApiClient, admin_token: str, post_id: str) -> list[dict[str, Any]]:
    items: list[dict[str, Any]] = []
    page = 1
    while True:
        data = client.must_ok(
            "GET",
            f"/api/v1/admin/comments?postId={post_id}&page={page}&pageSize=100",
            token=admin_token,
        )
        batch = data.get("items") or []
        items.extend(batch)
        if not data.get("hasMore"):
            return items
        page += 1


def ensure_comment(
    client: ApiClient,
    admin_token: str,
    post_id: str,
    content: str,
    author_token: str,
    *,
    author_id: str | None = None,
    parent_id: str | None = None,
    takedown: bool = False,
) -> str:
    """按「作者 + 内容 + 根评论」查重，缺失才创建；命中多条视为脏数据直接报错；下架样本缺下架状态时补下架。"""
    visible_statuses = {"NORMAL", "SHADOW_HIDDEN"}
    if takedown:
        visible_statuses.add("TAKEDOWN")
    matches = [
        item
        for item in fetch_admin_comments(client, admin_token, post_id)
        if item.get("content") == content
        and item.get("status") in visible_statuses
        and (author_id is None or item.get("userId") == author_id)
        and (
            (parent_id is not None and item.get("rootId") == parent_id)
            or (parent_id is None and item.get("rootId") is None)
        )
    ]
    if len(matches) > 1:
        ids = "、".join(str(item.get("commentId")) for item in matches)
        raise RuntimeError(
            f"作品 {post_id} 下存在多条同作者同内容评论（{ids}）：请先清理脏数据，种子脚本不自动挑选或删除"
        )
    existing = matches[0] if matches else None
    if existing is not None:
        comment_id = existing["commentId"]
    else:
        body: dict[str, Any] = {"content": content}
        if parent_id:
            body["parentId"] = parent_id
        created = client.must_ok(
            "POST",
            f"/api/v1/posts/{post_id}/comments",
            body=body,
            token=author_token,
        )
        comment_id = created["commentId"]
    if takedown and (existing is None or existing.get("status") != "TAKEDOWN"):
        client.must_ok("POST", f"/api/v1/admin/comments/{comment_id}/takedown", token=admin_token)
    return comment_id


def backdate_activity_trends(
    *,
    pg_user: str,
    pg_db: str,
    compose_project: str | None,
    post_ids: dict[str, str] | None = None,
) -> bool:
    """回拨种子账号注册时间、帖子/互动流水至近 1~6 天，使后台趋势与活跃榜呈现多日分布。"""
    if shutil.which("docker") is None:
        print("跳过 7 日趋势时间回拨：未找到 docker 命令。")
        return False

    sql = """
UPDATE sys_user SET created_at = now() - interval '6 days', updated_at = now() - interval '6 days' WHERE username = 'seed_yufeng';
UPDATE sys_user SET created_at = now() - interval '4 days', updated_at = now() - interval '4 days' WHERE username = 'seed_haiyan';
UPDATE sys_user SET created_at = now() - interval '2 days', updated_at = now() - interval '2 days' WHERE username = 'seed_linjian';
UPDATE sys_user SET created_at = now() - interval '1 day',  updated_at = now() - interval '1 day'  WHERE username = 'seed_moderator';
INSERT INTO user_activity_logs (id, user_id, action_type, target_id, created_at)
SELECT seed.id::uuid, u.id, 'LOGIN', NULL, now() - (seed.days_ago || ' days')::interval
FROM (VALUES
    ('019ac1a0-5e00-7a00-8a00-000000000801', 'seed_yufeng',    '6'),
    ('019ac1a0-5e00-7a00-8a00-000000000802', 'seed_yufeng',    '5'),
    ('019ac1a0-5e00-7a00-8a00-000000000803', 'seed_haiyan',    '4'),
    ('019ac1a0-5e00-7a00-8a00-000000000804', 'seed_yufeng',    '3'),
    ('019ac1a0-5e00-7a00-8a00-000000000805', 'seed_haiyan',    '3'),
    ('019ac1a0-5e00-7a00-8a00-000000000806', 'seed_linjian',   '2'),
    ('019ac1a0-5e00-7a00-8a00-000000000807', 'seed_yufeng',    '1'),
    ('019ac1a0-5e00-7a00-8a00-000000000808', 'seed_moderator', '1')
) AS seed(id, username, days_ago)
JOIN sys_user u ON u.username = seed.username AND u.deleted_at IS NULL
ON CONFLICT (id) DO NOTHING;
""".strip()

    # 将部分真实发帖/互动流水分散到近 1~6 天；不改变可见性，LATEST 仍按数据库排序返回。
    post_days = {
        "tag_cross": 6,
        "camping_trio": 5,
        "sunset_video": 4,
        "qingdao_sea": 3,
        "old_town": 2,
        "pour_over": 1,
    }
    if post_ids:
        extra_sql: list[str] = []
        for key, days in post_days.items():
            post_id = post_ids.get(key)
            if not post_id or not re.fullmatch(r"[0-9a-fA-F-]{36}", post_id):
                continue
            extra_sql.extend([
                f"UPDATE posts SET created_at = now() - interval '{days} days', "
                f"updated_at = now() - interval '{days} days' WHERE id = '{post_id}';",
                f"UPDATE user_activity_logs SET created_at = now() - interval '{days} days' "
                f"WHERE action_type = 'POST_CREATE' AND target_id = '{post_id}';",
                f"UPDATE user_activity_logs SET created_at = now() - interval '{days} days' "
                f"WHERE action_type IN ('POST_LIKE', 'POST_COLLECT', 'POST_RATE') AND target_id = '{post_id}';",
                f"UPDATE user_activity_logs SET created_at = now() - interval '{days} days' "
                f"WHERE action_type = 'COMMENT_CREATE' AND target_id IN "
                f"(SELECT id FROM comments WHERE post_id = '{post_id}');",
            ])
        if extra_sql:
            sql += "\n" + "\n".join(extra_sql)

    cmd = ["docker", "compose"]
    if compose_project:
        cmd.extend(["-p", compose_project])
    cmd.extend(["exec", "-T", "postgres", "psql", "-v", "ON_ERROR_STOP=1", "-U", pg_user, "-d", pg_db])

    proc = subprocess.run(cmd, input=sql, text=True, capture_output=True, cwd=REPO_ROOT)
    if proc.returncode != 0:
        print(f"提示：未能通过 docker compose 回拨近 7 日历史趋势（可使用 --no-backdate 跳过）：{proc.stderr.strip()}")
        return False
    return True


def main(argv: list[str] | None = None) -> int:
    dotenv = load_dotenv(REPO_ROOT / ".env")
    default_port = os.environ.get("SERVER_PORT") or dotenv.get("SERVER_PORT") or "8080"
    default_admin_user = (
        os.environ.get("BOOTSTRAP_ADMIN_USERNAME") or dotenv.get("BOOTSTRAP_ADMIN_USERNAME") or "admin"
    )
    default_admin_pass = (
        os.environ.get("BOOTSTRAP_ADMIN_PASSWORD") or dotenv.get("BOOTSTRAP_ADMIN_PASSWORD") or ("Admin" + "123456")
    )
    pg_user = os.environ.get("POSTGRES_USER") or dotenv.get("POSTGRES_USER") or "landfall"
    pg_db = os.environ.get("POSTGRES_DB") or dotenv.get("POSTGRES_DB") or "landfall"
    compose_project = os.environ.get("COMPOSE_PROJECT_NAME") or dotenv.get("COMPOSE_PROJECT_NAME") or None

    parser = argparse.ArgumentParser(description="Landfall 演示数据 HTTP 注入脚本")
    parser.add_argument(
        "--base-url",
        default=f"http://127.0.0.1:{default_port}",
        help=f"后端服务地址（默认 http://127.0.0.1:{default_port}）",
    )
    parser.add_argument("--admin-username", default=default_admin_user, help="管理员账号")
    parser.add_argument("--admin-password", default=default_admin_pass, help="管理员密码")
    parser.add_argument("--wait-seconds", type=float, default=60.0, help="等待后端健康检查就绪秒数")
    parser.add_argument("--no-backdate", action="store_true", help="跳过近 7 日趋势历史时间回拨")
    parser.add_argument("--compose-project", default=compose_project, help="指定 docker compose 项目名（可选）")
    args = parser.parse_args(argv)

    client = ApiClient(args.base_url)
    print(f"[seed] 等待后端服务就绪 -> {client.base_url}")
    client.wait_healthy(args.wait_seconds)

    admin_login = client.must_ok(
        "POST",
        "/api/v1/auth/login",
        body={"account": args.admin_username, "password": args.admin_password},
    )
    admin_token: str = admin_login["token"]

    # 1. 注册/复用 5 个演示账号、补充个人简介并授予审核员角色
    users: dict[str, dict[str, str]] = {}
    for username, email, nickname, bio in ACCOUNTS:
        users[username] = ensure_seed_account(client, username, email, nickname, bio)

    roles = client.must_ok("GET", "/api/v1/admin/roles", token=admin_token)
    moderator_role = next((r for r in roles if r.get("code") == "ROLE_MODERATOR"), None)
    if not moderator_role:
        raise RuntimeError("未找到内置角色 ROLE_MODERATOR")
    client.must_ok(
        "PUT",
        f"/api/v1/admin/users/{users['seed_moderator']['userId']}/roles",
        body={"roleIds": [moderator_role["roleId"]]},
        token=admin_token,
    )
    print(f"[seed] 账号与角色就绪：{len(users)} 个账号（seed_moderator 已授予 ROLE_MODERATOR）")

    # 2. 注入分级敏感词（确保后续评论触发真实阿瓦隆影子隐藏）
    existing_words_page = client.must_ok(
        "GET", "/api/v1/admin/sensitive-words?page=1&pageSize=100", token=admin_token
    )
    existing_words = {item.get("word"): item for item in (existing_words_page.get("items") or [])}
    corrected_word_count = 0
    for word, level, category in SENSITIVE_WORDS:
        current = existing_words.get(word)
        if current is None:
            client.must_ok(
                "POST",
                "/api/v1/admin/sensitive-words",
                body={"word": word, "level": level, "category": category, "enabled": True},
                token=admin_token,
            )
            continue
        # 级别、分类或启用状态被改过时按目标状态纠偏，避免演示数据静默偏离规格。
        if (current.get("level"), current.get("category"), current.get("enabled")) != (
            level,
            category,
            True,
        ):
            client.must_ok(
                "PUT",
                f"/api/v1/admin/sensitive-words/{current['wordId']}",
                body={"word": word, "level": level, "category": category, "enabled": True},
                token=admin_token,
            )
            corrected_word_count += 1
    print(f"[seed] 敏感词就绪：{len(SENSITIVE_WORDS)} 条（其中纠偏 {corrected_word_count} 条）")

    # 3. 预签名直传媒体并按时间顺序发布 21 篇作品；已存在作品按标题复用，缺口补齐
    posts_by_key: dict[str, str] = {}
    uploaded_media_count = 0
    created_post_count = 0
    existing_posts_by_author: dict[tuple[str, str], str] = {}
    for username in users:
        for item in fetch_my_posts(client, users[username]["token"]):
            title = item.get("title") or ""
            post_id = item.get("postId") or item.get("id") or ""
            if title and post_id:
                key = (username, title)
                if key in existing_posts_by_author:
                    raise RuntimeError(
                        f"演示账号 {username} 下存在多条同名作品「{title}」"
                        f"（{existing_posts_by_author[key]} 与 {post_id}）："
                        "请先清理脏数据，种子脚本不自动挑选或删除"
                    )
                existing_posts_by_author[key] = post_id

    for spec in POST_SPECS:
        author = spec["author"]
        existing_post_id = existing_posts_by_author.get((author, spec["title"]))
        if existing_post_id:
            posts_by_key[spec["key"]] = existing_post_id
            continue
        author_token = users[author]["token"]
        asset_ids: list[str] = []
        for rel_path, mime, derived_rel in spec["media"]:
            file_path = SEED_DIR / rel_path
            derived_path = (SEED_DIR / derived_rel) if derived_rel else None
            extra: dict[str, Any] = {}
            if mime == "video/mp4":
                extra = {"width": 1280, "height": 720, "duration_seconds": 4.0}
            asset_id = client.upload_media(
                author_token,
                file_path,
                mime,
                derived_path=derived_path,
                **extra,
            )
            asset_ids.append(asset_id)
            uploaded_media_count += 1

        created_post = client.must_ok(
            "POST",
            "/api/v1/posts",
            body={
                "title": spec["title"],
                "content": spec["content"],
                "visibility": spec["visibility"],
                "tagNames": spec["tags"],
                "assetIds": asset_ids,
            },
            token=author_token,
        )
        posts_by_key[spec["key"]] = created_post["postId"]
        created_post_count += 1
        time.sleep(0.015)
    print(
        f"[seed] 媒体与作品就绪：新建 {created_post_count} 篇，复用 {len(posts_by_key) - created_post_count} 篇，"
        f"共 {len(posts_by_key)} 篇；本轮新增 {uploaded_media_count} 个媒体素材"
    )

    # 4. 建立关注关系（屿风 <-> 海盐互关；屿风 -> 林间单向关注）
    client.must_ok(
        "POST",
        f"/api/v1/users/{users['seed_haiyan']['userId']}/follow",
        token=users["seed_yufeng"]["token"],
    )
    client.must_ok(
        "POST",
        f"/api/v1/users/{users['seed_yufeng']['userId']}/follow",
        token=users["seed_haiyan"]["token"],
    )
    client.must_ok(
        "POST",
        f"/api/v1/users/{users['seed_linjian']['userId']}/follow",
        token=users["seed_yufeng"]["token"],
    )

    # 5. 点赞、收藏与 >=3 人真实评分（点亮 HOT 梯度、TOP_RATED 榜单与看板高分榜）
    like_plan = [
        ("camping_trio", ["seed_yufeng", "seed_haiyan", "seed_linjian", "seed_moderator"]),
        ("sunset_video", ["seed_yufeng", "seed_haiyan", "seed_linjian"]),
        ("qingdao_sea", ["seed_haiyan", "seed_linjian"]),
        ("pour_over", ["seed_haiyan"]),
    ]
    for post_key, likers in like_plan:
        pid = posts_by_key[post_key]
        for uname in likers:
            client.must_ok("POST", f"/api/v1/posts/{pid}/likes", token=users[uname]["token"])

    collect_plan = [
        ("camping_trio", ["seed_haiyan", "seed_linjian"]),
        ("sunset_video", ["seed_yufeng"]),
        ("qingdao_sea", ["seed_haiyan"]),
    ]
    for post_key, collectors in collect_plan:
        pid = posts_by_key[post_key]
        for uname in collectors:
            client.must_ok("POST", f"/api/v1/posts/{pid}/collects", token=users[uname]["token"])

    # 作者禁止给本人作品评分（40001），每篇均由 3 名非作者用户打分以满足 TOP_RATED >= 3 门槛
    rating_plan = [
        ("qingdao_sea", [("seed_haiyan", 5), ("seed_linjian", 5), ("seed_moderator", 5)]),
        ("sunset_video", [("seed_yufeng", 5), ("seed_linjian", 5), ("seed_moderator", 4)]),
        ("camping_trio", [("seed_haiyan", 5), ("seed_linjian", 4), ("seed_moderator", 4)]),
        ("coast_cycling", [("seed_yufeng", 4), ("seed_linjian", 4), ("seed_moderator", 4)]),
    ]
    for post_key, scores in rating_plan:
        pid = posts_by_key[post_key]
        for uname, score in scores:
            client.must_ok(
                "PUT",
                f"/api/v1/posts/{pid}/rating",
                body={"score": score},
                token=users[uname]["token"],
            )

    # 6. 两级评论 + 阿瓦隆影子隐藏样本 + 后台违规下架样本（按内容查重补齐）
    qingdao_id = posts_by_key["qingdao_sea"]
    root_1_id = ensure_comment(
        client,
        admin_token,
        qingdao_id,
        "栈桥晚风确实很舒服，下次可以去小麦岛看看日落。",
        users["seed_haiyan"]["token"],
        author_id=users["seed_haiyan"]["userId"],
    )
    reply_1_id = ensure_comment(
        client,
        admin_token,
        qingdao_id,
        "记下了，下次再去青岛一定安排上！",
        users["seed_yufeng"]["token"],
        author_id=users["seed_yufeng"]["userId"],
        parent_id=root_1_id,
    )
    ensure_comment(
        client,
        admin_token,
        qingdao_id,
        "台东夜市的烤鱿鱼配冰啤很不错。",
        users["seed_linjian"]["token"],
        author_id=users["seed_linjian"]["userId"],
        parent_id=root_1_id,
    )
    # 命中 NORMAL 敏感词「广告词样本」-> 自动进入 SHADOW_HIDDEN
    ensure_comment(
        client,
        admin_token,
        qingdao_id,
        "顺手留一条带广告词样本的评论，验证阿瓦隆影子隐藏。",
        users["seed_linjian"]["token"],
        author_id=users["seed_linjian"]["userId"],
    )
    # 后台下架评论样本
    ensure_comment(
        client,
        admin_token,
        qingdao_id,
        "这条评论用于演示后台违规下架状态。",
        users["seed_haiyan"]["token"],
        author_id=users["seed_haiyan"]["userId"],
        takedown=True,
    )

    video_id = posts_by_key["sunset_video"]
    video_root_id = ensure_comment(
        client,
        admin_token,
        video_id,
        "海面反光的颜色很稳，四秒刚刚好。",
        users["seed_yufeng"]["token"],
        author_id=users["seed_yufeng"]["userId"],
    )
    ensure_comment(
        client,
        admin_token,
        video_id,
        "那天云层刚好散开了一道口子。",
        users["seed_haiyan"]["token"],
        author_id=users["seed_haiyan"]["userId"],
        parent_id=video_root_id,
    )

    # 评论点赞、举报样本：让评论区默认即有热度与后台“只看被举报”数据
    for uname in ("seed_yufeng", "seed_linjian", "seed_moderator"):
        client.must_ok(
            "POST",
            f"/api/v1/comments/{root_1_id}/likes",
            token=users[uname]["token"],
        )
    client.must_ok(
        "POST",
        f"/api/v1/comments/{reply_1_id}/likes",
        token=users["seed_haiyan"]["token"],
    )
    client.must_ok(
        "POST",
        f"/api/v1/comments/{root_1_id}/reports",
        body={"reason": "不友善言论，请管理员核实。"},
        token=users["seed_linjian"]["token"],
    )
    print("[seed] 评论点赞与举报样本完成")
    print("[seed] 关注、点赞、收藏、评分与两级评论（含影子隐藏及下架样本）注入完成")

    # 7. 可选回拨近 1~6 天注册与活跃流水时间，点亮后台 7 日趋势折线图
    if not args.no_backdate:
        if backdate_activity_trends(
            pg_user=pg_user,
            pg_db=pg_db,
            compose_project=args.compose_project,
            post_ids=posts_by_key,
        ):
            print("[seed] 已回拨近 7 日注册与活跃时间分布（/dashboard 趋势图多日曲线已就绪）")

    print(
        f"[seed] 完成！前台账号 seed_yufeng / {SEED_PASSWORD}，后台账号 {args.admin_username} / {args.admin_password}"
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
