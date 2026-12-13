#!/usr/bin/env bash
# Runs the JMeter client once as an ECS task in the cluster: the old run against sample-api, the new run
# against the gateway, then the comparison. Exits with the client's exit status. The client task exists only
# while sample-api's request capture is on (SAMPLE_API_CAPTURE_ENABLED=true), which the comparison reads.
source "$(dirname "$0")/lib.sh"

cluster="$(stack_output "${STACK_NAME}" ClusterName)"
task_definition="$(stack_output "${STACK_NAME}" ClientTaskDefinition)"
if [[ -z "${task_definition}" || "${task_definition}" == None ]]; then
    echo "The stack ${STACK_NAME} has no client task: the request capture is off." >&2
    echo "Deploy with it on, which creates the task: make deploy SAMPLE_API_CAPTURE_ENABLED=true" >&2
    exit 2
fi
subnets="$(stack_output "${STACK_NAME}" Subnets)"
security_group="$(stack_output "${STACK_NAME}" TaskSecurityGroup)"
capacity_provider="$(stack_output "${STACK_NAME}" CapacityProvider)"
run_id="ecs-$(date -u +%Y%m%dT%H%M%SZ)"

log "starting the client (run id ${run_id})"
task_arn="$(aws ecs run-task --cluster "${cluster}" --task-definition "${task_definition}" \
    --capacity-provider-strategy "capacityProvider=${capacity_provider},weight=1" \
    --network-configuration "awsvpcConfiguration={subnets=[${subnets}],securityGroups=[${security_group}],assignPublicIp=DISABLED}" \
    --overrides "{\"containerOverrides\":[{\"name\":\"client\",\"environment\":[{\"name\":\"RUN_ID\",\"value\":\"${run_id}\"}]}]}" \
    --query 'tasks[0].taskArn' --output text)"
echo "${task_arn}"

log "waiting for the client to finish"
aws ecs wait tasks-stopped --cluster "${cluster}" --tasks "${task_arn}"
read -r exit_code reason <<<"$(aws ecs describe-tasks --cluster "${cluster}" --tasks "${task_arn}" \
    --query "tasks[0].[containers[?name=='client'].exitCode | [0], stoppedReason]" --output text)"
echo "${run_id}" > "${ROOT}/.last-client-run"
log "client exit code ${exit_code} (${reason}); run id ${run_id}"
[[ "${exit_code}" == 0 ]]
