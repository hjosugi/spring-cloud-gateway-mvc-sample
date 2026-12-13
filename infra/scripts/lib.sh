#!/usr/bin/env bash
# Shared by the scripts in this directory: reads .env and points the AWS CLI at the chosen target,
# TARGET=local (the Floci emulator from emulator.sh) or TARGET=aws (the account of AWS_PROFILE).
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
if [[ -f "${ROOT}/.env" ]]; then
    set -a
    # shellcheck disable=SC1091
    source "${ROOT}/.env"
    set +a
fi

TARGET="${TARGET:-local}"
AWS_REGION="${AWS_REGION:-us-east-1}"
STACK_NAME="${STACK_NAME:-scg-mvc-sample}"
ECR_STACK_NAME="${STACK_NAME}-ecr"
# The emulated ECR hands out image names with Floci's own port, so the host must use the same one.
EMULATOR_PORT=4566
EMULATOR_ACCOUNT_ID=000000000000
FLOCI_IMAGE="${FLOCI_IMAGE:-docker.io/floci/floci:2.6.0}"
DIND_IMAGE="${DIND_IMAGE:-docker.io/library/docker:29-dind}"
EMULATOR_CONTAINER="${STACK_NAME}-emulator"
CONTAINER_CLI="${CONTAINER_CLI:-$(command -v podman || command -v docker)}"

case "${TARGET}" in
    local)
        export AWS_ENDPOINT_URL="http://localhost:${EMULATOR_PORT}"
        export AWS_ACCESS_KEY_ID=test AWS_SECRET_ACCESS_KEY=test
        unset AWS_PROFILE AWS_SESSION_TOKEN
        ;;
    aws)
        unset AWS_ENDPOINT_URL
        if [[ -n "${AWS_PROFILE:-}" ]]; then export AWS_PROFILE; else unset AWS_PROFILE; fi
        ;;
    *)
        echo "TARGET must be local or aws, not '${TARGET}'" >&2
        exit 2
        ;;
esac
export AWS_REGION AWS_DEFAULT_REGION="${AWS_REGION}" AWS_PAGER=""

log() { printf '\033[1m==> %s\033[0m\n' "$*" >&2; }

stack_output() {
    aws cloudformation describe-stacks --stack-name "$1" \
        --query "Stacks[0].Outputs[?OutputKey=='$2'].OutputValue" --output text
}

# Runs a docker command against the emulator's own Docker engine.
emulator_docker() {
    "${CONTAINER_CLI}" exec -i "${EMULATOR_CONTAINER}" docker "$@"
}
