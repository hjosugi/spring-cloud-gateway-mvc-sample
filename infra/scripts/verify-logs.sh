#!/usr/bin/env bash
# Checks the logs of the last client run where FireLens put them:
#   - S3 holds every log line: the four masked exchange-log points and, when the wiretap is switched on,
#     the four unmasked wiretap points, plus the client's own comparison report;
#   - CloudWatch Logs holds errors only.
source "$(dirname "$0")/lib.sh"

bucket="$(stack_output "${STACK_NAME}" LogBucket)"
error_group="$(stack_output "${STACK_NAME}" ErrorLogGroup)"
wiretap_enabled="$(stack_parameter "${STACK_NAME}" GatewayWiretapEnabled)"
# Older runs stay in the bucket, so the wiretap is checked from the start of the last client run.
run_id="$(cat "${ROOT}/.last-client-run" 2>/dev/null || true)"
work="$(mktemp -d)"
trap 'rm -rf "${work}"' EXIT

log "waiting for the log routers to upload (they flush every 10 seconds)"
sleep "${LOG_FLUSH_WAIT_SECONDS:-20}"

log "downloading s3://${bucket}/all/"
aws s3 cp --recursive --quiet "s3://${bucket}/all/" "${work}/s3/"
find "${work}/s3" -type f -name '*.jsonl' -exec cat {} + > "${work}/all.jsonl"

log "downloading CloudWatch Logs group ${error_group}"
aws logs filter-log-events --log-group-name "${error_group}" --query 'events[].message' --output json \
    > "${work}/errors.json"

python3 - "${work}/all.jsonl" "${work}/errors.json" "${wiretap_enabled}" "${run_id}" <<'PY'
import collections
import json
import sys

all_path, errors_path, wiretap_enabled = sys.argv[1], sys.argv[2], sys.argv[3] == "true"
# A run id reads ecs-20261213T100758Z; its records carry an ISO date such as 2026-12-13T10:07:58.123Z.
run_id = sys.argv[4]
since = ""
if len(run_id) == len("ecs-YYYYMMDDTHHMMSSZ") and run_id.startswith("ecs-"):
    d = run_id[4:]
    since = f"{d[0:4]}-{d[4:6]}-{d[6:8]}T{d[9:11]}:{d[11:13]}:{d[13:15]}"
records = []
with open(all_path, encoding="utf-8") as handle:
    for line in handle:
        line = line.strip()
        if line:
            records.append(json.loads(line))
errors = [json.loads(message) for message in json.load(open(errors_path))]

failures = []
def check(condition, message):
    print(("ok    " if condition else "FAIL  ") + message)
    if not condition:
        failures.append(message)

exchange = [r for r in records if r.get("logger_name") == "gateway.exchange"]
wiretap = [r for r in records if r.get("logger_name") == "gateway.wiretap"
           and str(r.get("date", ""))[:19] >= since]
compare = [r for r in records if r.get("logger_name") == "client.compare"]

by_id = collections.defaultdict(set)
for record in exchange:
    by_id[record["exchange_id"]].add(record["point"])
points = {"client_to_gateway", "gateway_to_sample_api", "sample_api_to_gateway", "gateway_to_client"}
complete = [i for i, seen in by_id.items() if seen == points]
check(len(complete) > 0 and len(complete) == len(by_id),
      f"exchange log: {len(complete)} of {len(by_id)} exchanges logged at all four points")

secrets = ["wonderland-1865", "can-we-fix-it", "through-the-looking-glass", "new-wonderland-2026", "not-the-password"]
leaked = [r for r in exchange if any(s in json.dumps(r, ensure_ascii=False) for s in secrets)]
check(not leaked, f"exchange log: no password in clear text ({len(exchange)} events)")
masked = [r for r in exchange if '"password":"****"' in r.get("body", "") or '"password": "****"' in r.get("body", "")]
check(len(masked) > 0, f"exchange log: {len(masked)} events show the password masked")

with_additional = [r for r in exchange if r["point"] == "client_to_gateway" and '"additional"' in r.get("body", "")]
forwarded = [r for r in exchange if r["point"] == "gateway_to_sample_api" and '"additional"' in r.get("body", "")]
check(len(with_additional) > 0 and not forwarded,
      f"exchange log: `additional` arrives in {len(with_additional)} requests and is forwarded in {len(forwarded)}")

if wiretap_enabled:
    tapped = collections.Counter(r["wiretap_point"] for r in wiretap)
    check(set(tapped) == points, f"wiretap: all four points present {dict(tapped)}")
    clear = [r for r in wiretap if any(s in r.get("wiretap_data", "") for s in secrets)]
    check(len(clear) > 0, f"wiretap: unmasked, {len(clear)} events carry a password in clear text")
else:
    check(not wiretap, f"wiretap: switched off, {len(wiretap)} events written by the last run")

summary = [r for r in compare if "old/new comparison" in r.get("message", "")]
check(bool(summary) and summary[-1].get("mismatches") == 0,
      f"client: {summary[-1]['message'] if summary else 'no comparison report found'}")

levels = collections.Counter(r.get("level", r.get("source")) for r in records)
check(levels.get("INFO", 0) > 0 and levels.get("ERROR", 0) > 0, f"S3 holds every level: {dict(levels)}")

not_errors = [e for e in errors if e.get("level") not in ("ERROR", "FATAL") and e.get("source") != "stderr"]
check(len(errors) > 0 and not not_errors,
      f"CloudWatch Logs: {len(errors)} events, all errors ({len(not_errors)} others)")
for event in errors[:5]:
    print(f"      {event.get('container_name', '?')}: {event.get('message', event.get('log', ''))[:120]}")

sys.exit(1 if failures else 0)
PY
