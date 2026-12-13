#!/usr/bin/env bash
# Deletes both stacks. The log bucket is emptied first; CloudFormation cannot delete a bucket with objects.
source "$(dirname "$0")/lib.sh"

if aws cloudformation describe-stacks --stack-name "${STACK_NAME}" >/dev/null 2>&1; then
    bucket="$(stack_output "${STACK_NAME}" LogBucket)"
    if [[ -n "${bucket}" && "${bucket}" != None ]]; then
        log "emptying s3://${bucket}"
        aws s3 rm --recursive --quiet "s3://${bucket}" || true
    fi
    log "deleting ${STACK_NAME}"
    aws cloudformation delete-stack --stack-name "${STACK_NAME}"
    aws cloudformation wait stack-delete-complete --stack-name "${STACK_NAME}"
fi
log "deleting ${ECR_STACK_NAME}"
aws cloudformation delete-stack --stack-name "${ECR_STACK_NAME}"
aws cloudformation wait stack-delete-complete --stack-name "${ECR_STACK_NAME}"
