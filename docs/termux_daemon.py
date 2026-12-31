#!/usr/bin/env python3
"""
Minimal persistent loopback daemon for MiniApp Runner (Termux Daemon Bridge).

Install once inside Termux:
  pkg install python
  mkdir -p ~/.termux && grep -q '^allow-external-apps' ~/.termux/termux.properties 2>/dev/null || echo 'allow-external-apps = true' >> ~/.termux/termux.properties
  # Save this file to: ~/.miniapp_runner_daemon.py

MiniApp Runner automatically launches this script on 127.0.0.1:<port> with a
one-time 256-bit session token (never logged) and exchanges newline-delimited
JSON messages (max 256 KB per line).

Supported built-in message types:
  - {"type": "ping", "id": "..."}          -> {"type": "pong", "id": "...", "pid": ...}
  - {"type": "exec", "id": "...", "cmd": "...", "cwd": "..."}
      -> streams {"type": "stdout"|"stderr", "id": "...", "line": "..."}
      -> finishes with {"type": "exit", "id": "...", "code": 0}
  - {"type": "cancel", "id": "..."}        -> terminates running exec task
"""

import argparse
import json
import os
import signal
import socket
import subprocess
import sys
import threading
import time

MAX_LINE_BYTES = 256 * 1024


def send_json(sock: socket.socket, lock: threading.Lock, obj: dict) -> None:
    line = json.dumps(obj, ensure_ascii=False, separators=(",", ":")) + "\n"
    data = line.encode("utf-8")
    if len(data) > MAX_LINE_BYTES:
        data = json.dumps({"type": "error", "error": "line_too_large"}).encode("utf-8") + b"\n"
    with lock:
        sock.sendall(data)


def main() -> int:
    parser = argparse.ArgumentParser(description="MiniApp Runner Termux Daemon")
    parser.add_argument("--host", default="127.0.0.1")
    parser.add_argument("--port", type=int, required=True)
    parser.add_argument("--token", required=True)
    args = parser.parse_args()

    sock = socket.create_connection((args.host, args.port), timeout=10)
    sock.settimeout(None)
    send_lock = threading.Lock()
    procs = {}
    procs_lock = threading.Lock()

    # Authenticate with one-time session token (never print token)
    send_json(sock, send_lock, {"token": args.token})
    send_json(sock, send_lock, {"type": "ready", "pid": os.getpid()})

    def stream_pipe(pipe, ev_type: str, req_id: str) -> None:
        try:
            for raw in iter(pipe.readline, ""):
                send_json(sock, send_lock, {"type": ev_type, "id": req_id, "line": raw.rstrip("\r\n")})
        except Exception:
            pass
        finally:
            try:
                pipe.close()
            except Exception:
                pass

    def run_exec(req_id: str, cmd: str, cwd: str) -> None:
        work_dir = cwd if (cwd and os.path.isdir(cwd)) else os.path.expanduser("~")
        try:
            proc = subprocess.Popen(
                cmd,
                shell=True,
                cwd=work_dir,
                stdout=subprocess.PIPE,
                stderr=subprocess.PIPE,
                text=True,
                bufsize=1,
                start_new_session=True,
            )
        except Exception as exc:
            send_json(sock, send_lock, {"type": "exit", "id": req_id, "code": -1, "error": str(exc)})
            return

        with procs_lock:
            procs[req_id] = proc

        t_out = threading.Thread(target=stream_pipe, args=(proc.stdout, "stdout", req_id), daemon=True)
        t_err = threading.Thread(target=stream_pipe, args=(proc.stderr, "stderr", req_id), daemon=True)
        t_out.start()
        t_err.start()
        code = proc.wait()
        t_out.join(timeout=2)
        t_err.join(timeout=2)

        with procs_lock:
            procs.pop(req_id, None)

        send_json(sock, send_lock, {"type": "exit", "id": req_id, "code": code})

    def cancel_task(req_id: str) -> None:
        with procs_lock:
            proc = procs.get(req_id)
        if not proc:
            return
        try:
            os.killpg(os.getpgid(proc.pid), signal.SIGTERM)
        except Exception:
            try:
                proc.terminate()
            except Exception:
                pass

    buf = b""
    try:
        while True:
            chunk = sock.recv(8192)
            if not chunk:
                break
            buf += chunk
            while b"\n" in buf:
                raw_line, buf = buf.split(b"\n", 1)
                raw_line = raw_line.strip()
                if not raw_line:
                    continue
                try:
                    msg = json.loads(raw_line.decode("utf-8"))
                except Exception:
                    continue
                mtype = msg.get("type", "")
                req_id = str(msg.get("id") or f"task-{int(time.time() * 1000)}")

                if mtype == "ping":
                    send_json(sock, send_lock, {"type": "pong", "id": req_id, "pid": os.getpid()})
                elif mtype == "exec":
                    cmd = str(msg.get("cmd") or "").strip()
                    if not cmd:
                        send_json(sock, send_lock, {"type": "exit", "id": req_id, "code": -1, "error": "empty_cmd"})
                        continue
                    cwd = str(msg.get("cwd") or "").strip()
                    threading.Thread(target=run_exec, args=(req_id, cmd, cwd), daemon=True).start()
                elif mtype == "cancel":
                    cancel_task(req_id)
    finally:
        with procs_lock:
            for p in list(procs.values()):
                try:
                    os.killpg(os.getpgid(p.pid), signal.SIGTERM)
                except Exception:
                    pass
        try:
            sock.close()
        except Exception:
            pass

    return 0


if __name__ == "__main__":
    sys.exit(main())
