#!/usr/bin/env python3
"""Compares the old run (client -> sample-api) with the new run (client -> gateway -> sample-api).

Three things are checked for every request of the test plan:

1. The client's requests differ by `additional` only. Taking that member out of the new body must give
   the old body byte for byte, and its value must be ten letters and digits.
2. sample-api received the same request both times: request line, header lines and the SHA-256 of the
   body, as recorded by sample-api's request capture. So `additional` never reached it.
3. The client received the same response both times: status line, header lines and body bytes.
   Date is left out because it is the time of each answer; Connection and Keep-Alive describe each
   client's own connection.

The report is one JSON object per line on stdout. The exit status is 0 only when every request matches.
"""
import argparse
import base64
import csv
import hashlib
import json
import re
import sys
import urllib.request

csv.field_size_limit(sys.maxsize)

ADDITIONAL = re.compile(rb'"additional"\s*:\s*"([^"]*)"')
PER_CONNECTION = {"date", "connection", "keep-alive"}
CAPTURE_PER_CONNECTION = {"connection", "keep-alive"}


def log(level, message, **fields):
    print(json.dumps({"level": level, "logger_name": "client.compare", "message": message, **fields},
                     ensure_ascii=False), flush=True)


def read_results(path):
    with open(path, newline="", encoding="utf-8") as handle:
        return {row["label"]: row for row in csv.DictReader(handle)}


def b64(row, column):
    return base64.b64decode(row.get(column) or "")


def header_lines(raw):
    lines = raw.decode("iso-8859-1").replace("\r\n", "\n").split("\n")
    status = lines[0].strip() if lines else ""
    headers = []
    for line in lines[1:]:
        if not line.strip():
            continue
        name, _, value = line.partition(":")
        headers.append((name.strip(), value.strip()))
    return status, headers


def without(headers, names):
    return [f"{n}: {v}" for n, v in headers if n.lower() not in names]


def remove_additional(body):
    """Cuts the member the way the gateway does for these layouts: with the separator only it needed."""
    patterns = [
        rb',\s*"additional"\s*:\s*"[^"]*"',   # after another member
        rb'"additional"\s*:\s*"[^"]*"\s*,\s*',  # first of several
        rb'"additional"\s*:\s*"[^"]*"',        # the only member
    ]
    for pattern in patterns:
        cut, count = re.subn(pattern, b"", body, count=1)
        if count:
            return cut
    return body


def fetch_capture(base_url, token, capture_id):
    request = urllib.request.Request(f"{base_url}/__capture/{capture_id}", headers={"X-Capture-Token": token})
    with urllib.request.urlopen(request, timeout=10) as response:
        return json.load(response)["requests"]


def capture_view(captured):
    return {
        "method": captured["method"],
        "requestUri": captured["requestUri"],
        "queryString": captured["queryString"],
        "protocol": captured["protocol"],
        "headers": [f"{n}: {v}" for n, v in captured["headers"] if n.lower() not in CAPTURE_PER_CONNECTION],
        "bodyLength": captured["bodyLength"],
        "bodySha256": captured["bodySha256"],
    }


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("old")
    parser.add_argument("new")
    parser.add_argument("--run-id", required=True)
    parser.add_argument("--capture-url", required=True, help="sample-api base URL, for its request capture")
    parser.add_argument("--capture-token", required=True)
    args = parser.parse_args()

    old, new = read_results(args.old), read_results(args.new)
    failures = 0
    for label in old:
        problems = []
        o, n = old[label], new.get(label)
        if n is None:
            problems.append("missing from the new run")
        else:
            # 1. the client's requests
            old_body, new_body = b64(o, "req_body_b64"), b64(n, "req_body_b64")
            values = ADDITIONAL.findall(new_body)
            if remove_additional(new_body) != old_body:
                problems.append("request bodies differ by more than `additional`")
            for value in values:
                if not re.fullmatch(rb"[A-Za-z0-9]{10}", value):
                    problems.append(f"`additional` is not ten letters and digits: {value!r}")

            # 2. what sample-api received
            try:
                captured = fetch_capture(args.capture_url, args.capture_token, f"{args.run_id}-{label}")
            except Exception as error:  # noqa: BLE001 - reported as a mismatch
                captured = []
                problems.append(f"capture not readable: {error}")
            if len(captured) != 2:
                problems.append(f"sample-api recorded {len(captured)} requests, expected 2")
            else:
                received_old, received_new = capture_view(captured[0]), capture_view(captured[1])
                for key in received_old:
                    if received_old[key] != received_new[key]:
                        problems.append(f"sample-api received a different {key}: "
                                        f"{received_old[key]!r} != {received_new[key]!r}")

            # 3. what the client received
            if o["responseCode"] != n["responseCode"]:
                problems.append(f"status {o['responseCode']} != {n['responseCode']}")
            old_status, old_headers = header_lines(b64(o, "resp_headers_b64"))
            new_status, new_headers = header_lines(b64(n, "resp_headers_b64"))
            if old_status != new_status:
                problems.append(f"status line {old_status!r} != {new_status!r}")
            if without(old_headers, PER_CONNECTION) != without(new_headers, PER_CONNECTION):
                problems.append(f"response headers {without(old_headers, PER_CONNECTION)} != "
                                f"{without(new_headers, PER_CONNECTION)}")
            old_body_sha = hashlib.sha256(b64(o, "resp_body_b64")).hexdigest()
            new_body_sha = hashlib.sha256(b64(n, "resp_body_b64")).hexdigest()
            if old_body_sha != new_body_sha:
                problems.append(f"response bodies differ: sha256 {old_body_sha} != {new_body_sha}")

        if problems:
            failures += 1
            log("ERROR", f"{label}: old and new differ", label=label, problems=problems)
        else:
            log("INFO", f"{label}: identical", label=label, status=o["responseCode"],
                additional=[v.decode() for v in ADDITIONAL.findall(b64(n, "req_body_b64"))],
                response_sha256=hashlib.sha256(b64(o, "resp_body_b64")).hexdigest())

    extra = sorted(set(new) - set(old))
    for label in extra:
        failures += 1
        log("ERROR", f"{label}: only in the new run", label=label)
    level = "INFO" if failures == 0 else "ERROR"
    log(level, f"old/new comparison: {len(old) - failures} of {len(old)} requests identical",
        run_id=args.run_id, requests=len(old), mismatches=failures)
    return 0 if failures == 0 else 1


if __name__ == "__main__":
    sys.exit(main())
