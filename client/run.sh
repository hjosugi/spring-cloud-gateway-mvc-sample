#!/usr/bin/env bash
# Runs the test plan as the old client against sample-api and as the new client against the gateway,
# then compares the two runs. Settings come from the environment:
#
#   SAMPLE_API_URL         base URL of sample-api, e.g. http://sample-api:8080
#   GATEWAY_URL            base URL of the gateway, e.g. http://gateway:8080
#   CAPTURE_TOKEN          sample-api's capture token (SAMPLE_API_CAPTURE_TOKEN)
#   RUN_ID                 optional; tells this run's captures apart from earlier ones
#   RESULTS_DIR            optional; where the JMeter result files go
set -euo pipefail

: "${SAMPLE_API_URL:?set SAMPLE_API_URL}"
: "${GATEWAY_URL:?set GATEWAY_URL}"
: "${CAPTURE_TOKEN:?set CAPTURE_TOKEN}"
RUN_ID="${RUN_ID:-run-$(date -u +%Y%m%dT%H%M%SZ)-$RANDOM}"
RESULTS_DIR="${RESULTS_DIR:-$(pwd)/results/${RUN_ID}}"
HERE="$(cd "$(dirname "$0")" && pwd)"
JMETER="${JMETER:-jmeter}"
mkdir -p "${RESULTS_DIR}"

say() { printf '{"level":"INFO","logger_name":"client.run","message":"%s"}\n' "$1"; }

# host and port of a URL such as http://name:8080
host_of() { local rest="${1#*://}"; rest="${rest%%/*}"; echo "${rest%%:*}"; }
port_of() { local rest="${1#*://}"; rest="${rest%%/*}"; [[ "${rest}" == *:* ]] && echo "${rest##*:}" || echo 80; }

run() {
    local mode="$1" url="$2"
    say "JMeter ${mode} run against ${url} (run id ${RUN_ID})"
    # JMeter's console output is informational; keep it on stdout so that only real errors reach stderr.
    "${JMETER}" -n -t "${HERE}/old-vs-new.jmx" \
        -p "${HERE}/jmeter.properties" -q "${HERE}/${mode}.properties" \
        -Jtarget_host="$(host_of "${url}")" -Jtarget_port="$(port_of "${url}")" \
        -Jrun_id="${RUN_ID}" \
        -l "${RESULTS_DIR}/${mode}.csv" -j "${RESULTS_DIR}/jmeter-${mode}.log" 2>&1
}

run old "${SAMPLE_API_URL}"
run new "${GATEWAY_URL}"

say "comparing the two runs"
python3 "${HERE}/compare.py" "${RESULTS_DIR}/old.csv" "${RESULTS_DIR}/new.csv" \
    --run-id "${RUN_ID}" --capture-url "${SAMPLE_API_URL}" --capture-token "${CAPTURE_TOKEN}"
