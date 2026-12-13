#!/usr/bin/env bash
# Builds the comparison client and runs it once from this machine: the old run against sample-api, the new
# run against the gateway, then the comparison. Exits with the client's exit status.
#
# It needs a deployment whose request capture is on (SAMPLE_API_CAPTURE_ENABLED=true): the comparison
# reads what sample-api captured, with the token deploy.sh kept.
#
# The services are published on their container instance: sample-api on port 8080, the gateway on 8081.
# The gateway reaches sample-api under the name host.docker.internal, which it also sends as Host, and
# sample-api's echo of the request headers shows that Host. So the old run calls sample-api by the same
# name. The client container gets the name as an alias for the instance's address, or on the emulator,
# where the client runs inside the emulator's Docker engine, for that engine's host.
source "$(dirname "$0")/lib.sh"

if [[ ! -s "${CAPTURE_TOKEN_FILE}" ]]; then
    echo "No capture token from a deployment: the stack ${STACK_NAME} was deployed with the request capture off." >&2
    echo "Deploy with it on first: task deploy SAMPLE_API_CAPTURE_ENABLED=true" >&2
    exit 2
fi
export CAPTURE_TOKEN
RUN_ID="${RUN_ID:-local-$(date -u +%Y%m%dT%H%M%SZ)}"
export RUN_ID

API_NAME=host.docker.internal
export SAMPLE_API_URL="http://${API_NAME}:8080"

log "building the client image"
"${CONTAINER_CLI}" build --quiet -t "${CLIENT_IMAGE}" "${ROOT}/client" >/dev/null

if [[ "${TARGET}" == local ]]; then
    # Floci runs the tasks as containers of the emulator's Docker engine, with their ports published on
    # that engine's host. The client is loaded into the engine and given the host as the name's address.
    "${CONTAINER_CLI}" save "${CLIENT_IMAGE}" | emulator_docker load >/dev/null
    export GATEWAY_URL="http://${API_NAME}:8081"

    log "starting the client in the emulator (run id ${RUN_ID})"
    echo "old: ${SAMPLE_API_URL}   new: ${GATEWAY_URL}"
    # The Docker client runs inside the emulator's container, so each value is passed explicitly.
    status=0
    emulator_docker run --rm --add-host "${API_NAME}:host-gateway" \
        -e "SAMPLE_API_URL=${SAMPLE_API_URL}" -e "GATEWAY_URL=${GATEWAY_URL}" -e "CAPTURE_TOKEN=${CAPTURE_TOKEN}" \
        -e "RUN_ID=${RUN_ID}" -e RESULTS_DIR=/tmp/results "${CLIENT_IMAGE}" || status=$?
else
    # The public address of the container instance on which a service's task runs.
    instance_address() {
        local task_arn instance_id
        task_arn="$(aws ecs list-tasks --cluster "${STACK_NAME}" --service-name "$1" --desired-status RUNNING \
            --query 'taskArns[0]' --output text)"
        if [[ -z "${task_arn}" || "${task_arn}" == None ]]; then return 1; fi
        instance_id="$(aws ecs describe-tasks --cluster "${STACK_NAME}" --tasks "${task_arn}" \
            --query 'tasks[0].containerInstanceArn' --output text)"
        aws ecs describe-container-instances --cluster "${STACK_NAME}" --container-instances "${instance_id}" \
            --query 'containerInstances[0].ec2InstanceId' --output text \
            | xargs aws ec2 describe-instances --instance-ids \
            --query 'Reservations[0].Instances[0].PublicIpAddress' --output text
    }
    address=""
    for _ in $(seq 1 12); do  # a new instance gets its address a few seconds after it starts
        address="$(instance_address gateway || true)"
        [[ -n "${address}" && "${address}" != None ]] && break
        sleep 5
    done
    if [[ -z "${address}" || "${address}" == None ]]; then
        echo "No container instance of ${STACK_NAME} has a public address yet." >&2
        exit 2
    fi
    export GATEWAY_URL="http://${API_NAME}:8081"

    log "starting the client on this machine against ${address} (run id ${RUN_ID})"
    echo "old: ${SAMPLE_API_URL}   new: ${GATEWAY_URL}   (both on ${address})"
    status=0
    "${CONTAINER_CLI}" run --rm \
        -e SAMPLE_API_URL -e GATEWAY_URL -e CAPTURE_TOKEN -e RUN_ID -e RESULTS_DIR=/tmp/results \
        --add-host "${API_NAME}:${address}" "${CLIENT_IMAGE}" || status=$?
fi
echo "${RUN_ID}" > "${ROOT}/.last-client-run"
log "client exit code ${status}; run id ${RUN_ID}"
exit "${status}"
