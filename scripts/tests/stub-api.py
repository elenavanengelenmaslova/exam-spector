#!/usr/bin/env python3
"""Loopback stub of the ExamSpector inspection API. TEST TOOLING ONLY.

It proves the scenario runner's own logic against canned responses. It is not a model of
AWS behaviour and nothing it returns is a live result.

Python 3 standard library only. Binds 127.0.0.1 on a random port and prints that port
(one line) on stdout. Stops cleanly (exit 0) on SIGTERM or SIGINT.

Usage: stub-api.py --rules FILE [--log FILE]

Rules file (JSON): {"rules": [Rule, ...]}. The first rule whose bodyContains matches the
POST body wins. A Rule has:
  name             label only
  bodyContains     string or list of strings, all must occur in the raw body ("" = any)
  post             {"status": 202|400|500, "body": {...}}   default {"status": 202}
  poll             statuses replayed by GET, one per read, the last one repeats
                   (default ["RUNNING", "COMPLETED"]); never terminal = never COMPLETED/FAILED
  report           object merged over the default report when the status is COMPLETED
  tamperOriginal   true: report.original differs from the request body
  unknownInspection true: GET for this inspection answers 404

Request log (one line per request): "<METHOD> <path> <status> <header names>".
Header NAMES only, lower-cased and sorted; header values and bodies are never logged.
"""
import argparse
import json
import secrets
import signal
import sys
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

FORMAT_MAP = {
    "SINGLE_ANSWER": "MULTIPLE_CHOICE",
    "MULTIPLE_ANSWER": "MULTIPLE_RESPONSE",
}
INSPECTIONS_PATH = "/v1/inspections"
SIGV4_PREFIX = "AWS4-HMAC-SHA256"


def normalise_original(body):
    """Mirror RequestMapper.toDomain: trim strings, drop a blank explanation, map the format."""
    options = []
    for option in body.get("options") or []:
        mapped = {
            "id": str(option.get("id", "")).strip(),
            "text": str(option.get("text", "")).strip(),
            "isCorrect": option.get("isCorrect") is True,
        }
        explanation = option.get("explanation")
        if isinstance(explanation, str) and explanation.strip():
            mapped["explanation"] = explanation.strip()
        options.append(mapped)
    fmt = body.get("format")
    original = {
        "stem": str(body.get("stem", "")).strip(),
        "options": options,
        "format": FORMAT_MAP.get(fmt, fmt),
    }
    if body.get("examContext") is not None:
        original["examContext"] = body["examContext"]
    return original


def rule_matches(rule, raw_body):
    needles = rule.get("bodyContains", "")
    if isinstance(needles, str):
        needles = [needles]
    return all(n in raw_body for n in needles)


class State:
    def __init__(self, rules, log_path):
        self.rules = rules
        self.log_path = log_path
        self.lock = threading.Lock()
        self.inspections = {}  # id -> {"rule", "original", "reads"}

    def log(self, method, path, status, header_names):
        if not self.log_path:
            return
        line = "%s %s %d %s\n" % (method, path, status, ",".join(header_names))
        with self.lock:
            with open(self.log_path, "a", encoding="utf-8") as handle:
                handle.write(line)


def make_handler(state):
    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.0"

        def log_message(self, fmt, *args):  # silence the default stderr access log
            return

        def _reply(self, status, payload):
            data = json.dumps(payload).encode("utf-8")
            self.send_response(status)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(data)))
            self.end_headers()
            self.wfile.write(data)
            names = sorted({k.lower() for k in self.headers.keys()})
            state.log(self.command, self.path.split("?", 1)[0], status, names)

        def _signed(self):
            return (self.headers.get("Authorization") or "").startswith(SIGV4_PREFIX)

        def _read_body(self):
            length = int(self.headers.get("Content-Length") or 0)
            return self.rfile.read(length).decode("utf-8", errors="replace") if length else ""

        def do_POST(self):
            raw = self._read_body()
            path = self.path.split("?", 1)[0]
            if not self._signed():
                return self._reply(403, {"message": "Missing Authentication Token"})
            if path != INSPECTIONS_PATH:
                return self._reply(404, {"error": "Not found"})
            rule = next((r for r in state.rules if rule_matches(r, raw)), None)
            if rule is None:
                return self._reply(400, {"error": "No stub rule matches this request"})
            post = rule.get("post") or {"status": 202}
            status = int(post.get("status", 202))
            if status != 202:
                return self._reply(status, post.get("body") or {"error": "Stub error"})
            try:
                body = json.loads(raw)
            except ValueError:
                return self._reply(400, {"error": "Request body must be valid JSON"})
            inspection_id = secrets.token_hex(16)
            with state.lock:
                state.inspections[inspection_id] = {
                    "rule": rule,
                    "original": normalise_original(body if isinstance(body, dict) else {}),
                    "reads": 0,
                }
            return self._reply(202, {"inspectionId": inspection_id, "status": "ACCEPTED"})

        def do_GET(self):
            path = self.path.split("?", 1)[0]
            if not self._signed():
                return self._reply(403, {"message": "Missing Authentication Token"})
            prefix = INSPECTIONS_PATH + "/"
            if not path.startswith(prefix):
                return self._reply(404, {"error": "Not found"})
            inspection_id = path[len(prefix):]
            with state.lock:
                entry = state.inspections.get(inspection_id)
                if entry is not None:
                    index = entry["reads"]
                    entry["reads"] += 1
            if entry is None or entry["rule"].get("unknownInspection"):
                return self._reply(404, {"error": "Inspection not found"})
            sequence = entry["rule"].get("poll") or ["RUNNING", "COMPLETED"]
            status = sequence[min(index, len(sequence) - 1)]
            payload = {"inspectionId": inspection_id, "status": status}
            if status == "COMPLETED":
                original = dict(entry["original"])
                if entry["rule"].get("tamperOriginal"):
                    original["stem"] = original["stem"] + " (tampered)"
                report = {
                    "verdict": "REVIEW_ONLY",
                    "review": None,
                    "original": original,
                    "changes": [],
                    "unresolvedFindings": [],
                    "securityFindings": [],
                    "attempts": 1,
                }
                report.update(entry["rule"].get("report") or {})
                payload["report"] = report
            return self._reply(200, payload)

    return Handler


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--rules", required=True)
    parser.add_argument("--log")
    args = parser.parse_args()
    with open(args.rules, encoding="utf-8") as handle:
        rules = json.load(handle).get("rules", [])
    if args.log:
        open(args.log, "a", encoding="utf-8").close()
    state = State(rules, args.log)
    server = ThreadingHTTPServer(("127.0.0.1", 0), make_handler(state))
    server.daemon_threads = True

    def stop(_signum, _frame):
        threading.Thread(target=server.shutdown, daemon=True).start()

    signal.signal(signal.SIGTERM, stop)
    signal.signal(signal.SIGINT, stop)
    print(server.server_address[1], flush=True)
    server.serve_forever()
    server.server_close()
    return 0


if __name__ == "__main__":
    sys.exit(main())
