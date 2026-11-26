"""题库优先答题：先查题库直取答案，查不到再退回 LLM / 随机

## 为什么另写一套

zhs 自带的题库是**给 LLM 当提示源**用的（`format_hint()` → 塞进 prompt 让模型参考），
所以：

1. 必须配 LLM，没有 LLM 就 `init_question_bank` 直接返回 None，题库白配；
2. 题库里有标准答案也不直接用，还要让模型再"解读"一遍——多一次调用、还可能被改错。

这里按学习通那类做题脚本的做法反过来：**题库命中的题直接用题库答案提交**，
题库没有的才落到 LLM / 缓存排除 / 随机。

## 用法

```ini
[question_bank]
enabled = true
token   = 你的 enncy 题库 token      ; https://tk.enncy.cn 个人中心
url     = https://tk.enncy.cn/query
```

题库答案到选项的映射：先按「答案文本 == 选项内容」精确比；不行再按
「答案文本是否出现在选项内容里」；多选题按分隔符拆成多个答案分别映射。
"""

from __future__ import annotations

import hashlib
import json
import re
import sqlite3
import time
from pathlib import Path
from typing import Any

import httpx

_SPLIT = re.compile(r"[#\n\r;；,，、|]+")


class BankAnswer:
    __slots__ = ("raw", "parts", "from_ai")

    def __init__(self, raw: str, parts: list[str], from_ai: bool) -> None:
        self.raw = raw
        self.parts = parts
        self.from_ai = from_ai


class BankClient:
    """极简题库客户端（只做「题目 → 答案文本」这一件事）"""

    def __init__(self, token: str, url: str = "https://tk.enncy.cn/query",
                 timeout: float = 20.0, cache_path: str | Path | None = None) -> None:
        self.token = (token or "").strip()
        self.url = url or "https://tk.enncy.cn/query"
        self.hits = 0
        self.miss = 0
        self.errors = 0
        self.cache_hits = 0
        self.cache_path = Path(cache_path) if cache_path else None
        self._db = self._open_cache()
        self._http = httpx.Client(
            timeout=timeout,
            headers={"User-Agent": "Mozilla/5.0 (Windows NT 10.0; Win64; x64)"},
        )

    # ------------------------------------------------------------ 本地备份

    def _open_cache(self) -> sqlite3.Connection | None:
        """查过的题落地保存：命中的永久留，没命中的留 7 天

        文件放在当前档案的 state/ 下（跟着账号走，不进 git）。
        """
        if not self.cache_path:
            return None
        try:
            self.cache_path.parent.mkdir(parents=True, exist_ok=True)
            db = sqlite3.connect(str(self.cache_path), timeout=10)
            db.execute("""CREATE TABLE IF NOT EXISTS questions (
                qhash   TEXT PRIMARY KEY,
                title   TEXT NOT NULL,
                answer  TEXT,
                parts   TEXT,
                from_ai INTEGER DEFAULT 0,
                found   INTEGER DEFAULT 1,
                created REAL NOT NULL
            )""")
            db.commit()
            return db
        except Exception:  # noqa: BLE001,S110
            return None

    @staticmethod
    def _hash(title: str, qtype: str) -> str:
        return hashlib.sha256(f"{qtype}|{title}".encode("utf-8")).hexdigest()[:24]

    def _cache_get(self, qhash: str) -> BankAnswer | None | bool:
        """读缓存

        返回 BankAnswer = 命中；None = 查过但没答案；False = 没查过
        """
        if self._db is None:
            return False
        try:
            row = self._db.execute(
                "SELECT answer, parts, from_ai, found, created FROM questions WHERE qhash=?",
                (qhash,),
            ).fetchone()
        except Exception:  # noqa: BLE001
            return False
        if row is None:
            return False
        answer, parts_json, from_ai, found, created = row
        if not found:
            # 没答案的记录 7 天后过期（题库可能后来补录）
            if time.time() - float(created) > 7 * 86400:
                return False
            return None
        try:
            return BankAnswer(raw=answer, parts=json.loads(parts_json),
                              from_ai=bool(from_ai))
        except Exception:  # noqa: BLE001
            return False

    def _cache_put(self, qhash: str, title: str, qtype: str,
                   ans: BankAnswer | None) -> None:
        if self._db is None:
            return
        try:
            self._db.execute(
                "INSERT OR REPLACE INTO questions VALUES (?,?,?,?,?,?,?)",
                (qhash, title,
                 ans.raw if ans else "",
                 json.dumps(ans.parts, ensure_ascii=False) if ans else "[]",
                 1 if ans and ans.from_ai else 0,
                 1 if ans else 0,
                 time.time()),
            )
            self._db.commit()
        except Exception:  # noqa: BLE001,S110
            pass

    def cache_stats(self) -> tuple[int, int]:
        """(缓存里的总题数, 有答案的题数)"""
        if self._db is None:
            return 0, 0
        try:
            total = self._db.execute("SELECT COUNT(*) FROM questions").fetchone()[0]
            found = self._db.execute(
                "SELECT COUNT(*) FROM questions WHERE found=1").fetchone()[0]
            return int(total), int(found)
        except Exception:  # noqa: BLE001
            return 0, 0

    def close(self) -> None:
        try:
            self._http.close()
        except Exception:  # noqa: BLE001,S110
            pass
        try:
            if self._db is not None:
                self._db.close()
        except Exception:  # noqa: BLE001,S110
            pass

    # ------------------------------------------------------------ 查询

    def query(self, title: str, qtype: str = "") -> BankAnswer | None:
        """查一题；没答案返回 None

        enncy 题库响应：`{"code":1,"data":{"question":…,"answer":"A","times":…,"ai":false}}`
        `code=0` = 没查到（不扣次数）。
        """
        if not self.token or not title:
            return None

        # 先查本地备份，不重复请求（enncy 按次扣额度）
        qhash = self._hash(title, qtype)
        cached = self._cache_get(qhash)
        if cached is not False:
            self.cache_hits += 1
            if cached is None:
                self.miss += 1
            else:
                self.hits += 1
            return cached

        params = {"title": title[:400], "token": self.token}
        if qtype:
            params["type"] = qtype
        try:
            r = self._http.get(self.url, params=params)
            data = r.json()
        except Exception:  # noqa: BLE001
            self.errors += 1
            return None

        result: BankAnswer | None = None
        if isinstance(data, dict) and data.get("code") == 1:
            inner = data.get("data") or {}
            raw = str(inner.get("answer") or "").strip()
            parts = [p.strip() for p in _SPLIT.split(raw) if p.strip()]
            if raw and parts:
                result = BankAnswer(raw=raw, parts=parts,
                                    from_ai=bool(inner.get("ai")))

        # 无论有没有答案都落盘备份
        self._cache_put(qhash, title, qtype, result)
        if result is None:
            self.miss += 1
        else:
            self.hits += 1
        return result

    # ------------------------------------------------------------ 映射到选项

    @staticmethod
    def to_option_ids(answer: BankAnswer, options: list[Any],
                      multi: bool = False) -> str | None:
        """把题库答案映射成选项 id

        options 是 `HomeworkQuestionOption`（有 .id / .content）。
        匹配顺序：
        1. 答案原样就是选项 id（`A` / `B` 这种）
        2. 答案文本 == 选项内容（去掉空白和标点后）
        3. 答案文本包含在选项内容里，或反过来
        """
        if not options:
            return None

        def norm(s: str) -> str:
            return re.sub(r"[\s\u3000，。、；：“”‘’（）()\\[\\]【】.,;:!?\"']", "", str(s or "")).lower()

        by_id = {str(o.id).upper(): o.id for o in options}
        texts = [(norm(getattr(o, "content", "")), o.id) for o in options]

        picked: list[Any] = []
        for part in answer.parts:
            key = str(part).strip().upper()
            if key in by_id:
                picked.append(by_id[key])
                continue
            np = norm(part)
            if not np:
                continue
            hit = next((oid for txt, oid in texts if txt and txt == np), None)
            if hit is None:
                hit = next((oid for txt, oid in texts if txt and (np in txt or txt in np)), None)
            if hit is not None and hit not in picked:
                picked.append(hit)

        if not picked:
            return None
        if multi:
            return ",".join(str(x) for x in picked)
        return picked[0]
