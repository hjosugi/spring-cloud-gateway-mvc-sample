#!/usr/bin/env bash
# Builds the comparison client and runs it once from this machine: the old run against sample-api, the new
# run against the gateway, then the comparison. Exits with the client's exit status.
#
# It needs a deployment whose request capture is on (SAMPLE_API_CAPTURE_ENABLED=true): the comparison
# reads what sample-api captured, with the token deploy.sh kept. On AWS the client reaches both services
# on the public addresses of their tasks. On the emulator it runs as a container inside the emulated VPC,
# where it is given the name of sample-api as an alias for the address of its task.
source "$(dirname "$0")/lib.sh"

if [[ ! -s "${CAPTURE_TOKEN_FILE}" ]]; then
    echo "No capture token from a deployment: the stack ${STACK_NAME} was deployed with the request capture off." >&2
    echo "Deploy with it on first: task deploy SAMPLE_API_CAPTURE_ENABLED=true" >&2
    exit 2
fi
CAPTURE_TOKEN="$(cat "${CAPTURE_TOKEN_FILE}")"
export CAPTURE_TOKEN
RUN_ID="${RUN_ID:-local-$(date -u +%Y%m%dT%H%M%SZ)}"
export RUN_ID

# The gateway sets Host to the name it uses for sample-api, and sample-api's echo of the request headers
# shows it. So the old run calls sample-api by that same name, which is made to resolve to the task's
# address inside the client container. Both runs then look the same to sample-api.
API_NAME="sample-api.$(stack_parameter "${STACK_NAME}" ServiceNamespace)"
export SAMPLE_API_URL="http://${API_NAME}:8080"

if [[ "${TARGET}" == local ]]; then
    # The tasks of this stack are containers on the emulated VPC's network, addressed by their private
    # addresses there. The client is loaded into the emulator's Docker engine and started on that network.
    vpc_id="$(aws cloudformation describe-stack-resources --stack-name "${STACK_NAME}" \
        --logical-resource-id Vpc --query 'StackResources[0].PhysicalResourceId' --output text)"
    network="$(emulator_docker network ls --format '{{.Name}}' | grep -i -- "${vpc_id}")"
    if [[ -z "${network}" ]]; then
        echo "The emulated VPC ${vpc_id} of ${STACK_NAME} has no Docker network yet; is the emulator up?" >&2
        exit 2
    fi
    addresses="$(emulator_docker network inspect "${network}" \
        --format '{{range $id, $c := .Containers}}{{$c.Name}} {{$c.IPv4Address}}{{println}}{{end}}')"
    address_of() { sed -n "s/^.*-${1} \([0-9.]*\)\/[0-9]*$/\1/p" <<<"${addresses}" | head -n 1; }
    API_ADDRESS="$(address_of sample-api)"; GATEWAY_ADDRESS="$(address_of gateway)"
    if [[ -z "${API_ADDRESS}" || -z "${GATEWAY_ADDRESS}" ]]; then
        echo "The sample-api or gateway task of ${STACK_NAME} is not running in the emulator." >&2
        exit 2
    fi

    log "building the client image"
    "${CONTAINER_CLI}" build --quiet -t "${CLIENT_IMAGE}" "${ROOT}/client" >/dev/null
    "${CONTAINER_CLI}" save "${CLIENT_IMAGE}" | emulator_docker load >/dev/null

    log "starting the client in the emulated VPC (run id ${RUN_ID})"
    export GATEWAY_URL="http://${GATEWAY_ADDRESS}:8080"
    echo "old: ${SAMPLE_API_URL}   new: ${GATEWAY_URL}"
    # The Docker client runs inside the emulator's container, so each value is passed explicitly.
    status=0
    emulator_docker run --rm --network "${network}" \
        -e "SAMPLE_API_URL=${SAMPLE_API_URL}" -e "GATEWAY_URL=${GATEWAY_URL}" -e "CAPTURE_TOKEN=${CAPTURE_TOKEN}" \
        -e "RUN_ID=${RUN_ID}" -e RESULTS_DIR=/tmp/results --add-host "${API_NAME}:${API_ADDRESS}" \
        "${CLIENT_IMAGE}" || status=$?
else
    # The public address of the running task of a service.
    public_address() {
        local task_arn eni address
        task_arn="$(aws ecs list-tasks --cluster "${STACK_NAME}" --service-name "$1" --desired-status RUNNING \
            --query 'taskArns[0]' --output text)"
        if [[ -z "${task_arn}" || "${task_arn}" == None ]]; then return 1; fi
        eni="$(aws ecs describe-tasks --cluster "${STACK_NAME}" --tasks "${task_arn}" \
            --query 'tasks[0].attachments[0].details[?name==`networkInterfaceId`].value | [0]' --output text)"
        address="$(aws ec2 describe-network-interfaces --network-interface-ids "${eni}" \
            --query 'NetworkInterfaces[0].Association.PublicIp' --output text)"
        [[ -n "${address}" && "${address}" != None ]] && echo "${address}"
    }
    for service in sample-api gateway; do
        address=""
        for _ in $(seq 1 12); do  # a fresh task gets its address a few seconds after it starts
            address="$(public_address "${service}" || true)"
            [[ -n "${address}" ]] && break
            sleep 5
        done
        if [[ -z "${address}" ]]; then
            echo "The task of ${service} in ${STACK_NAME} has no public address." >&2
            exit 2
        fi
        if [[ "${service}" == sample-api ]]; then API_ADDRESS="${address}"; else GATEWAY_ADDRESS="${address}"; fi
    done
    export GATEWAY_URL="http://${GATEWAY_ADDRESS}:8080"

    log "building the client image"
    "${CONTAINER_CLI}" build --quiet -t "${CLIENT_IMAGE}" "${ROOT}/client" >/dev/null

    log "starting the client on this machine (run id ${RUN_ID})"
    export GATEWAY_URL="http://${GATEWAY_ADDRESS}:8080"
    echo "old: ${SAMPLE_API_URL}   new: ${GATEWAY_URL}"
    status=0
    "${CONTAINER_CLI}" run --rm \
        -e SAMPLE_API_URL -e GATEWAY_URL -e CAPTURE_TOKEN -e RUN_ID -e RESULTS_DIR=/tmp/results \
        --add-host "${API_NAME}:${API_ADDRESS}" "${CLIENT_IMAGE}" || status=$?
        "${CLIENT_IMAGE}" || status=$?
fi
echo "${RUN_ID}" > "${ROOT}/.last-client-run"
log "client exit code ${status}; run id ${RUN_ID}"
exit "${status}"
