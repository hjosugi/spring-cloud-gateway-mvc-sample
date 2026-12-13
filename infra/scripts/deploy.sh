#!/usr/bin/env bash
# Builds the three images, pushes them to ECR and deploys the stacks, to the emulator or to AWS.
# The comparison client is not deployed: it runs from this machine (run-client.sh).
source "$(dirname "$0")/lib.sh"
cd "${ROOT}"

TAG="${IMAGE_TAG:-$(git rev-parse --short HEAD 2>/dev/null || echo dev)-$(date -u +%Y%m%d%H%M%S)}"

log "target: ${TARGET}, region ${AWS_REGION}, stack ${STACK_NAME}, image tag ${TAG}"
aws sts get-caller-identity --query Arn --output text >/dev/null

log "image repositories"
aws cloudformation deploy --stack-name "${ECR_STACK_NAME}" \
    --template-file infra/cloudformation/ecr.yaml \
    --parameter-overrides "ProjectName=${STACK_NAME}" --no-fail-on-empty-changeset

declare -A REPOSITORY=(
    [sample-api]="$(stack_output "${ECR_STACK_NAME}" SampleApiRepositoryUri)"
    [gateway]="$(stack_output "${ECR_STACK_NAME}" GatewayRepositoryUri)"
    [log-router]="$(stack_output "${ECR_STACK_NAME}" LogRouterRepositoryUri)"
)
REGISTRY="${REPOSITORY[gateway]%%/*}"

log "building images, wiretap ${GATEWAY_WIRETAP_ENABLED}, request capture ${SAMPLE_API_CAPTURE_ENABLED}"
build() { "${CONTAINER_CLI}" build --quiet --format docker "$@" >/dev/null; }
build --build-arg MODULE=sample-api -t "${REPOSITORY[sample-api]}:${TAG}" .
build --build-arg MODULE=gateway -t "${REPOSITORY[gateway]}:${TAG}" .
build -t "${REPOSITORY[log-router]}:${TAG}" infra/log-router

log "pushing to ${REGISTRY}"
push_flags=()
if [[ "${TARGET}" == local ]]; then
    push_flags+=(--tls-verify=false)  # the emulator's registry speaks plain HTTP on loopback
fi
aws ecr get-login-password | "${CONTAINER_CLI}" login --username AWS --password-stdin "${push_flags[@]}" "${REGISTRY}" >/dev/null
for name in sample-api gateway log-router; do
    "${CONTAINER_CLI}" push --quiet "${push_flags[@]}" "${REPOSITORY[${name}]}:${TAG}"
done

# The comparison reads the request capture with a token. A new one is drawn for each deployment
# that has the capture on and kept in a file that git ignores, for run-client.sh to read.
capture_token=""
rm -f "${CAPTURE_TOKEN_FILE}"
if [[ "${SAMPLE_API_CAPTURE_ENABLED}" == true ]]; then
    capture_token="$(openssl rand -hex 20)"
    (umask 077; printf '%s' "${capture_token}" > "${CAPTURE_TOKEN_FILE}")
fi

overrides=(
    "ProjectName=${STACK_NAME}"
    "SampleApiImage=${REPOSITORY[sample-api]}:${TAG}"
    "GatewayImage=${REPOSITORY[gateway]}:${TAG}"
    "LogRouterImage=${REPOSITORY[log-router]}:${TAG}"
    "InstanceType=${INSTANCE_TYPE:-t3.small}"
    "InstanceCount=${INSTANCE_COUNT:-1}"
    "InboundCidr=${INBOUND_CIDR:-0.0.0.0/0}"
    "VpcCidr=${VPC_CIDR:-10.42.0.0/16}"
    "EcsAmiId=${ECS_AMI_SSM_PARAMETER:-/aws/service/ecs/optimized-ami/amazon-linux-2023/recommended/image_id}"
    "GatewayMaskKeys=${GATEWAY_MASK_KEYS:-password}"
    "GatewayWiretapEnabled=${GATEWAY_WIRETAP_ENABLED}"
    "SampleApiCaptureEnabled=${SAMPLE_API_CAPTURE_ENABLED}"
    "SampleApiCaptureToken=${capture_token}"
)
if [[ "${TARGET}" == local ]]; then
    # The log routers reach the emulator by its name on the emulator's Docker network, over plain HTTP.
    overrides+=(
        "LogS3Endpoint=http://floci:4566"
        "LogCloudWatchEndpoint=http://floci:4566"
        "LogTls=Off"
    )
fi

log "deploying ${STACK_NAME}"
aws cloudformation deploy --stack-name "${STACK_NAME}" \
    --template-file infra/cloudformation/stack.yaml \
    --capabilities CAPABILITY_IAM \
    --parameter-overrides "${overrides[@]}" --no-fail-on-empty-changeset

cluster="$(stack_output "${STACK_NAME}" ClusterName)"
log "waiting for the services to settle"
aws ecs wait services-stable --cluster "${cluster}" --services sample-api gateway
aws ecs describe-services --cluster "${cluster}" --services sample-api gateway \
    --query 'services[].[serviceName,status,runningCount,desiredCount,taskDefinition]' --output table
