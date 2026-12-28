#!/usr/bin/env python3
"""Persistent multi-slot ACP (Agent Client Protocol) stdio-to-HTTP daemon for AGY Pocket."""
import base64
import copy
import glob
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import os
import signal
import subprocess
import sys
import threading
import time
import urllib.parse
import urllib.request

APP_DIR = os.path.dirname(os.path.abspath(__file__))
RES_FILE = os.path.join(APP_DIR, "response.json")
RESP_DIR = os.path.join(APP_DIR, "responses")
DAEMON_PID_FILE = os.path.join(APP_DIR, "daemon.pid")
ATTACH_LIST_FILE = os.path.join(APP_DIR, "attachments_upload.json")
ATTACH_DIR = os.path.join(APP_DIR, "attachments")
DEFAULT_CWD = "/sdcard/Download"
DAEMON_PORT = 18923
DAEMON_VERSION = 18
MAX_WORKERS = 3
IDLE_SHUTDOWN_SECONDS = 300
EXTRA_SLOT_IDLE_SECONDS = 90
PROMPT_IDLE_TIMEOUT_SECONDS = 180
AUTH_TOKEN_PATH = os.path.expanduser("~/.gemini/antigravity-cli/antigravity-oauth-token")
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

_wake_lock_guard = threading.Lock()
_wake_lock_count = 0
_wake_lock_held = False
STOP_EVENT = threading.Event()
STOP_DONE = threading.Event()
_stop_lock = threading.Lock()


def cleanup_stale_files(max_age_sec=300):
    """Remove orphaned *.tmp* files and old per-request artifacts."""
    now = time.time()
    for p in glob.glob(os.path.join(APP_DIR, "*.tmp*")):
        try:
            if os.path.isfile(p) and (now - os.path.getmtime(p)) > max_age_sec:
                os.remove(p)
        except OSError:
            pass
    if os.path.isdir(RESP_DIR):
        try:
            entries = []
            for name in os.listdir(RESP_DIR):
                p = os.path.join(RESP_DIR, name)
                if os.path.isfile(p):
                    try:
                        mtime = os.path.getmtime(p)
                    except OSError:
                        continue
                    if name.endswith(".tmp") or ".tmp." in name:
                        if (now - mtime) > max_age_sec:
                            try:
                                os.remove(p)
                            except OSError:
                                pass
                    elif (now - mtime) > 86400:
                        try:
                            os.remove(p)
                        except OSError:
                            pass
                    else:
                        entries.append((mtime, p))
            if len(entries) > 24:
                entries.sort(key=lambda x: x[0], reverse=True)
                for _, old_p in entries[24:]:
                    try:
                        os.remove(old_p)
                    except OSError:
                        pass
        except OSError:
            pass


def prune_old_attachments(max_keep=24, max_age_days=7):
    """Keep attachments folder lean so scanning and backups stay fast."""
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


def _auth_mtime_ns():
    """Read only filesystem mtime metadata of the Termux auth file without opening or reading it."""
    try:
        return os.stat(AUTH_TOKEN_PATH).st_mtime_ns
    except OSError:
        return 0


def atomic_write(path, data):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    tmp = f"{path}.tmp.{os.getpid()}.{threading.get_ident()}"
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


def resp_file_for(req_id):
    safe = "".join(ch for ch in str(req_id) if ch.isalnum() or ch in ("_", "-")) or "default"
    return os.path.join(RESP_DIR, f"resp_{safe}.json")


def notify_bg(title, body, tag="bg"):
    """Disabled: avoid invoking Termux:API notifications."""
    return


def _set_daemon_notif(active):
    """Disabled: avoid invoking Termux:API notifications on daemon start/stop."""
    return


def _run_wake_cmd(acquire):
    cmd = (
        "command -v termux-wake-lock >/dev/null 2>&1 && termux-wake-lock"
        if acquire
        else "command -v termux-wake-unlock >/dev/null 2>&1 && termux-wake-unlock"
    )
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
        return proc.wait(timeout=4.0) == 0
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


def acquire_wake_lock():
    """Hold the Termux wake lock for the whole daemon lifetime."""
    global _wake_lock_held
    with _wake_lock_guard:
        ok = _run_wake_cmd(True)
        if ok:
            _wake_lock_held = True
        return _wake_lock_held


def release_wake_lock():
    """Release the Termux wake lock on daemon stop."""
    global _wake_lock_held
    with _wake_lock_guard:
        ok = _run_wake_cmd(False)
        if ok:
            _wake_lock_held = False
        return ok


class AcpWorker:
    """Isolated single-session ACP worker process slot."""

    def __init__(self, slot_id, pool):
        self.slot_id = slot_id
        self.pool = pool
        self.proc = None
        self.rpc_id = 0
        self.rpc_lock = threading.Lock()
        self.start_lock = threading.Lock()
        self.state_lock = threading.RLock()
        self.pending = {}
        self.tool_starts = {}
        self.active_session_id = ""
        self.active_cwd = ""
        self.active_model = ""
        self.active_mode = ""
        self.turn_state = None
        self.turn_started = 0.0
        self.last_flush = 0.0
        self.last_update_ts = time.time()
        self.last_activity = time.time()
        self.auth_mtime_ns = 0
        self.busy = False
        self.cancel_requested = False
        self.reader_thread = None
        self.stderr_thread = None
        self.stderr_tail = []

    def _stderr_loop(self):
        try:
            for raw in self.proc.stderr:
                line = raw.strip()
                if line:
                    self.stderr_tail.append(line[:240])
                    if len(self.stderr_tail) > 12:
                        self.stderr_tail.pop(0)
        except Exception:
            pass

    def ensure_started(self):
        with self.start_lock:
            cur_mtime = _auth_mtime_ns()
            if self.proc and self.proc.poll() is None:
                if cur_mtime and self.auth_mtime_ns and cur_mtime != self.auth_mtime_ns:
                    self.shutdown()
                else:
                    return
            self.active_session_id = ""
            self.active_cwd = ""
            self.active_model = ""
            self.active_mode = ""
            self.auth_mtime_ns = cur_mtime
            self.stderr_tail = []
            self.proc = subprocess.Popen(
                ["agy", "acp", "--dangerously-skip-permissions"],
                stdin=subprocess.PIPE,
                stdout=subprocess.PIPE,
                stderr=subprocess.PIPE,
                text=True,
                bufsize=1,
                start_new_session=True,
            )
            self.reader_thread = threading.Thread(target=self._read_loop, daemon=True)
            self.reader_thread.start()
            self.stderr_thread = threading.Thread(target=self._stderr_loop, daemon=True)
            self.stderr_thread.start()
            self.call(
                "initialize",
                {"protocolVersion": 1, "clientInfo": {"name": f"agy-pocket-s{self.slot_id}", "version": "1.0"}},
                timeout=25,
            )

    def _read_loop(self):
        try:
            for raw in self.proc.stdout:
                line = raw.strip()
                if not line:
                    continue
                try:
                    msg = json.loads(line)
                except json.JSONDecodeError:
                    continue
                if "id" in msg and msg["id"] in self.pending:
                    ev, holder = self.pending[msg["id"]]
                    holder["msg"] = msg
                    ev.set()
                elif msg.get("method") == "session/update":
                    self._handle_update(msg.get("params") or {})
        except Exception as exc:
            self.stderr_tail.append(f"read_loop: {exc}")
        finally:
            detail = f" ({self.stderr_tail[-1]})" if self.stderr_tail else ""
            for ev, holder in list(self.pending.values()):
                holder.setdefault("msg", {"error": {"message": f"ACP process exited{detail}"}})
                ev.set()

    def call(self, method, params, timeout=60):
        with self.rpc_lock:
            self.rpc_id += 1
            rid = self.rpc_id
            ev = threading.Event()
            holder = {}
            self.pending[rid] = (ev, holder)
            try:
                self.proc.stdin.write(json.dumps({"jsonrpc": "2.0", "id": rid, "method": method, "params": params}) + "\n")
                self.proc.stdin.flush()
            except Exception as exc:
                self.pending.pop(rid, None)
                raise RuntimeError(f"ACP write failed: {exc}")
        if not ev.wait(timeout):
            self.pending.pop(rid, None)
            raise TimeoutError(f"ACP timeout waiting for {method}")
        self.pending.pop(rid, None)
        msg = holder.get("msg") or {}
        if "error" in msg and msg["error"]:
            raise RuntimeError(msg["error"].get("message") or str(msg["error"]))
        return msg.get("result") or {}

    def call_with_idle_timeout(self, method, params, idle_timeout=PROMPT_IDLE_TIMEOUT_SECONDS):
        with self.rpc_lock:
            self.rpc_id += 1
            rid = self.rpc_id
            ev = threading.Event()
            holder = {}
            self.pending[rid] = (ev, holder)
            self.last_update_ts = time.time()
            try:
                self.proc.stdin.write(json.dumps({"jsonrpc": "2.0", "id": rid, "method": method, "params": params}) + "\n")
                self.proc.stdin.flush()
            except Exception as exc:
                self.pending.pop(rid, None)
                raise RuntimeError(f"ACP write failed: {exc}")
        while not ev.wait(2.0):
            if self.cancel_requested:
                break
            if idle_timeout and (time.time() - self.last_update_ts) > idle_timeout:
                self.pending.pop(rid, None)
                if self.active_session_id and self.proc and self.proc.poll() is None:
                    self.notify("session/cancel", {"sessionId": self.active_session_id})
                raise TimeoutError(
                    f"Turn stalled with no updates for {int(idle_timeout)}s. Tap Retry."
                )
        self.pending.pop(rid, None)
        msg = holder.get("msg") or {}
        if "error" in msg and msg["error"]:
            raise RuntimeError(msg["error"].get("message") or str(msg["error"]))
        return msg.get("result") or {}

    def notify(self, method, params):
        if not self.proc or self.proc.poll() is not None:
            return
        with self.rpc_lock:
            try:
                self.proc.stdin.write(json.dumps({"jsonrpc": "2.0", "method": method, "params": params}) + "\n")
                self.proc.stdin.flush()
            except Exception:
                pass

    def _flush_state(self, force=False):
        with self.state_lock:
            st = self.turn_state
            if not st:
                return
            now = time.time()
            if force or (now - self.last_flush) >= 0.12:
                if st["status"] == "running":
                    st["duration"] = round(now - self.turn_started, 1)
                st["updatedAt"] = now
                snapshot = copy.deepcopy(st)
                self.last_flush = now
            else:
                return
        req_id = snapshot.get("requestId")
        if req_id:
            try:
                atomic_write(resp_file_for(req_id), snapshot)
            except Exception:
                pass
        if self.pool.busy_count() <= 1:
            try:
                atomic_write(RES_FILE, snapshot)
            except Exception:
                pass

    def get_state_snapshot(self):
        with self.state_lock:
            if not self.turn_state:
                return None
            st = copy.deepcopy(self.turn_state)
            if st.get("status") == "running":
                now = time.time()
                st["duration"] = round(now - self.turn_started, 1)
                if self.is_alive():
                    st["updatedAt"] = now
            return st

    def _handle_update(self, params):
        self.last_update_ts = time.time()
        upd = params.get("update") or {}
        kind = upd.get("sessionUpdate", "")

        force_flush = False
        with self.state_lock:
            st = self.turn_state
            if not st:
                return

            if kind == "agent_message_chunk":
                content = upd.get("content") or {}
                chunk = content.get("text") or ""
                if chunk:
                    if not st["text"]:
                        force_flush = True
                    st["text"] += chunk
                st["phase"] = "Writing..."
            elif kind == "agent_thought_chunk":
                content = upd.get("content") or {}
                chunk = content.get("text") or ""
                if chunk:
                    if not st["thoughts"]:
                        force_flush = True
                    st["thoughts"] += chunk
                st["phase"] = "Reasoning..."
                if not st["trace"] or st["trace"][-1].get("kind") != "thinking":
                    st["trace"].append({"kind": "thinking", "label": "Reasoning", "detail": ""})
                    force_flush = True
            elif kind in ("tool_call", "tool_call_update"):
                raw_name = str(upd.get("name") or upd.get("title") or "tool").strip()
                if raw_name in ("user_input", "system_message"):
                    return
                args = upd.get("args") or upd.get("rawInput") or {}
                if raw_name == "update_steps":
                    if isinstance(args, dict) and isinstance(args.get("steps"), list):
                        norm_steps = []
                        for item in args["steps"]:
                            if isinstance(item, dict) and item.get("title"):
                                norm_steps.append({
                                    "title": str(item.get("title") or "").strip(),
                                    "status": str(item.get("status") or "pending").lower(),
                                })
                        if norm_steps:
                            st["steps"] = norm_steps
                            st["phase"] = "Updating plan..."
                            self._flush_state(force=True)
                    return
                label = raw_name.replace("_", " ").strip()
                is_file_tool = raw_name in FILE_TOOLS
                detail_parts = []
                if isinstance(args, dict):
                    for key in ("CommandLine", "Path", "AbsolutePath", "TargetFile", "DirectoryPath", "SearchPath", "Query", "Pattern", "Url", "Prompt"):
                        if args.get(key):
                            val = str(args[key]).strip()
                            if key in ("Path", "AbsolutePath", "TargetFile") and "/" in val and len(val) > 34:
                                val = "/".join(val.replace("\\", "/").split("/")[-2:])
                            detail_parts.append(val)
                            break
                    if not detail_parts:
                        for k, v in list(args.items())[:2]:
                            if v not in (None, "", []):
                                detail_parts.append(f"{k}={str(v).strip()[:60]}")
                detail = " ".join(detail_parts).strip()[:150]

                raw_out = ""
                if not is_file_tool:
                    out_val = upd.get("output") or upd.get("rawOutput") or ""
                    if isinstance(out_val, dict):
                        out_val = out_val.get("output") or out_val.get("text") or json.dumps(out_val)
                    raw_out = str(out_val).strip()
                    if raw_out:
                        lines = [ln for ln in raw_out.splitlines() if not ln.startswith(("Created At:", "Completed At:"))]
                        raw_out = "\n".join(lines).strip()
                        if len(raw_out) > 450:
                            raw_out = raw_out[:450] + "\n... (truncated)"

                call_id = upd.get("toolCallId") or ""
                status_val = str(upd.get("status") or ("DONE" if kind == "tool_call_update" and raw_out else "ACTIVE")).upper()
                if status_val in ("COMPLETED", "SUCCEEDED", "SUCCESS"):
                    status_val = "DONE"
                elif status_val in ("FAILED", "ERROR", "CANCELLED"):
                    status_val = "ERROR"
                elif status_val in ("IN_PROGRESS", "PENDING", "RUNNING"):
                    status_val = "ACTIVE"

                is_note = raw_name == "error_message"
                if is_note:
                    label = "Command note"
                else:
                    st["phase"] = f"Running {label}..." + (f" ({detail[:42]})" if detail else "")
                    if label not in st["tools"]:
                        st["tools"].append(label)

                now_ts = time.time()
                existing = next((item for item in st["trace"] if call_id and item.get("stepIndex") == call_id), None)
                if existing is None and is_file_tool and detail:
                    existing = next(
                        (item for item in reversed(st["trace"]) if item.get("kind") == "tool" and item.get("label") == label and item.get("detail") == detail),
                        None,
                    )
                    if existing is not None:
                        existing["stepIndex"] = call_id
                        existing["count"] = int(existing.get("count") or 1) + 1

                if existing is not None:
                    if detail:
                        existing["detail"] = detail
                    if raw_out:
                        existing["output"] = raw_out
                    existing["state"] = status_val
                    if status_val in ("DONE", "ERROR") and call_id and call_id in self.tool_starts:
                        existing["duration"] = round(max(0.01, now_ts - self.tool_starts.pop(call_id)), 2)
                else:
                    if call_id and status_val == "ACTIVE":
                        self.tool_starts[call_id] = now_ts
                    st["trace"].append({
                        "stepIndex": call_id,
                        "kind": "note" if is_note else "tool",
                        "label": label,
                        "detail": detail,
                        "output": raw_out,
                        "state": "DONE" if is_note else status_val,
                        "duration": None,
                        "count": 1,
                    })
            elif kind == "usage_update":
                used = int(upd.get("used") or 0)
                if used:
                    st["tokens"] = used

        self._flush_state(force=force_flush)

    def _prepare_prompt(self, req):
        req_id = req.get("requestId", int(time.time() * 1000))
        prompt = (req.get("prompt") or "").strip()
        attach_paths = []
        for p in (req.get("attachmentPaths") or []):
            ps = str(p or "").strip()
            if ps and os.path.isfile(ps) and ps not in attach_paths:
                attach_paths.append(ps)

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
            prune_old_attachments()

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
            prune_old_attachments()

        if len(attach_paths) == 1:
            prompt = f"[Attached image — inspect with read_file/view_file: {attach_paths[0]}]\n\n{prompt}"
        elif len(attach_paths) > 1:
            lines = "\n".join(f"- {p}" for p in attach_paths)
            prompt = f"[Attached images — inspect with read_file/view_file:\n{lines}\n]\n\n{prompt}"
        return prompt

    def run_turn(self, req):
        req_id = req.get("requestId", int(time.time() * 1000))
        prompt = self._prepare_prompt(req)
        if not prompt:
            st = {"requestId": req_id, "status": "error", "error": "Empty prompt."}
            atomic_write(resp_file_for(req_id), st)
            return st

        cwd = req.get("cwd") or DEFAULT_CWD
        if not os.path.isdir(cwd):
            cwd = os.path.expanduser("~")

        self.turn_started = time.time()
        self.last_activity = self.turn_started
        self.last_flush = 0.0
        self.tool_starts = {}
        self.cancel_requested = False
        with self.state_lock:
            self.turn_state = {
                "requestId": req_id,
                "slot": self.slot_id,
                "status": "running",
                "phase": "Daemon Ready...",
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
                "agyPid": self.proc.pid if self.proc else 0,
                "updatedAt": time.time(),
            }
        self._flush_state(force=True)

        try:
            self.ensure_started()
            with self.state_lock:
                self.turn_state["agyPid"] = self.proc.pid

            req_cid = str(req.get("conversationId") or "").strip()
            model_id = str(req.get("model") or "").strip()
            res_prompt = None

            for turn_attempt in range(2):
                if self.cancel_requested:
                    break
                if req_cid and (req_cid != self.active_session_id or cwd != self.active_cwd):
                    last_resume_err = None
                    resumed = False
                    for attempt in range(2):
                        if self.cancel_requested:
                            break
                        try:
                            self.ensure_started()
                            with self.state_lock:
                                self.turn_state["agyPid"] = self.proc.pid
                                self.turn_state["phase"] = (
                                    "Restarting ACP..." if turn_attempt > 0
                                    else ("Resuming chat..." if attempt == 0 else "Retrying resume...")
                                )
                            self._flush_state(force=True)
                            self.call("session/resume", {"sessionId": req_cid, "cwd": cwd, "mcpServers": []}, timeout=60)
                            self.active_session_id = req_cid
                            resumed = True
                            break
                        except Exception as exc:
                            last_resume_err = exc
                            err_low = str(exc).lower()
                            if attempt == 0 and ("timeout" in err_low or "exited" in err_low or "broken pipe" in err_low or "write failed" in err_low):
                                self.shutdown()
                                time.sleep(1.0)
                                continue
                            break
                    if not resumed and not self.cancel_requested:
                        raise RuntimeError(
                            f"Could not resume chat {req_cid[:8]} ({last_resume_err}). "
                            "Kept your existing chat — tap Retry when connection stabilizes."
                        )
                    self.active_cwd = cwd
                    self.active_model = ""
                    self.active_mode = ""
                elif not req_cid and (not self.active_session_id or cwd != self.active_cwd or req_cid != self.active_session_id):
                    self.ensure_started()
                    res_new = self.call("session/new", {"cwd": cwd, "mcpServers": []}, timeout=45)
                    self.active_session_id = res_new.get("sessionId") or ""
                    self.active_cwd = cwd
                    self.active_model = ""
                    self.active_mode = ""

                sid = self.active_session_id
                with self.state_lock:
                    self.turn_state["conversationId"] = sid

                if model_id and model_id != self.active_model:
                    try:
                        self.call("session/set_model", {"sessionId": sid, "modelId": model_id}, timeout=10)
                        self.active_model = model_id
                    except Exception as exc:
                        err_low = str(exc).lower()
                        if turn_attempt == 0 and ("unknown model" in err_low or "model not found" in err_low):
                            # Stale/broken agy acp model registry: kill and restart worker once.
                            with self.state_lock:
                                self.turn_state["phase"] = "Refreshing model list..."
                            self._flush_state(force=True)
                            self.shutdown()
                            time.sleep(0.5)
                            continue
                        raise

                if self.cancel_requested:
                    break

                with self.state_lock:
                    self.turn_state["phase"] = "Thinking..."
                self._flush_state(force=True)

                res_prompt = self.call_with_idle_timeout(
                    "session/prompt",
                    {"sessionId": sid, "prompt": [{"type": "text", "text": prompt}]},
                    idle_timeout=PROMPT_IDLE_TIMEOUT_SECONDS,
                )

                with self.state_lock:
                    cur_txt = (self.turn_state.get("text") or "").lower()
                stale_model_output = (
                    "failed to construct executor" in cur_txt
                    and ("unknown model key" in cur_txt or "model not found" in cur_txt)
                )
                if stale_model_output and turn_attempt == 0 and not self.cancel_requested:
                    # agy acp returned executor model error as assistant text — recycle worker and retry once.
                    with self.state_lock:
                        self.turn_state["text"] = ""
                        self.turn_state["thoughts"] = ""
                        self.turn_state["trace"] = []
                        self.turn_state["phase"] = "Restarting ACP..."
                    self._flush_state(force=True)
                    self.shutdown()
                    time.sleep(0.5)
                    continue
                if stale_model_output:
                    self.shutdown()
                break

            if self.cancel_requested or res_prompt is None:
                with self.state_lock:
                    self.turn_state["status"] = "stopped"
                    self.turn_state["phase"] = "Stopped"
                    self.turn_state["duration"] = round(time.time() - self.turn_started, 2)
                self._flush_state(force=True)
                return self.get_state_snapshot()

            stop_reason = res_prompt.get("stopReason") or "end_turn"
            usage = res_prompt.get("usage") or {}
            with self.state_lock:
                if usage:
                    self.turn_state["usage"] = {
                        "input": int(usage.get("inputTokens") or 0),
                        "output": int(usage.get("outputTokens") or 0),
                        "thinking": int(usage.get("thoughtTokens") or 0),
                        "cacheRead": int(usage.get("cachedReadTokens") or 0),
                        "total": int(usage.get("totalTokens") or 0),
                    }
                    self.turn_state["tokens"] = self.turn_state["usage"]["total"]
                    think_tok = self.turn_state["usage"]["thinking"]
                    if think_tok:
                        for tr in self.turn_state["trace"]:
                            if tr.get("kind") == "thinking" and not tr.get("detail"):
                                tr["detail"] = f"{think_tok:,} tok"

                self.turn_state["duration"] = round(time.time() - self.turn_started, 2)
                if stop_reason == "cancelled" or self.cancel_requested:
                    self.turn_state["status"] = "stopped"
                    self.turn_state["phase"] = "Stopped"
                else:
                    self.turn_state["status"] = "done"
                    self.turn_state["phase"] = "Done"
            self._flush_state(force=True)
            snap = self.get_state_snapshot()
            if req.get("notifyMode") == "termux" and snap["duration"] >= 3.5:
                if snap["status"] == "done":
                    snippet = snap["text"].strip().replace("\n", " ")[:110] or "Reply ready"
                    notify_bg("AGY Pocket Ready", snippet, tag=str(req_id)[-6:])
                elif snap["status"] == "error":
                    notify_bg("AGY Pocket Error", snap["error"] or "Turn failed", tag=str(req_id)[-6:])
            return snap
        except Exception as exc:
            with self.state_lock:
                self.turn_state["status"] = "stopped" if self.cancel_requested else "error"
                self.turn_state["phase"] = "Stopped" if self.cancel_requested else "Error"
                self.turn_state["error"] = "" if self.cancel_requested else str(exc)
                self.turn_state["duration"] = round(time.time() - self.turn_started, 2)
            self._flush_state(force=True)
            if not self.cancel_requested and (
                "broken pipe" in str(exc).lower()
                or "exited" in str(exc).lower()
                or "stalled with no updates" in str(exc).lower()
            ):
                self.shutdown()
            return self.get_state_snapshot()
        finally:
            self.last_activity = time.time()

    def cancel(self):
        self.cancel_requested = True
        if self.active_session_id and self.proc and self.proc.poll() is None:
            self.notify("session/cancel", {"sessionId": self.active_session_id})
        with self.state_lock:
            if self.turn_state and self.turn_state.get("status") == "running":
                self.turn_state["status"] = "stopped"
                self.turn_state["phase"] = "Stopped"
        self._flush_state(force=True)

    def is_alive(self):
        return bool(self.proc and self.proc.poll() is None)

    def shutdown(self):
        proc = self.proc
        self.proc = None
        self.active_session_id = ""
        if proc:
            if proc.poll() is None:
                try:
                    os.killpg(os.getpgid(proc.pid), signal.SIGTERM)
                except Exception:
                    try:
                        proc.terminate()
                    except Exception:
                        pass
                try:
                    proc.wait(timeout=0.5)
                except Exception:
                    try:
                        os.killpg(os.getpgid(proc.pid), signal.SIGKILL)
                    except Exception:
                        try:
                            proc.kill()
                        except Exception:
                            pass
            for pipe in (proc.stdin, proc.stdout, proc.stderr):
                if pipe:
                    try:
                        pipe.close()
                    except Exception:
                        pass


class DaemonPool:
    """Manages up to MAX_WORKERS isolated ACP processes with session affinity."""

    def __init__(self):
        self.lock = threading.Lock()
        self.cond = threading.Condition(self.lock)
        self.workers = []
        self.req_workers = {}
        self.req_events = {}
        self.req_results = {}
        self.pending_reqs = {}
        self.cancelled_queued = set()
        self.started_at = time.time()
        self.last_activity = time.time()

    def busy_count(self):
        with self.lock:
            return sum(1 for w in self.workers if w.busy)

    def _trim_history_locked(self):
        if len(self.req_events) > 96:
            old_keys = list(self.req_events.keys())[:-48]
            for k in old_keys:
                if k in self.req_results:
                    self.req_events.pop(k, None)
                    self.req_results.pop(k, None)
                    self.req_workers.pop(k, None)
                    self.pending_reqs.pop(k, None)

    def _pick_worker_locked(self, req_cid, cap):
        idle = [w for w in self.workers if not w.busy]
        if idle:
            if req_cid:
                for w in idle:
                    if w.active_session_id == req_cid and w.is_alive():
                        return w
            for w in idle:
                if not w.active_session_id:
                    return w
            idle.sort(key=lambda w: w.last_activity)
            return idle[0]
        if len(self.workers) < cap:
            w = AcpWorker(len(self.workers), self)
            self.workers.append(w)
            return w
        return None

    def submit_or_wait(self, req, wait=False):
        req_id = req.get("requestId")
        if not req_id:
            req_id = int(time.time() * 1000)
            req = {**req, "requestId": req_id}
        rkey = str(req_id)

        try:
            cap = max(1, min(MAX_WORKERS, int(req.get("maxParallel") or MAX_WORKERS)))
        except (TypeError, ValueError):
            cap = MAX_WORKERS
        req_cid = str(req.get("conversationId") or "").strip()

        with self.lock:
            self.last_activity = time.time()
            if rkey in self.req_results:
                return self.req_results[rkey] if wait else None

            ev = self.req_events.get(rkey)
            if ev is None:
                ev = threading.Event()
                self.req_events[rkey] = ev
                self.pending_reqs[rkey] = {
                    "requestId": req_id,
                    "status": "running",
                    "phase": "Waiting for slot...",
                    "conversationId": req_cid,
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
                self._trim_history_locked()

                def _runner():
                    worker = None
                    try:
                        with self.lock:
                            while True:
                                if rkey in self.cancelled_queued:
                                    self.cancelled_queued.discard(rkey)
                                    st = dict(self.pending_reqs.get(rkey) or {"requestId": req_id})
                                    st["status"] = "stopped"
                                    st["phase"] = "Stopped"
                                    st["updatedAt"] = time.time()
                                    self.pending_reqs.pop(rkey, None)
                                    self.req_results[rkey] = st
                                    try:
                                        atomic_write(resp_file_for(req_id), st)
                                    except Exception:
                                        pass
                                    ev.set()
                                    return
                                worker = self._pick_worker_locked(req_cid, cap)
                                if worker is not None:
                                    worker.busy = True
                                    self.req_workers[rkey] = worker
                                    self.pending_reqs.pop(rkey, None)
                                    break
                                self.cond.wait()

                        st = worker.run_turn(req)
                    except Exception as exc:
                        st = {"requestId": req_id, "status": "error", "phase": "Error", "error": str(exc)}
                    finally:
                        with self.lock:
                            self.last_activity = time.time()
                            if worker is not None:
                                worker.busy = False
                            self.req_results[rkey] = st
                            self.pending_reqs.pop(rkey, None)
                            self.cond.notify_all()
                        ev.set()

                threading.Thread(target=_runner, daemon=True).start()

        if wait:
            ev.wait(timeout=None)
            with self.lock:
                return self.req_results.get(rkey) or {"requestId": req_id, "status": "error", "error": "Stopped"}
        return None

    def get_state(self, req_id=None):
        if req_id:
            rkey = str(req_id)
            with self.lock:
                if rkey in self.req_results:
                    return dict(self.req_results[rkey])
                w = self.req_workers.get(rkey)
                pending = self.pending_reqs.get(rkey)
            if w is not None:
                snap = w.get_state_snapshot()
                if snap and str(snap.get("requestId", "")) == rkey:
                    return snap
            if pending is not None:
                return dict(pending)
            rf = resp_file_for(rkey)
            if os.path.isfile(rf):
                try:
                    with open(rf, "r", encoding="utf-8") as f:
                        return json.load(f)
                except Exception:
                    pass
            return None

        with self.lock:
            for w in self.workers:
                if w.busy:
                    snap = w.get_state_snapshot()
                    if snap:
                        return snap
            for w in reversed(self.workers):
                snap = w.get_state_snapshot()
                if snap:
                    return snap
        return None

    def get_states(self, req_ids):
        out = {}
        for rid in req_ids:
            rkey = str(rid).strip()
            if not rkey:
                continue
            st = self.get_state(rkey)
            if st:
                out[rkey] = st
        return out

    def invalidate_session(self, cid):
        cid = str(cid or "").strip()
        if not cid:
            return
        with self.lock:
            for w in self.workers:
                if not w.busy and w.active_session_id == cid:
                    w.active_session_id = ""

    def cancel(self, req_id=None):
        if req_id:
            rkey = str(req_id)
            with self.lock:
                if rkey in self.pending_reqs:
                    self.cancelled_queued.add(rkey)
                    self.cond.notify_all()
                    return
                w = self.req_workers.get(rkey)
            if w is not None:
                snap = w.get_state_snapshot()
                if snap and str(snap.get("requestId", "")) == rkey:
                    w.cancel()
            return

        with self.lock:
            for rkey in list(self.pending_reqs.keys()):
                self.cancelled_queued.add(rkey)
            workers = list(self.workers)
            self.cond.notify_all()
        for w in workers:
            if w.busy:
                w.cancel()

    def health_info(self):
        with self.lock:
            busy_workers = [w for w in self.workers if w.busy]
            alive_workers = [w for w in self.workers if w.is_alive()]
            slot0_pid = self.workers[0].proc.pid if (self.workers and self.workers[0].proc) else 0
            return {
                "ok": True,
                "version": DAEMON_VERSION,
                "busy": len(busy_workers) > 0,
                "busyCount": len(busy_workers),
                "workerCount": len(alive_workers),
                "maxParallel": MAX_WORKERS,
                "activeSessions": [w.active_session_id for w in alive_workers if w.active_session_id],
                "pid": os.getpid(),
                "acpPid": slot0_pid,
                "uptime": round(time.time() - self.started_at, 1),
                "wakeLock": bool(_wake_lock_held),
            }

    def idle_tick(self):
        now = time.time()
        to_shutdown_extra = []
        shutdown_whole = False
        with self.lock:
            any_busy = any(w.busy for w in self.workers)
            if IDLE_SHUTDOWN_SECONDS and not any_busy and (now - self.last_activity) > IDLE_SHUTDOWN_SECONDS:
                shutdown_whole = True
            else:
                for w in self.workers:
                    if w.slot_id > 0 and not w.busy and w.is_alive() and (now - w.last_activity) > EXTRA_SLOT_IDLE_SECONDS:
                        to_shutdown_extra.append(w)
        for w in to_shutdown_extra:
            w.shutdown()
        return shutdown_whole

    def shutdown_all(self):
        with self.lock:
            workers = list(self.workers)
        for w in workers:
            w.shutdown()


POOL = DaemonPool()
SERVER = None


class DaemonHandler(BaseHTTPRequestHandler):
    def log_message(self, format, *args):
        return

    def _send_json(self, code, obj):
        body = json.dumps(obj, ensure_ascii=False).encode("utf-8")
        try:
            self.send_response(code)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Access-Control-Allow-Origin", "*")
            self.send_header("Access-Control-Allow-Methods", "GET, POST, OPTIONS")
            self.send_header("Access-Control-Allow-Headers", "Content-Type")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
        except (BrokenPipeError, ConnectionResetError):
            pass

    def do_OPTIONS(self):
        self._send_json(200, {"ok": True})

    def do_GET(self):
        parsed = urllib.parse.urlparse(self.path)
        if parsed.path == "/health":
            self._send_json(200, POOL.health_info())
            return
        if parsed.path == "/state":
            qs = urllib.parse.parse_qs(parsed.query)
            req_id = (qs.get("requestId") or [""])[0]
            st = POOL.get_state(req_id or None)
            if st:
                self._send_json(200, {"ok": True, "state": st})
            else:
                self._send_json(200, {"ok": False, "state": None})
            return
        if parsed.path == "/states":
            qs = urllib.parse.parse_qs(parsed.query)
            raw_ids = (qs.get("requestIds") or [""])[0]
            req_ids = [x for x in raw_ids.split(",") if x.strip()]
            self._send_json(200, {"ok": True, "states": POOL.get_states(req_ids), "busyCount": POOL.busy_count()})
            return
        self._send_json(404, {"ok": False, "error": "Not found"})

    def do_POST(self):
        try:
            length = int(self.headers.get("Content-Length") or 0)
        except ValueError:
            self._send_json(400, {"ok": False, "error": "Invalid Content-Length"})
            return
        raw = self.rfile.read(length) if length > 0 else b"{}"
        try:
            payload = json.loads(raw.decode("utf-8")) if raw else {}
        except Exception:
            self._send_json(400, {"ok": False, "error": "Invalid JSON body"})
            return

        if self.path == "/chat":
            if payload.get("wait"):
                st = POOL.submit_or_wait(payload, wait=True)
                self._send_json(200, {"ok": True, "state": st})
            else:
                POOL.submit_or_wait(payload, wait=False)
                self._send_json(200, {"ok": True, "accepted": True})
            return
        if self.path == "/stop":
            POOL.cancel(payload.get("requestId") or None)
            self._send_json(200, {"ok": True})
            return
        if self.path == "/invalidate_session":
            POOL.invalidate_session(payload.get("conversationId") or "")
            self._send_json(200, {"ok": True})
            return
        if self.path == "/shutdown":
            self._send_json(200, {"ok": True})
            threading.Thread(target=_stop_server, daemon=True).start()
            return
        self._send_json(404, {"ok": False, "error": "Not found"})


def _stop_server():
    if not _stop_lock.acquire(blocking=False):
        return
    try:
        time.sleep(0.02)
        try:
            POOL.shutdown_all()
        except Exception:
            pass
        _set_daemon_notif(False)
        release_wake_lock()
        try:
            if SERVER:
                SERVER.shutdown()
                SERVER.server_close()
        except Exception:
            pass
        try:
            if os.path.isfile(DAEMON_PID_FILE):
                os.remove(DAEMON_PID_FILE)
        except OSError:
            pass
    finally:
        STOP_EVENT.set()
        STOP_DONE.set()
        _stop_lock.release()


class QuietHTTPServer(ThreadingHTTPServer):
    daemon_threads = True
    allow_reuse_address = True

    def handle_error(self, request, client_address):
        _, exc, _ = sys.exc_info()
        if isinstance(exc, (BrokenPipeError, ConnectionResetError)):
            return
        super().handle_error(request, client_address)


def main():
    global SERVER

    def _sig(_signum, _frame):
        threading.Thread(target=_stop_server, daemon=True).start()

    signal.signal(signal.SIGTERM, _sig)
    signal.signal(signal.SIGINT, _sig)

    try:
        SERVER = QuietHTTPServer(("127.0.0.1", DAEMON_PORT), DaemonHandler)
    except OSError as exc:
        if getattr(exc, "errno", None) == 98:
            # Another daemon instance is already bound to DAEMON_PORT.
            return
        raise

    with open(DAEMON_PID_FILE, "w", encoding="utf-8") as f:
        f.write(str(os.getpid()))

    srv_thread = threading.Thread(target=SERVER.serve_forever, daemon=True)
    srv_thread.start()

    # Keep HTTP /health instantaneous: run wake lock, disk cleanup, and ACP warmup in background.
    threading.Thread(target=acquire_wake_lock, daemon=True).start()
    threading.Thread(target=lambda: (cleanup_stale_files(), prune_old_attachments()), daemon=True).start()
    _set_daemon_notif(True)

    try:
        with POOL.lock:
            if not POOL.workers:
                slot0 = AcpWorker(0, POOL)
                POOL.workers.append(slot0)
                threading.Thread(target=slot0.ensure_started, daemon=True).start()
    except Exception:
        pass

    try:
        while srv_thread.is_alive() and not STOP_EVENT.is_set():
            if STOP_EVENT.wait(1.0):
                break
            try:
                if POOL.idle_tick():
                    _stop_server()
                    break
            except Exception:
                pass
    except KeyboardInterrupt:
        _stop_server()
    finally:
        if not STOP_DONE.is_set():
            try:
                _stop_server()
            except Exception:
                pass
        STOP_DONE.wait(timeout=6.0)
        try:
            if SERVER:
                SERVER.server_close()
        except Exception:
            pass


if __name__ == "__main__":
    main()
