#!/usr/bin/env python3
"""Headless stream-json & session bridge between AGY Pocket MiniApp and local `agy` CLI."""
import base64
from collections import deque
import glob
import json
import os
import re
import shlex
import signal
import sqlite3
import subprocess
import sys
import threading
import time
import urllib.error
import urllib.parse
import urllib.request

APP_DIR = os.path.dirname(os.path.abspath(__file__))
REQ_FILE = os.path.join(APP_DIR, "request.json")
RES_FILE = os.path.join(APP_DIR, "response.json")
PID_FILE = os.path.join(APP_DIR, "worker.pid")
RESP_DIR = os.path.join(APP_DIR, "responses")
REQS_DIR = os.path.join(APP_DIR, "requests")
PIDS_DIR = os.path.join(APP_DIR, "pids")
DAEMON_SCRIPT = os.path.join(APP_DIR, "acp_daemon.py")
DAEMON_PID_FILE = os.path.join(APP_DIR, "daemon.pid")
DAEMON_LOCK_FILE = os.path.join(APP_DIR, "daemon_start.lock")
DAEMON_LOG_FILE = os.path.join(APP_DIR, "daemon.log")
DAEMON_URL = "http://127.0.0.1:18923"
EXPECTED_DAEMON_VERSION = 23
WAKE_LOCK_CMD = "command -v termux-wake-lock >/dev/null 2>&1 && termux-wake-lock"
WAKE_UNLOCK_CMD = "command -v termux-wake-unlock >/dev/null 2>&1 && termux-wake-unlock"
MODELS_FILE = os.path.join(APP_DIR, "models.json")
QUOTA_FILE = os.path.join(APP_DIR, "quota.json")
CHATS_FILE = os.path.join(APP_DIR, "termux_chats.json")
CHAT_DETAIL_FILE = os.path.join(APP_DIR, "termux_chat_detail.json")
ATTACH_B64_FILE = os.path.join(APP_DIR, "attachment_upload.b64")
ATTACH_LIST_FILE = os.path.join(APP_DIR, "attachments_upload.json")
ATTACH_DIR = os.path.join(APP_DIR, "attachments")
SUMMARIES_DB = os.path.expanduser("~/.gemini/antigravity-cli/conversation_summaries.db")
DEFAULT_CWD = "/sdcard/Download"
FILE_TOOLS = {
    "view_file",
    "read_file",
    "replace_file_content",
    "multi_replace_file_content",
    "edit_file",
    "write_to_file",
    "write_file",
}

os.environ.setdefault("TMPDIR", "/data/data/com.termux/files/usr/tmp")
os.environ.setdefault("SSL_CERT_FILE", "/data/data/com.termux/files/usr/etc/tls/cert.pem")

TIER_SUFFIXES = ("-low", "-medium", "-high", "-xhigh")


def _safe_req_key(req_id):
    return "".join(ch for ch in str(req_id or "") if ch.isalnum() or ch in ("_", "-")) or "default"


def resp_file_for(req_id):
    return os.path.join(RESP_DIR, f"resp_{_safe_req_key(req_id)}.json")


def req_file_for(req_id):
    return os.path.join(REQS_DIR, f"req_{_safe_req_key(req_id)}.json")


def pid_file_for(req_id):
    return os.path.join(PIDS_DIR, f"agy_{_safe_req_key(req_id)}.pid")


def _prune_dir(folder, max_keep=24, max_age_sec=86400, tmp_age_sec=300):
    if not os.path.isdir(folder):
        return
    now = time.time()
    entries = []
    try:
        for name in os.listdir(folder):
            p = os.path.join(folder, name)
            if not os.path.isfile(p):
                continue
            try:
                mtime = os.path.getmtime(p)
            except OSError:
                continue
            if name.endswith(".tmp") or ".tmp." in name:
                if (now - mtime) > tmp_age_sec:
                    try:
                        os.remove(p)
                    except OSError:
                        pass
            elif (now - mtime) > max_age_sec:
                try:
                    os.remove(p)
                except OSError:
                    pass
            else:
                entries.append((mtime, p))
        if len(entries) > max_keep:
            entries.sort(key=lambda x: x[0], reverse=True)
            for _, old_p in entries[max_keep:]:
                try:
                    os.remove(old_p)
                except OSError:
                    pass
    except OSError:
        pass


def cleanup_stale_files(max_age_sec=300):
    now = time.time()
    for p in glob.glob(os.path.join(APP_DIR, "*.tmp*")):
        try:
            if os.path.isfile(p) and (now - os.path.getmtime(p)) > max_age_sec:
                os.remove(p)
        except OSError:
            pass
    for pattern in ("attachments_upload_*.json", "req_*.json", "btw_*.json"):
        for p in glob.glob(os.path.join(APP_DIR, pattern)):
            try:
                if os.path.isfile(p) and (now - os.path.getmtime(p)) > 3600:
                    os.remove(p)
            except OSError:
                pass
    _prune_dir(RESP_DIR, max_keep=24, max_age_sec=86400, tmp_age_sec=max_age_sec)
    _prune_dir(REQS_DIR, max_keep=24, max_age_sec=3600, tmp_age_sec=max_age_sec)
    _prune_dir(PIDS_DIR, max_keep=24, max_age_sec=86400, tmp_age_sec=max_age_sec)


def prune_old_attachments(max_keep=24, max_age_days=7):
    if not os.path.isdir(ATTACH_DIR):
        return
    try:
        entries = []
        now = time.time()
        max_age_sec = max_age_days * 86400
        for name in os.listdir(ATTACH_DIR):
            p = os.path.join(ATTACH_DIR, name)
            if os.path.isfile(p):
                try:
                    mtime = os.path.getmtime(p)
                except OSError:
                    continue
                if (now - mtime) > max_age_sec:
                    try:
                        os.remove(p)
                    except OSError:
                        pass
                else:
                    entries.append((mtime, p))
        if len(entries) > max_keep:
            entries.sort(key=lambda x: x[0], reverse=True)
            for _, old_p in entries[max_keep:]:
                try:
                    os.remove(old_p)
                except OSError:
                    pass
    except OSError:
        pass


def atomic_write(path, data):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    tmp = f"{path}.tmp.{os.getpid()}"
    try:
        with open(tmp, "w", encoding="utf-8") as f:
            json.dump(data, f, ensure_ascii=False)
        os.replace(tmp, path)
    except Exception:
        try:
            if os.path.exists(tmp):
                os.remove(tmp)
        except OSError:
            pass
        raise


def _active_pid_files():
    out = []
    if os.path.isdir(PIDS_DIR):
        for fn in os.listdir(PIDS_DIR):
            if fn.endswith(".pid"):
                out.append(os.path.join(PIDS_DIR, fn))
    return out


def _kill_pid_file(pf):
    if not os.path.exists(pf):
        return
    try:
        with open(pf, "r", encoding="utf-8") as f:
            pid = int(f.read().strip())
        if pid > 0 and os.getpgid(pid) == pid:
            os.killpg(pid, signal.SIGTERM)
    except Exception:
        pass
    try:
        os.remove(pf)
    except OSError:
        pass


def stop_running(req_id=""):
    if req_id:
        _kill_pid_file(pid_file_for(req_id))
        return
    _kill_pid_file(PID_FILE)
    for pf in _active_pid_files():
        _kill_pid_file(pf)


def write_turn_state(req_id, state):
    atomic_write(resp_file_for(req_id), state)
    if len(_active_pid_files()) <= 1:
        try:
            atomic_write(RES_FILE, state)
        except Exception:
            pass


def notify_bg(title, body):
    """Send a non-blocking Termux:API notification when Alerts is set to Termux."""
    clean_title = str(title or "AGY Pocket").strip()[:80]
    clean_body = " ".join(str(body or "Reply ready").splitlines()).strip()[:180] or "Reply ready"
    try:
        proc = subprocess.Popen(
            [
                "termux-notification",
                "--id", "agy_pocket_bg",
                "--title", clean_title,
                "--content", clean_body,
                "--priority", "high",
            ],
            stdin=subprocess.DEVNULL,
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
            start_new_session=True,
        )
        try:
            proc.wait(timeout=6.0)
        except subprocess.TimeoutExpired:
            try:
                os.killpg(proc.pid, signal.SIGKILL)
            except Exception:
                try:
                    proc.kill()
                except Exception:
                    pass
    except Exception:
        pass


def set_wake_lock(acquire):
    """Disabled: leave wake lock untouched unless user acquires it manually."""
    return


def fetch_models():
    try:
        proc = subprocess.run(
            ["agy", "models"],
            stdin=subprocess.DEVNULL,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            text=True,
            timeout=25,
        )
        models = []
        for line in proc.stdout.splitlines():
            clean = re.sub(r"\x1b\[[0-9;]*[A-Za-z]|\r", "", line).strip()
            parts = re.split(r"\s{2,}|\t", clean, maxsplit=1)
            if len(parts) == 2 and parts[0] and not parts[0].startswith("Fetching"):
                models.append({"id": parts[0].strip(), "label": parts[1].strip()})
        out = {"ok": bool(models), "models": models, "updatedAt": time.time()}
        if not models:
            out["error"] = proc.stderr.strip() or "No models returned"
        atomic_write(MODELS_FILE, out)
        print("__AGY_MODELS__" + json.dumps(out, ensure_ascii=False), flush=True)
    except Exception as exc:
        out = {"ok": False, "error": str(exc)}
        atomic_write(MODELS_FILE, out)
        print("__AGY_MODELS__" + json.dumps(out, ensure_ascii=False), flush=True)


def fetch_quota():
    try:
        proc = subprocess.run(
            ["agy", "usage", "--json"],
            stdin=subprocess.DEVNULL,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            text=True,
            timeout=35,
        )
        raw = proc.stdout.strip()
        parsed = json.loads(raw) if raw else {}
        data = (parsed.get("command") or {}).get("data") or {}
        groups = data.get("groups") or []
        out = {
            "ok": parsed.get("status") == "SUCCESS" and bool(groups),
            "groups": groups,
            "description": data.get("description") or "",
            "updatedAt": time.time(),
        }
        if not out["ok"]:
            out["error"] = proc.stderr.strip() or parsed.get("error") or "No quota data returned"
        atomic_write(QUOTA_FILE, out)
        print("__AGY_QUOTA__" + json.dumps(out, ensure_ascii=False), flush=True)
    except Exception as exc:
        out = {"ok": False, "error": str(exc), "groups": [], "updatedAt": time.time()}
        try:
            atomic_write(QUOTA_FILE, out)
        except Exception:
            pass
        print("__AGY_QUOTA__" + json.dumps(out, ensure_ascii=False), flush=True)


def _first_line(text):
    lines = str(text or "").strip().splitlines()
    return lines[0].strip() if lines else ""


def list_chats():
    try:
        if not os.path.exists(SUMMARIES_DB):
            out = {"ok": False, "error": "No Termux AGY database found", "chats": []}
            atomic_write(CHATS_FILE, out)
            print("__AGY_CHATS__" + json.dumps(out, ensure_ascii=False), flush=True)
            return

        con = sqlite3.connect(f"file:{SUMMARIES_DB}?mode=ro", uri=True, timeout=5)
        try:
            rows = con.execute(
                """
                SELECT conversation_id, title, preview, step_count, last_modified_time
                FROM conversation_summaries
                WHERE parent_conversation_id = ''
                  AND (title != '' OR preview != '')
                ORDER BY last_modified_time DESC
                LIMIT 30
                """
            ).fetchall()
        finally:
            con.close()

        chats = []
        for cid, title, preview, steps, mod_time in rows:
            label = (title or "").strip() or _first_line(preview)
            if len(label) > 72:
                label = label[:72] + "..."
            chats.append({
                "id": cid,
                "title": label or cid[:8],
                "preview": (preview or "").strip()[:140],
                "steps": int(steps or 0),
                "updatedAt": str(mod_time or "")[:19].replace("T", " "),
            })

        out = {"ok": True, "chats": chats}
        atomic_write(CHATS_FILE, out)
        print("__AGY_CHATS__" + json.dumps(out, ensure_ascii=False), flush=True)
    except Exception as exc:
        out = {"ok": False, "error": str(exc), "chats": []}
        atomic_write(CHATS_FILE, out)
        print("__AGY_CHATS__" + json.dumps(out, ensure_ascii=False), flush=True)


def _parse_step_slices(text, offsets_raw, role):
    """Slice FTS body text into (step_idx, role, chunk_text) using byte offsets."""
    if not text:
        return []
    raw_bytes = text.encode("utf-8")
    if isinstance(offsets_raw, bytes):
        offsets_raw = offsets_raw.decode("utf-8", errors="ignore")
    pairs = []
    if offsets_raw:
        try:
            parsed = json.loads(offsets_raw)
            if isinstance(parsed, list):
                pairs = [(int(p[0]), int(p[1])) for p in parsed if isinstance(p, list) and len(p) >= 2]
        except Exception:
            pairs = []
    if not pairs:
        cleaned = text.strip()
        return [(0, role, cleaned)] if cleaned else []

    pairs.sort(key=lambda x: x[1])
    out = []
    for i, (step_idx, start) in enumerate(pairs):
        end = pairs[i + 1][1] if i + 1 < len(pairs) else len(raw_bytes)
        if start < 0 or start >= len(raw_bytes) or end <= start:
            continue
        chunk = raw_bytes[start:end].decode("utf-8", errors="replace").strip()
        if chunk:
            out.append((step_idx, role, chunk))
    return out


def _clean_user_transcript_text(raw):
    txt = str(raw or "")
    m = re.search(r"<USER_REQUEST>\s*([\s\S]*?)\s*</USER_REQUEST>", txt)
    if m:
        return m.group(1).strip()
    txt = re.sub(r"<ADDITIONAL_METADATA>[\s\S]*?</ADDITIONAL_METADATA>", "", txt)
    txt = re.sub(r"<USER_SETTINGS_CHANGE>[\s\S]*?</USER_SETTINGS_CHANGE>", "", txt)
    return txt.strip()


def _load_messages_from_transcript(cid):
    """Read complete user/assistant messages from Termux AGY's live transcript.jsonl."""
    if not cid or not re.match(r"^[a-fA-F0-9-]{8,64}$", cid):
        return []
    logs_dir = os.path.expanduser(f"~/.gemini/antigravity-cli/brain/{cid}/.system_generated/logs")
    compact_path = os.path.join(logs_dir, "transcript.jsonl")
    full_path = os.path.join(logs_dir, "transcript_full.jsonl")
    if not os.path.isfile(compact_path) and not os.path.isfile(full_path):
        return []
    src_path = compact_path if os.path.isfile(compact_path) else full_path
    entries = []
    truncated_steps = set()
    try:
        with open(src_path, "r", encoding="utf-8", errors="replace") as f:
            for ln in f:
                ln = ln.strip()
                if not ln:
                    continue
                try:
                    obj = json.loads(ln)
                except Exception:
                    continue
                t = obj.get("type")
                if t not in ("USER_INPUT", "PLANNER_RESPONSE"):
                    continue
                if t == "USER_INPUT" and obj.get("source") not in (None, "", "USER_EXPLICIT"):
                    continue
                if src_path == compact_path and "content" in (obj.get("truncated_fields") or []):
                    truncated_steps.add(obj.get("step_index"))
                entries.append(obj)
    except Exception:
        return []

    if truncated_steps and os.path.isfile(full_path):
        full_map = {}
        try:
            with open(full_path, "r", encoding="utf-8", errors="replace") as f:
                for ln in f:
                    ln = ln.strip()
                    if not ln:
                        continue
                    try:
                        obj = json.loads(ln)
                    except Exception:
                        continue
                    sidx = obj.get("step_index")
                    if sidx in truncated_steps and isinstance(obj.get("content"), str):
                        full_map[sidx] = obj["content"]
                        if len(full_map) >= len(truncated_steps):
                            break
        except Exception:
            pass
        if full_map:
            for obj in entries:
                if obj.get("step_index") in full_map:
                    obj["content"] = full_map[obj["step_index"]]

    messages = []
    for obj in entries:
        t = obj.get("type")
        if t == "USER_INPUT":
            body = _clean_user_transcript_text(obj.get("content") or "")
            if not body:
                continue
            if messages and messages[-1]["role"] == "user":
                messages[-1]["text"] += "\n\n" + body
            else:
                messages.append({"role": "user", "text": body})
        elif t == "PLANNER_RESPONSE":
            body = str(obj.get("content") or "").strip()
            if not body:
                continue
            inp = int(obj.get("input_tokens") or 0)
            out_t = int(obj.get("output_tokens") or 0)
            cache = int(obj.get("cache_read_tokens") or 0)
            total = inp + out_t + cache
            if messages and messages[-1]["role"] == "assistant":
                messages[-1]["text"] += "\n\n" + body
                if total:
                    messages[-1]["usage"] = {
                        "input": inp,
                        "output": out_t,
                        "thinking": 0,
                        "cacheRead": cache,
                        "total": total,
                    }
                    messages[-1]["tokens"] = total
            else:
                msg = {
                    "role": "assistant",
                    "text": body,
                    "status": "done",
                    "phase": "Termux",
                }
                if total:
                    msg["usage"] = {
                        "input": inp,
                        "output": out_t,
                        "thinking": 0,
                        "cacheRead": cache,
                        "total": total,
                    }
                    msg["tokens"] = total
                messages.append(msg)
    return messages


def load_chat(cid):
    try:
        title = ""
        preview = ""
        steps = 0
        fts_rows = []
        if os.path.exists(SUMMARIES_DB):
            con = sqlite3.connect(f"file:{SUMMARIES_DB}?mode=ro", uri=True, timeout=5)
            try:
                meta = con.execute(
                    "SELECT title, preview, step_count FROM conversation_summaries WHERE conversation_id = ?",
                    (cid,),
                ).fetchone()
                if meta:
                    title = (meta[0] or "").strip() or _first_line(meta[1])
                    preview = (meta[1] or "").strip()
                    steps = int(meta[2] or 0)
                fts_rows = con.execute(
                    """
                    SELECT c8, c9, c13, c14
                    FROM conversations_fts_content
                    WHERE c0 = ?
                    ORDER BY c2 ASC, id ASC
                    """,
                    (cid,),
                ).fetchall()
            finally:
                con.close()

        # Prefer live transcript.jsonl because recent Termux chats often have 0 rows in FTS.
        messages = _load_messages_from_transcript(cid)
        if not messages and fts_rows:
            turns = []
            for u_off, a_off, u_txt, a_txt in fts_rows:
                turns.extend(_parse_step_slices(u_txt, u_off, "user"))
                turns.extend(_parse_step_slices(a_txt, a_off, "assistant"))

            turns.sort(key=lambda x: x[0])

            # Merge consecutive same-role entries only if separated across chunks without interleaving
            for _, role, body in turns:
                if messages and messages[-1]["role"] == role:
                    messages[-1]["text"] += "\n\n" + body
                else:
                    msg = {"role": role, "text": body}
                    if role == "assistant":
                        msg["status"] = "done"
                        msg["phase"] = "Termux"
                    messages.append(msg)

        if len(messages) > 60:
            messages = messages[-60:]
        if not messages and preview:
            messages.append({"role": "user", "text": preview})

        out = {
            "ok": True,
            "conversationId": cid,
            "title": title[:44] if title else cid[:8],
            "steps": steps,
            "messages": messages,
        }
        atomic_write(CHAT_DETAIL_FILE, out)
        print("__AGY_CHAT_DETAIL__" + json.dumps(out, ensure_ascii=False), flush=True)
    except Exception as exc:
        out = {"ok": False, "error": str(exc)}
        atomic_write(CHAT_DETAIL_FILE, out)
        print("__AGY_CHAT_DETAIL__" + json.dumps(out, ensure_ascii=False), flush=True)


def rename_chat(cid, raw_title, is_b64=False):
    if not cid or not re.match(r"^[a-fA-F0-9-]{8,64}$", cid):
        print("__AGY_RENAME__" + json.dumps({"ok": False, "error": "Invalid conversation ID"}), flush=True)
        return
    try:
        if is_b64:
            title = base64.b64decode(raw_title).decode("utf-8", errors="replace")
        else:
            title = raw_title
        title = " ".join(str(title or "").splitlines()).strip()[:120]
        if not title:
            print("__AGY_RENAME__" + json.dumps({"ok": False, "error": "Empty title"}), flush=True)
            return

        if os.path.exists(SUMMARIES_DB):
            con = sqlite3.connect(SUMMARIES_DB, timeout=5)
            try:
                con.execute("UPDATE conversation_summaries SET title = ? WHERE conversation_id = ?", (title, cid))
                con.commit()
            finally:
                con.close()

        ann_dir = os.path.expanduser("~/.gemini/antigravity-cli/annotations")
        os.makedirs(ann_dir, exist_ok=True)
        pbtxt = os.path.join(ann_dir, f"{cid}.pbtxt")
        pb_val = title.replace("\\", "\\\\").replace('"', '\\"')
        new_line = f'title:"{pb_val}"'
        if os.path.isfile(pbtxt):
            with open(pbtxt, "r", encoding="utf-8", errors="replace") as f:
                existing = f.read()
            if re.search(r'^title\s*:', existing, flags=re.MULTILINE):
                updated = re.sub(r'^title\s*:.*$', new_line, existing, count=1, flags=re.MULTILINE)
            else:
                updated = new_line + ("\n" + existing if existing.strip() else "")
        else:
            updated = new_line
        with open(pbtxt, "w", encoding="utf-8") as f:
            f.write(updated)

        print("__AGY_RENAME__" + json.dumps({"ok": True, "conversationId": cid, "title": title}, ensure_ascii=False), flush=True)
    except Exception as exc:
        print("__AGY_RENAME__" + json.dumps({"ok": False, "error": str(exc)}), flush=True)


def _delete_chat_files(cid):
    """Remove a conversation from local summaries DB and disk directories."""
    import shutil
    if not cid or not re.match(r"^[a-fA-F0-9-]{8,64}$", cid):
        return False, "Invalid conversation ID"
    if os.path.exists(SUMMARIES_DB):
        con = sqlite3.connect(SUMMARIES_DB, timeout=5)
        try:
            con.execute("DELETE FROM conversation_summaries WHERE conversation_id = ?", (cid,))
            con.execute("DELETE FROM conversation_parents WHERE conversation_id = ? OR parent_id = ?", (cid, cid))
            try:
                con.execute("DELETE FROM conversations_fts WHERE conversation_id = ?", (cid,))
            except Exception:
                pass
            con.commit()
        finally:
            con.close()

    pbtxt = os.path.expanduser(f"~/.gemini/antigravity-cli/annotations/{cid}.pbtxt")
    if os.path.isfile(pbtxt):
        os.remove(pbtxt)

    conv_dir = os.path.expanduser("~/.gemini/antigravity-cli/conversations")
    for ext in ("", ".db", ".db-wal", ".db-shm"):
        p = os.path.join(conv_dir, f"{cid}{ext}")
        if os.path.isfile(p):
            os.remove(p)

    brain_dir = os.path.expanduser(f"~/.gemini/antigravity-cli/brain/{cid}")
    if os.path.isdir(brain_dir):
        shutil.rmtree(brain_dir, ignore_errors=True)
    return True, ""


def purge_chat_pocket(cid="", req_ids=None, attach_paths=None):
    """Remove all AGY Pocket files/memory for a chat WITHOUT touching Termux DB."""
    cid = str(cid or "").strip()
    rids = {str(x).strip() for x in (req_ids or []) if str(x).strip()}
    safe_rids = {_safe_req_key(r) for r in rids if _safe_req_key(r)}

    try:
        if _daemon_health(0.4):
            _daemon_post(
                "/purge_chat",
                {"conversationId": cid, "requestIds": list(rids), "attachmentPaths": list(attach_paths or [])},
                timeout=2.0,
            )
    except Exception:
        pass

    for rid in list(rids):
        stop_running(rid)

    removed = 0
    if os.path.isdir(RESP_DIR):
        for name in list(os.listdir(RESP_DIR)):
            if not name.endswith(".json"):
                continue
            p = os.path.join(RESP_DIR, name)
            stem = name[:-5]
            rid_from_name = stem[5:] if stem.startswith("resp_") else ""
            match = bool(rid_from_name and rid_from_name in safe_rids)
            if not match and cid:
                try:
                    with open(p, "r", encoding="utf-8") as f:
                        data = json.load(f)
                    if isinstance(data, dict) and str(data.get("conversationId") or "") == cid:
                        match = True
                        if data.get("requestId"):
                            safe_rids.add(_safe_req_key(data["requestId"]))
                except Exception:
                    pass
            if match:
                if rid_from_name:
                    safe_rids.add(rid_from_name)
                try:
                    os.remove(p)
                    removed += 1
                except OSError:
                    pass

    for single_path in (RES_FILE, CHAT_DETAIL_FILE):
        if not os.path.isfile(single_path):
            continue
        try:
            with open(single_path, "r", encoding="utf-8") as f:
                data = json.load(f)
            if isinstance(data, dict):
                dcid = str(data.get("conversationId") or "")
                drid = _safe_req_key(data.get("requestId")) if data.get("requestId") else ""
                if (cid and dcid == cid) or (drid and drid in safe_rids):
                    os.remove(single_path)
                    removed += 1
        except Exception:
            pass

    attach_root = os.path.realpath(ATTACH_DIR) + os.sep
    if os.path.isdir(ATTACH_DIR):
        for ap in (attach_paths or []):
            ps = str(ap or "").strip()
            if not ps:
                continue
            try:
                rp = os.path.realpath(ps)
                if rp.startswith(attach_root) and os.path.isfile(rp):
                    os.remove(rp)
                    removed += 1
            except OSError:
                pass
        if safe_rids:
            for name in list(os.listdir(ATTACH_DIR)):
                if not name.startswith("img_"):
                    continue
                for rid in safe_rids:
                    if name.startswith(f"img_{rid}_") or name == f"img_{rid}.jpg":
                        try:
                            os.remove(os.path.join(ATTACH_DIR, name))
                            removed += 1
                        except OSError:
                            pass
                        break

    if os.path.isdir(PIDS_DIR):
        for rid in safe_rids:
            pf = os.path.join(PIDS_DIR, f"agy_{rid}.pid")
            if os.path.isfile(pf):
                try:
                    os.remove(pf)
                    removed += 1
                except OSError:
                    pass

    print("__AGY_PURGE__" + json.dumps({"ok": True, "removed": removed}), flush=True)


def delete_chat(cid):
    try:
        ok, err = _delete_chat_files(cid)
        if not ok:
            print("__AGY_DEL__" + json.dumps({"ok": False, "error": err}), flush=True)
            return
        print("__AGY_DEL__" + json.dumps({"ok": True, "conversationId": cid}), flush=True)
    except Exception as exc:
        print("__AGY_DEL__" + json.dumps({"ok": False, "error": str(exc)}), flush=True)


def sync_global_model(model_id):
    """Sync the selected model to AGY CLI's global settings.json."""
    try:
        label = model_id
        if os.path.isfile(MODELS_FILE):
            with open(MODELS_FILE, "r", encoding="utf-8") as f:
                for m in json.load(f).get("models", []):
                    if m.get("id") == model_id and m.get("label"):
                        label = m["label"]
                        break
        settings_path = os.path.expanduser("~/.gemini/antigravity-cli/settings.json")
        if os.path.isfile(settings_path):
            with open(settings_path, "r", encoding="utf-8") as f:
                data = json.load(f)
            if data.get("model") != label:
                data["model"] = label
                atomic_write(settings_path, data)
    except Exception:
        pass


def run_chat(req):
    req_id = req.get("requestId", int(time.time() * 1000))
    prompt = (req.get("prompt") or "").strip()

    attach_paths = []
    for p in (req.get("attachmentPaths") or []):
        ps = str(p or "").strip()
        if ps and os.path.isfile(ps) and ps not in attach_paths:
            attach_paths.append(ps)
    single_path = str(req.get("attachmentPath") or "").strip()
    if single_path and os.path.isfile(single_path) and single_path not in attach_paths:
        attach_paths.append(single_path)

    inline_items = req.get("attachments")
    if isinstance(inline_items, list) and inline_items:
        os.makedirs(ATTACH_DIR, exist_ok=True)
        for idx, item in enumerate(inline_items):
            b64_data = str(item.get("b64") or "").strip() if isinstance(item, dict) else ""
            if "," in b64_data and b64_data.startswith("data:"):
                b64_data = b64_data.split(",", 1)[1]
            if b64_data:
                out_p = os.path.join(ATTACH_DIR, f"img_{req_id}_{idx}.jpg")
                with open(out_p, "wb") as out_f:
                    out_f.write(base64.b64decode(b64_data))
                attach_paths.append(out_p)

    per_req_upload = os.path.join(APP_DIR, f"attachments_upload_{req_id}.json")
    upload_src = per_req_upload if os.path.isfile(per_req_upload) else (ATTACH_LIST_FILE if req.get("hasAttachments") and os.path.isfile(ATTACH_LIST_FILE) else "")
    if upload_src:
        try:
            with open(upload_src, "r", encoding="utf-8") as f:
                items = json.load(f)
            if isinstance(items, list):
                os.makedirs(ATTACH_DIR, exist_ok=True)
                for idx, item in enumerate(items):
                    b64_data = str(item.get("b64") or "").strip() if isinstance(item, dict) else ""
                    if "," in b64_data and b64_data.startswith("data:"):
                        b64_data = b64_data.split(",", 1)[1]
                    if b64_data:
                        out_p = os.path.join(ATTACH_DIR, f"img_{req_id}_{idx}.jpg")
                        with open(out_p, "wb") as out_f:
                            out_f.write(base64.b64decode(b64_data))
                        attach_paths.append(out_p)
        except Exception:
            pass
        finally:
            try:
                os.remove(upload_src)
            except OSError:
                pass
    elif req.get("hasAttachment") and os.path.isfile(ATTACH_B64_FILE):
        try:
            with open(ATTACH_B64_FILE, "r", encoding="utf-8") as f:
                b64_data = f.read().strip()
            if "," in b64_data and b64_data.startswith("data:"):
                b64_data = b64_data.split(",", 1)[1]
            if b64_data:
                os.makedirs(ATTACH_DIR, exist_ok=True)
                out_p = os.path.join(ATTACH_DIR, f"img_{req_id}.jpg")
                with open(out_p, "wb") as out_f:
                    out_f.write(base64.b64decode(b64_data))
                attach_paths.append(out_p)
        except Exception:
            pass
        finally:
            try:
                os.remove(ATTACH_B64_FILE)
            except OSError:
                pass

    if attach_paths:
        prune_old_attachments()

    if len(attach_paths) == 1:
        prompt = f"[Attached image — inspect with read_file/view_file: {attach_paths[0]}]\n\n{prompt}"
    elif len(attach_paths) > 1:
        lines = "\n".join(f"- {p}" for p in attach_paths)
        prompt = f"[Attached images — inspect with read_file/view_file:\n{lines}\n]\n\n{prompt}"

    if not prompt:
        write_turn_state(req_id, {"requestId": req_id, "status": "error", "error": "Empty prompt."})
        return

    req_pid_file = pid_file_for(req_id)
    stop_running(req_id)
    set_wake_lock(True)

    cwd = req.get("cwd") or DEFAULT_CWD
    if not os.path.isdir(cwd):
        cwd = os.path.expanduser("~")

    cmd = ["agy", "-p", prompt, "--output-format", "stream-json"]
    if req.get("conversationId"):
        cmd.extend(["--resume", str(req["conversationId"])])
    elif req.get("continueLast"):
        cmd.append("--continue")

    model = str(req.get("model") or "").strip()
    effort = str(req.get("effort") or "").strip()
    if model:
        cmd.extend(["--model", model])
    # Tiered model IDs (e.g. gemini-4-hydrogen-high) reject a separate --effort flag
    if effort and not model.endswith(TIER_SUFFIXES):
        cmd.extend(["--effort", effort])

    cmd.append("--dangerously-skip-permissions")

    if req.get("disableSlash"):
        cmd.append("--disable-slash-commands")

    state = {
        "requestId": req_id,
        "status": "running",
        "phase": "Starting AGY...",
        "conversationId": req.get("conversationId") or "",
        "text": "",
        "thoughts": "",
        "tools": [],
        "steps": [],
        "trace": [],
        "duration": 0.0,
        "tokens": 0,
        "usage": {"input": 0, "output": 0, "thinking": 0, "cacheRead": 0, "total": 0},
        "error": "",
        "workerPid": os.getpid(),
        "agyPid": 0,
        "updatedAt": time.time(),
    }
    write_turn_state(req_id, state)

    started = time.time()
    last_flush = 0.0
    stderr_lines = deque(maxlen=30)
    proc = None

    def _on_term_signal(signum, _frame):
        state["status"] = "error"
        state["phase"] = "Interrupted"
        state["error"] = f"Worker stopped (signal {signum}). Tap Retry."
        state["duration"] = round(time.time() - started, 2)
        state["updatedAt"] = time.time()
        try:
            write_turn_state(req_id, state)
        except Exception:
            pass
        if proc and proc.poll() is None:
            try:
                os.killpg(os.getpgid(proc.pid), signal.SIGTERM)
            except Exception:
                pass
        try:
            if os.path.exists(req_pid_file):
                os.remove(req_pid_file)
        except OSError:
            pass
        if len(_active_pid_files()) == 0:
            set_wake_lock(False)
        sys.exit(128 + signum)

    signal.signal(signal.SIGTERM, _on_term_signal)
    signal.signal(signal.SIGHUP, _on_term_signal)

    def _drain_stderr(pipe):
        try:
            for ln in pipe:
                s = ln.strip()
                if s:
                    stderr_lines.append(s)
        except Exception:
            pass

    try:
        proc = subprocess.Popen(
            cmd,
            cwd=cwd,
            stdin=subprocess.DEVNULL,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            text=True,
            bufsize=1,
            start_new_session=True,
        )
        threading.Thread(target=_drain_stderr, args=(proc.stderr,), daemon=True).start()
        state["agyPid"] = proc.pid
        write_turn_state(req_id, state)
        os.makedirs(PIDS_DIR, exist_ok=True)
        with open(req_pid_file, "w", encoding="utf-8") as f:
            f.write(str(proc.pid))

        for raw_line in proc.stdout:
            line = raw_line.strip()
            if not line:
                continue
            try:
                evt = json.loads(line)
            except json.JSONDecodeError:
                continue

            kind = evt.get("event")
            if kind == "init":
                cid = evt.get("conversation_id") or evt.get("init", {}).get("conversation_id")
                if cid:
                    state["conversationId"] = cid
                state["phase"] = "Thinking..."
            elif kind == "step_update":
                su = evt.get("step_update") or {}
                stype = su.get("step_type", "")
                sstate = su.get("state", "")
                if su.get("conversation_id"):
                    state["conversationId"] = su["conversation_id"]

                if stype == "thinking":
                    delta = su.get("text_delta") or su.get("thought") or ""
                    if delta:
                        state["thoughts"] += delta
                    state["phase"] = "Reasoning..."
                    if not state["trace"] or state["trace"][-1].get("kind") != "thinking":
                        state["trace"].append({"kind": "thinking", "label": "Reasoning", "detail": ""})
                elif stype == "agent_response":
                    delta = su.get("text_delta") or ""
                    if delta:
                        state["text"] += delta
                    state["phase"] = "Writing..." if sstate == "ACTIVE" else "Finishing..."
                elif stype and stype not in ("user_input", "system_message"):
                    raw_tool_name = (su.get("tool_name") or stype).strip()
                    tool_info = su.get("tool_info") or {}
                    params = tool_info.get("parameters") or {}
                    if raw_tool_name == "update_steps":
                        if isinstance(params, dict) and isinstance(params.get("steps"), list):
                            norm_steps = []
                            for item in params["steps"]:
                                if isinstance(item, dict) and item.get("title"):
                                    norm_steps.append({
                                        "title": str(item.get("title") or "").strip(),
                                        "status": str(item.get("status") or "pending").lower(),
                                    })
                            if norm_steps:
                                state["steps"] = norm_steps
                                state["phase"] = "Updating plan..."
                        continue
                    label = raw_tool_name.replace("_", " ").strip()
                    is_file_tool = raw_tool_name in FILE_TOOLS
                    detail_parts = []
                    for key in ("CommandLine", "Path", "AbsolutePath", "TargetFile", "DirectoryPath", "SearchPath", "Query", "Pattern", "Url", "Prompt"):
                        if params.get(key):
                            val = str(params[key]).strip()
                            if key in ("Path", "AbsolutePath", "TargetFile") and "/" in val and len(val) > 34:
                                val = "/".join(val.replace("\\", "/").split("/")[-2:])
                            detail_parts.append(val)
                            break
                    if not detail_parts and isinstance(params, dict):
                        for k, v in list(params.items())[:2]:
                            if v not in (None, "", []):
                                detail_parts.append(f"{k}={str(v).strip()[:60]}")
                    detail = " ".join(detail_parts).strip()[:150]

                    raw_out = ""
                    if not is_file_tool:
                        raw_out = str(tool_info.get("output") or "").strip()
                        if raw_out:
                            out_lines = [ln for ln in raw_out.splitlines() if not ln.startswith(("Created At:", "Completed At:"))]
                            raw_out = "\n".join(out_lines).strip()
                            if len(raw_out) > 450:
                                raw_out = raw_out[:450] + "\n... (truncated)"

                    step_idx = su.get("step_index")
                    dur = su.get("duration_seconds")
                    dur_s = round(float(dur), 2) if dur is not None else None

                    is_note = raw_tool_name == "error_message"
                    if is_note:
                        label = "Command note"
                        if not raw_out:
                            err_obj = su.get("error_message") or su.get("error") or su.get("text") or ""
                            if isinstance(err_obj, dict):
                                err_obj = err_obj.get("message") or err_obj.get("error") or json.dumps(err_obj)
                            raw_out = str(err_obj).strip()[:450]
                    else:
                        state["phase"] = f"Running {label}..." + (f" ({detail[:42]})" if detail else "")
                        if label not in state["tools"]:
                            state["tools"].append(label)

                    existing = next((item for item in state["trace"] if step_idx is not None and item.get("stepIndex") == step_idx), None)
                    if existing is None and is_file_tool and detail:
                        existing = next(
                            (item for item in reversed(state["trace"]) if item.get("kind") == "tool" and item.get("label") == label and item.get("detail") == detail),
                            None,
                        )
                        if existing is not None:
                            existing["stepIndex"] = step_idx
                            existing["count"] = int(existing.get("count") or 1) + 1

                    if existing is not None:
                        if detail:
                            existing["detail"] = detail
                        if raw_out:
                            existing["output"] = raw_out
                        existing["state"] = sstate or existing.get("state") or "ACTIVE"
                        if dur_s is not None:
                            existing["duration"] = dur_s
                    else:
                        state["trace"].append({
                            "stepIndex": step_idx,
                            "kind": "note" if is_note else "tool",
                            "label": label,
                            "detail": detail,
                            "output": raw_out,
                            "state": "DONE" if is_note else (sstate or "ACTIVE"),
                            "duration": dur_s,
                            "count": 1,
                        })
                su_usage = su.get("usage") or {}
                if su_usage:
                    state["usage"] = {
                        "input": int(su_usage.get("input_tokens") or 0),
                        "output": int(su_usage.get("output_tokens") or 0),
                        "thinking": int(su_usage.get("thinking_tokens") or 0),
                        "cacheRead": int(su_usage.get("cache_read_tokens") or 0),
                        "total": int(su_usage.get("total_tokens") or 0),
                    }
                    state["tokens"] = state["usage"]["total"]
                    if state["trace"] and state["trace"][-1].get("kind") == "thinking" and state["usage"]["thinking"]:
                        state["trace"][-1]["detail"] = f"{state['usage']['thinking']:,} tok"
            elif kind == "result":
                res = evt.get("result") or {}
                if res.get("conversation_id"):
                    state["conversationId"] = res["conversation_id"]
                if res.get("response"):
                    state["text"] = res["response"]
                wall_dur = round(time.time() - started, 2)
                res_dur = float(res.get("duration_seconds") or wall_dur)
                state["duration"] = round(min(res_dur, wall_dur + 2.0), 2)
                usage = res.get("usage") or {}
                state["usage"] = {
                    "input": int(usage.get("input_tokens") or 0),
                    "output": int(usage.get("output_tokens") or 0),
                    "thinking": int(usage.get("thinking_tokens") or 0),
                    "cacheRead": int(usage.get("cache_read_tokens") or 0),
                    "total": int(usage.get("total_tokens") or 0),
                }
                state["tokens"] = state["usage"]["total"]
                if res.get("status") != "SUCCESS":
                    state["status"] = "error"
                    state["error"] = res.get("error") or f"AGY returned {res.get('status')}"
                else:
                    state["status"] = "done"
                state["phase"] = "Done"

            now = time.time()
            if kind == "result" or (now - last_flush) >= 0.22:
                state["duration"] = round(now - started, 1) if state["status"] == "running" else state["duration"]
                state["updatedAt"] = now
                write_turn_state(req_id, state)
                last_flush = now

        rc = proc.wait()

        if state["status"] == "running":
            state["duration"] = round(time.time() - started, 2)
            if rc == 0 and state["text"]:
                state["status"] = "done"
                state["phase"] = "Done"
            elif rc in (-signal.SIGTERM, 143):
                state["status"] = "stopped"
                state["phase"] = "Stopped"
            else:
                state["status"] = "error"
                state["error"] = " | ".join(list(stderr_lines)[-3:]) or f"Exited with code {rc}"
        write_turn_state(req_id, state)

        if req.get("notifyMode") == "termux" and state["duration"] >= 3.5:
            if state["status"] == "done":
                snippet = state["text"].strip().replace("\n", " ")[:110] or "Reply ready"
                notify_bg("AGY Pocket Ready", snippet)
            elif state["status"] == "error":
                notify_bg("AGY Pocket Error", state["error"] or "Turn failed")
    except Exception as exc:
        state["status"] = "error"
        state["error"] = str(exc)
        state["duration"] = round(time.time() - started, 2)
        write_turn_state(req_id, state)
    finally:
        print("__AGY_RES__" + json.dumps(state, ensure_ascii=False), flush=True)
        try:
            if os.path.exists(req_pid_file):
                os.remove(req_pid_file)
        except OSError:
            pass
        if len(_active_pid_files()) == 0:
            set_wake_lock(False)


def latest_screenshot():
    shot_dir = "/sdcard/Pictures/Screenshots"
    try:
        if not os.path.isdir(shot_dir):
            print("__AGY_SHOT__" + json.dumps({"ok": False, "error": "Screenshots folder not found"}), flush=True)
            return
        files = [
            os.path.join(shot_dir, fn)
            for fn in os.listdir(shot_dir)
            if fn.lower().endswith((".jpg", ".jpeg", ".png", ".webp"))
        ]
        if not files:
            print("__AGY_SHOT__" + json.dumps({"ok": False, "error": "No screenshots found"}), flush=True)
            return
        newest = max(files, key=lambda p: os.path.getmtime(p))
        print("__AGY_SHOT__" + json.dumps({"ok": True, "path": newest, "name": os.path.basename(newest)}), flush=True)
    except Exception as exc:
        print("__AGY_SHOT__" + json.dumps({"ok": False, "error": str(exc)}), flush=True)


def _pid_alive(pid):
    try:
        p = int(pid or 0)
        if p <= 0:
            return False
        os.kill(p, 0)
        return True
    except ProcessLookupError:
        return False
    except PermissionError:
        return True
    except Exception:
        return False


def _run_wake_cmd(cmd, timeout=4.0):
    """Run termux-wake-lock / unlock through a POSIX shell, quietly."""
    try:
        proc = subprocess.Popen(
            ["sh", "-c", f"export PATH=/data/data/com.termux/files/usr/bin:$PATH; {cmd}"],
            stdin=subprocess.DEVNULL,
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
            start_new_session=True,
        )
    except Exception:
        return False
    try:
        return proc.wait(timeout=timeout) == 0
    except subprocess.TimeoutExpired:
        try:
            os.killpg(proc.pid, signal.SIGKILL)
        except Exception:
            try:
                proc.kill()
            except Exception:
                pass
        try:
            proc.wait(timeout=1.0)
        except Exception:
            pass
        return False
    except Exception:
        return False


def release_wake_lock_safe():
    """Run termux-wake-unlock quietly."""
    return {"unlocked": bool(_run_wake_cmd(WAKE_UNLOCK_CMD))}


def _daemon_pid():
    try:
        with open(DAEMON_PID_FILE, "r", encoding="utf-8") as f:
            return int(f.read().strip())
    except Exception:
        return 0


def _pid_is_daemon(pid):
    try:
        p = int(pid or 0)
        if p <= 0:
            return False
        with open(f"/proc/{p}/cmdline", "rb") as f:
            raw = f.read().decode("utf-8", "ignore")
        return DAEMON_SCRIPT in raw or "acp_daemon.py" in raw
    except Exception:
        return _pid_alive(pid)


def _child_pids(pid):
    out = []
    try:
        with open(f"/proc/{int(pid)}/task/{int(pid)}/children", "r", encoding="utf-8") as f:
            for tok in f.read().split():
                try:
                    out.append(int(tok))
                except ValueError:
                    pass
    except Exception:
        pass
    return out


def _terminate_pid(pid, grace=2.0):
    """Terminate a daemon PID cleanly (SIGTERM then SIGKILL) and reap leftovers."""
    try:
        p = int(pid or 0)
    except Exception:
        return
    if p <= 0 or not _pid_alive(p):
        return
    children = _child_pids(p)
    try:
        os.kill(p, signal.SIGTERM)
    except Exception:
        pass
    deadline = time.time() + grace
    while time.time() < deadline and _pid_alive(p):
        time.sleep(0.1)
    if _pid_alive(p):
        try:
            os.kill(p, signal.SIGKILL)
        except Exception:
            pass
        deadline = time.time() + 0.8
        while time.time() < deadline and _pid_alive(p):
            time.sleep(0.08)
    if children:
        deadline = time.time() + 1.0
        for cpid in children:
            if _pid_alive(cpid):
                try:
                    os.kill(cpid, signal.SIGTERM)
                except Exception:
                    pass
        while time.time() < deadline and any(_pid_alive(cpid) for cpid in children):
            time.sleep(0.08)
        for cpid in children:
            if _pid_alive(cpid):
                try:
                    os.kill(cpid, signal.SIGKILL)
                except Exception:
                    pass


def check_alive(req_id_str=""):
    if req_id_str and _daemon_health(0.4):
        try:
            with urllib.request.urlopen(f"{DAEMON_URL}/state?requestId={urllib.parse.quote(str(req_id_str))}", timeout=1.0) as resp:
                data = json.loads(resp.read().decode("utf-8"))
                if data.get("ok") and isinstance(data.get("state"), dict):
                    print("__AGY_ALIVE__" + json.dumps(data["state"], ensure_ascii=False), flush=True)
                    return
        except Exception:
            pass

    cand = resp_file_for(req_id_str) if req_id_str else ""
    target_file = cand if (cand and os.path.isfile(cand)) else RES_FILE
    try:
        with open(target_file, "r", encoding="utf-8") as f:
            cur = json.load(f)
    except FileNotFoundError:
        print("__AGY_ALIVE__" + json.dumps({"ok": False, "error": "No active response"}), flush=True)
        return
    except Exception as exc:
        print("__AGY_ALIVE__" + json.dumps({"ok": False, "error": str(exc)}), flush=True)
        return

    if req_id_str and str(cur.get("requestId", "")) != str(req_id_str):
        print("__AGY_ALIVE__" + json.dumps({"ok": False, "error": "No matching response"}, ensure_ascii=False), flush=True)
        return

    if cur.get("status") == "running":
        rid_key = cur.get("requestId") or req_id_str
        req_pf = pid_file_for(rid_key) if rid_key else PID_FILE
        wpid = cur.get("workerPid")
        apid = cur.get("agyPid")
        if not apid and os.path.isfile(req_pf):
            try:
                with open(req_pf, "r", encoding="utf-8") as pf:
                    apid = int(pf.read().strip())
            except Exception:
                apid = 0
        worker_dead = bool(wpid) and not _pid_alive(wpid)
        agy_dead = bool(apid) and not _pid_alive(apid)
        if worker_dead or agy_dead or (not wpid and not apid and (time.time() - float(cur.get("updatedAt") or 0)) > 20):
            cur["status"] = "error"
            cur["phase"] = "Interrupted"
            cur["error"] = "AGY stopped unexpectedly (server or Termux restart). Tap Retry."
            cur["updatedAt"] = time.time()
            atomic_write(target_file, cur)
            try:
                if os.path.exists(req_pf):
                    os.remove(req_pf)
            except OSError:
                pass
        else:
            cur["updatedAt"] = time.time()

    print("__AGY_ALIVE__" + json.dumps(cur, ensure_ascii=False), flush=True)


def _daemon_health(timeout=0.8):
    try:
        req = urllib.request.Request(f"{DAEMON_URL}/health", method="GET")
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            return json.loads(resp.read().decode("utf-8"))
    except Exception:
        return None


def _daemon_post(path, payload, timeout=None):
    data = json.dumps(payload, ensure_ascii=False).encode("utf-8")
    req = urllib.request.Request(
        f"{DAEMON_URL}{path}",
        data=data,
        headers={"Content-Type": "application/json"},
        method="POST",
    )
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        return json.loads(resp.read().decode("utf-8"))


def daemon_start(quiet=False):
    # Fast path: if the daemon is already healthy, return immediately without touching lock/disk.
    cur = _daemon_health(0.45)
    if cur and cur.get("ok"):
        if cur.get("version") == EXPECTED_DAEMON_VERSION or cur.get("busy"):
            if not quiet:
                print("__AGY_DAEMON__" + json.dumps(cur, ensure_ascii=False), flush=True)
            return cur

    acquired = False
    deadline = time.time() + 2.5
    while time.time() < deadline:
        try:
            fd = os.open(DAEMON_LOCK_FILE, os.O_CREAT | os.O_EXCL | os.O_WRONLY)
            os.write(fd, str(os.getpid()).encode("ascii"))
            os.close(fd)
            acquired = True
            break
        except FileExistsError:
            stale = False
            try:
                with open(DAEMON_LOCK_FILE, "r", encoding="utf-8") as lf:
                    lpid = int(lf.read().strip() or 0)
                if lpid and not _pid_alive(lpid):
                    stale = True
                elif time.time() - os.path.getmtime(DAEMON_LOCK_FILE) > 10.0:
                    stale = True
            except Exception:
                stale = True
            if stale:
                try:
                    os.remove(DAEMON_LOCK_FILE)
                    continue
                except OSError:
                    pass
            time.sleep(0.08)
        except OSError:
            break
    try:
        return _daemon_start_locked(quiet=quiet)
    finally:
        if acquired:
            try:
                os.remove(DAEMON_LOCK_FILE)
            except OSError:
                pass


def _daemon_start_locked(quiet=False):
    cur = _daemon_health(0.5)
    if cur and cur.get("ok"):
        # Never interrupt a busy daemon on a version mismatch.
        if cur.get("version") == EXPECTED_DAEMON_VERSION or cur.get("busy"):
            if not quiet:
                print("__AGY_DAEMON__" + json.dumps(cur, ensure_ascii=False), flush=True)
            return cur
        try:
            _daemon_post("/shutdown", {}, timeout=1.2)
        except Exception:
            pass
        wait_deadline = time.time() + 3.0
        while time.time() < wait_deadline and _daemon_health(0.2):
            time.sleep(0.08)

    # Clean stale pid if any and wait for socket release
    old_pid = _daemon_pid()
    if old_pid and _pid_alive(old_pid) and _pid_is_daemon(old_pid):
        _terminate_pid(old_pid, grace=2.0)
    try:
        if os.path.isfile(DAEMON_PID_FILE) and not _pid_alive(_daemon_pid()):
            os.remove(DAEMON_PID_FILE)
    except OSError:
        pass

    python_bin = sys.executable or "python3"
    start_cmd = (
        f"nohup setsid {shlex.quote(python_bin)} {shlex.quote(DAEMON_SCRIPT)} "
        f"</dev/null >>{shlex.quote(DAEMON_LOG_FILE)} 2>&1 &"
    )
    try:
        subprocess.Popen(
            ["sh", "-c", start_cmd],
            cwd=APP_DIR,
            stdin=subprocess.DEVNULL,
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
            start_new_session=True,
            close_fds=True,
        )
    except Exception as exc:
        out = {"ok": False, "error": f"Daemon launch failed: {exc}"}
        if not quiet:
            print("__AGY_DAEMON__" + json.dumps(out, ensure_ascii=False), flush=True)
        return out

    deadline = time.time() + 8.0
    while time.time() < deadline:
        info = _daemon_health(0.35)
        if info and info.get("ok"):
            if not quiet:
                print("__AGY_DAEMON__" + json.dumps(info, ensure_ascii=False), flush=True)
            return info
        time.sleep(0.05)

    out = {"ok": False, "error": "Daemon failed to start within 8s"}
    if not quiet:
        print("__AGY_DAEMON__" + json.dumps(out, ensure_ascii=False), flush=True)
    return out


def daemon_stop():
    pid = _daemon_pid()
    http_ok = False
    try:
        _daemon_post("/shutdown", {}, timeout=0.8)
        http_ok = True
    except Exception:
        pass
    deadline = time.time() + (1.2 if http_ok else 0.8)
    while time.time() < deadline:
        alive_pid = bool(pid and _pid_alive(pid))
        if not _daemon_health(0.2) and not alive_pid:
            break
        time.sleep(0.08)
    forced_kill = False
    if pid and _pid_alive(pid) and _pid_is_daemon(pid):
        _terminate_pid(pid, grace=0.5)
        forced_kill = True
    try:
        if os.path.isfile(DAEMON_PID_FILE):
            os.remove(DAEMON_PID_FILE)
    except OSError:
        pass
    if http_ok and not forced_kill:
        # acp_daemon._stop_server already released the wake lock.
        unlocked = True
    else:
        wake_guard = release_wake_lock_safe()
        unlocked = bool(wake_guard.get("unlocked"))
    out = {
        "ok": True,
        "stopped": True,
        "wakeLock": not unlocked,
        "wakeUnlockOk": unlocked,
    }
    print("__AGY_DAEMON__" + json.dumps(out, ensure_ascii=False), flush=True)


def daemon_status():
    info = _daemon_health(0.6)
    if info and info.get("ok"):
        print("__AGY_DAEMON__" + json.dumps(info, ensure_ascii=False), flush=True)
    else:
        print("__AGY_DAEMON__" + json.dumps({"ok": False, "stopped": True}, ensure_ascii=False), flush=True)


def run_btw(req):
    """Run a /btw side query inside the same conversation when idle, or ephemerally when busy."""
    question = str(req.get("question") or "").strip()
    if not question:
        print("__AGY_BTW__" + json.dumps({"ok": False, "error": "Empty question"}, ensure_ascii=False), flush=True)
        return

    cid = str(req.get("conversationId") or "").strip()
    is_busy = bool(req.get("isBusy"))
    recent = str(req.get("recent") or "").strip()
    cwd = req.get("cwd") or DEFAULT_CWD
    if not os.path.isdir(cwd):
        cwd = os.path.expanduser("~")

    can_resume = bool(cid) and not is_busy
    if can_resume:
        prompt = f"Side question (/btw). Answer concisely and directly without running tools:\n{question}"
    elif recent:
        prompt = (
            "Side question (/btw) about the ongoing session. "
            "Answer concisely and directly without running tools.\n\n"
            f"Recent context:\n{recent}\n\nSide question: {question}"
        )
    else:
        prompt = f"Side question (/btw). Answer concisely and directly without running tools:\n{question}"

    cmd = ["agy", "-p", prompt, "--output-format", "stream-json", "--disable-slash-commands"]
    if can_resume:
        cmd.extend(["--resume", cid])

    model = str(req.get("model") or "").strip()
    effort = str(req.get("effort") or "").strip()
    if model:
        cmd.extend(["--model", model])
    if effort and not model.endswith(TIER_SUFFIXES):
        cmd.extend(["--effort", effort])

    stderr_lines = deque(maxlen=20)
    result_text = ""
    out_cid = cid if can_resume else ""
    err_msg = ""

    try:
        proc = subprocess.Popen(
            cmd,
            cwd=cwd,
            stdin=subprocess.DEVNULL,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            text=True,
            bufsize=1,
            start_new_session=True,
        )

        def _drain(pipe):
            try:
                for ln in pipe:
                    s = ln.strip()
                    if s:
                        stderr_lines.append(s)
            except Exception:
                pass

        threading.Thread(target=_drain, args=(proc.stderr,), daemon=True).start()

        for raw_line in proc.stdout:
            line = raw_line.strip()
            if not line:
                continue
            try:
                evt = json.loads(line)
            except json.JSONDecodeError:
                continue
            kind = evt.get("event")
            if kind == "init":
                found_cid = evt.get("conversation_id") or (evt.get("init") or {}).get("conversation_id")
                if found_cid:
                    out_cid = str(found_cid)
            elif kind == "step_update":
                su = evt.get("step_update") or {}
                if su.get("conversation_id"):
                    out_cid = str(su["conversation_id"])
                if su.get("step_type") == "agent_response":
                    delta = su.get("text_delta") or ""
                    if delta:
                        result_text += delta
            elif kind == "result":
                res = evt.get("result") or {}
                if res.get("conversation_id"):
                    out_cid = str(res["conversation_id"])
                if res.get("response"):
                    result_text = str(res["response"])
                if res.get("status") != "SUCCESS":
                    err_msg = str(res.get("error") or f"AGY returned {res.get('status')}")

        rc = proc.wait()
        if not err_msg and rc != 0 and not result_text:
            err_msg = " | ".join(list(stderr_lines)[-3:]) or f"Exited with code {rc}"
    except Exception as exc:
        err_msg = str(exc)

    if can_resume:
        try:
            if _daemon_health(0.3):
                _daemon_post("/invalidate_session", {"conversationId": cid}, timeout=1.0)
        except Exception:
            pass
    elif is_busy and out_cid and out_cid != cid:
        try:
            _delete_chat_files(out_cid)
        except Exception:
            pass
        out_cid = cid

    out = {
        "ok": not err_msg,
        "text": result_text.strip(),
        "conversationId": out_cid if not is_busy else cid,
        "resumed": can_resume,
        "error": err_msg,
    }
    print("__AGY_BTW__" + json.dumps(out, ensure_ascii=False), flush=True)


def update_cli():
    try:
        proc = subprocess.run(
            ["agy", "update", "-y"],
            stdin=subprocess.DEVNULL,
            capture_output=True,
            text=True,
            timeout=180,
        )
        combined = "\n".join(x.strip() for x in (proc.stdout, proc.stderr) if x and x.strip()).strip()
        out = {
            "ok": proc.returncode == 0,
            "returncode": proc.returncode,
            "output": combined or ("AGY CLI updated." if proc.returncode == 0 else "Update failed."),
        }
    except Exception as exc:
        out = {"ok": False, "returncode": -1, "output": str(exc)}
    if out.get("ok"):
        try:
            if _daemon_health(0.4):
                _daemon_post("/shutdown", {}, timeout=1.5)
        except Exception:
            pass
    print("__AGY_UPDATE__" + json.dumps(out, ensure_ascii=False), flush=True)


def main():
    action = sys.argv[1] if len(sys.argv) > 1 else "chat"
    if action == "stop":
        target_req = sys.argv[2] if len(sys.argv) > 2 else ""
        try:
            if _daemon_health(0.4):
                _daemon_post("/stop", {"requestId": target_req} if target_req else {}, timeout=2.0)
        except Exception:
            pass
        stop_running(target_req)
        targets = [resp_file_for(target_req)] if target_req else [RES_FILE]
        if not target_req and os.path.isdir(RESP_DIR):
            targets.extend(os.path.join(RESP_DIR, fn) for fn in os.listdir(RESP_DIR) if fn.endswith(".json"))
        for rf in targets:
            if os.path.exists(rf):
                try:
                    with open(rf, "r", encoding="utf-8") as f:
                        cur = json.load(f)
                    if cur.get("status") == "running":
                        cur["status"] = "stopped"
                        cur["phase"] = "Stopped"
                        atomic_write(rf, cur)
                except Exception:
                    pass
        return
    if action == "daemon_start":
        daemon_start()
        return
    if action == "daemon_stop":
        daemon_stop()
        return
    if action == "shutdown_all":
        stop_running()
        if os.path.exists(RES_FILE):
            try:
                with open(RES_FILE, "r", encoding="utf-8") as f:
                    cur = json.load(f)
                if cur.get("status") == "running":
                    cur["status"] = "stopped"
                    cur["phase"] = "Stopped"
                    atomic_write(RES_FILE, cur)
            except Exception:
                pass
        daemon_stop()
        return
    if action == "daemon_status":
        daemon_status()
        return
    if action == "models":
        fetch_models()
        return
    if action == "quota":
        fetch_quota()
        return
    if action == "update":
        update_cli()
        return
    if action == "latest_screenshot":
        latest_screenshot()
        return
    if action == "check_alive":
        check_alive(sys.argv[2] if len(sys.argv) > 2 else "")
        return
    if action == "list_chats":
        list_chats()
        return
    if action == "load_chat" and len(sys.argv) > 2:
        load_chat(sys.argv[2])
        return
    if action == "delete_chat" and len(sys.argv) > 2:
        delete_chat(sys.argv[2])
        return
    if action == "purge_chat":
        payload = {}
        if len(sys.argv) > 3 and sys.argv[2] == "--b64":
            try:
                payload = json.loads(base64.b64decode(sys.argv[3]).decode("utf-8"))
            except Exception:
                payload = {}
        elif len(sys.argv) > 2:
            payload = {"conversationId": sys.argv[2]}
        purge_chat_pocket(
            cid=payload.get("conversationId") or "",
            req_ids=payload.get("requestIds") or [],
            attach_paths=payload.get("attachmentPaths") or [],
        )
        return
    if action == "rename_chat" and len(sys.argv) > 3:
        if sys.argv[3] == "--b64" and len(sys.argv) > 4:
            rename_chat(sys.argv[2], sys.argv[4], is_b64=True)
        else:
            rename_chat(sys.argv[2], " ".join(sys.argv[3:]), is_b64=False)
        return
    if action == "btw":
        src = sys.argv[2] if len(sys.argv) > 2 else "-"
        try:
            if src == "-":
                btw_req = json.load(sys.stdin)
            elif src == "--b64" and len(sys.argv) > 3:
                btw_req = json.loads(base64.b64decode(sys.argv[3]).decode("utf-8"))
            else:
                with open(src, "r", encoding="utf-8") as f:
                    btw_req = json.load(f)
                if os.path.basename(src).startswith("btw_"):
                    try:
                        os.remove(src)
                    except OSError:
                        pass
            run_btw(btw_req)
        except Exception as exc:
            print("__AGY_BTW__" + json.dumps({"ok": False, "error": str(exc)}, ensure_ascii=False), flush=True)
        return

    req_path = sys.argv[2] if (action == "chat" and len(sys.argv) > 2) else (sys.argv[1] if action != "chat" and os.path.isfile(sys.argv[1]) else REQ_FILE)
    try:
        with open(req_path, "r", encoding="utf-8") as f:
            req = json.load(f)
    except Exception as exc:
        print(json.dumps({"ok": False, "error": f"Failed to read request: {exc}"}), flush=True)
        return
    if req_path != REQ_FILE and (req_path.startswith(REQS_DIR) or os.path.basename(req_path).startswith("req_")):
        try:
            os.remove(req_path)
        except OSError:
            pass
    # Always route chat through the single persistent Fast ACP daemon.
    want_wait = bool(req.get("wait"))
    for attempt in range(2):
        info = daemon_start(quiet=True)
        if info and info.get("ok"):
            try:
                res = _daemon_post("/chat", {**req, "wait": want_wait}, timeout=None if want_wait else 20)
                if res and res.get("ok"):
                    if isinstance(res.get("state"), dict):
                        print("__AGY_RES__" + json.dumps(res["state"], ensure_ascii=False), flush=True)
                        return
                    if res.get("accepted"):
                        print("__AGY_DAEMON_ACCEPTED__" + json.dumps({"ok": True, "daemon": info}, ensure_ascii=False), flush=True)
                        return
            except Exception:
                if attempt == 0:
                    time.sleep(0.25)
                    continue
    # Emergency fallback only if the ACP daemon genuinely failed to launch.
    run_chat(req)


if __name__ == "__main__":
    main()
