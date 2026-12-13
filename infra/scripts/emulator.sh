#!/usr/bin/env bash
# The local AWS emulator: Floci, inside a Docker engine of its own.
#
# Floci runs ECS tasks as containers. FireLens hands each application container's output to the log
# router through Docker's fluentd log driver, which Podman does not have, so Floci gets a real Docker
# engine (docker:dind) to run its containers in. On a host with Docker this works the same way.
# The emulated ECR registry speaks plain HTTP on loopback, so that engine is told to accept it.
#
#   emulator.sh up | down | status | docker <args>
source "$(dirname "$0")/lib.sh"

up() {
    if ! "${CONTAINER_CLI}" inspect "${EMULATOR_CONTAINER}" >/dev/null 2>&1; then
        log "starting the emulator's Docker engine (${DIND_IMAGE})"
        # Published on loopback only: the engine accepts unauthenticated API calls.
        "${CONTAINER_CLI}" run -d --name "${EMULATOR_CONTAINER}" --privileged \
            -p "127.0.0.1:${EMULATOR_PORT}:4566" -p "[::1]:${EMULATOR_PORT}:4566" \
            -e DOCKER_TLS_CERTDIR= \
            -v "${EMULATOR_CONTAINER}-data:/var/lib/docker" \
            "${DIND_IMAGE}" \
            --insecure-registry "${EMULATOR_ACCOUNT_ID}.dkr.ecr.${AWS_REGION}.localhost:${EMULATOR_PORT}" >/dev/null
    else
        "${CONTAINER_CLI}" start "${EMULATOR_CONTAINER}" >/dev/null
    fi
    for _ in $(seq 1 60); do
        emulator_docker info >/dev/null 2>&1 && break
        sleep 1
    done
    emulator_docker network inspect floci-net >/dev/null 2>&1 || emulator_docker network create floci-net >/dev/null

    if ! emulator_docker inspect floci >/dev/null 2>&1; then
        log "starting Floci (${FLOCI_IMAGE})"
        emulator_docker run -d --name floci --restart unless-stopped --network floci-net \
            -p 4566:4566 \
            -v /var/run/docker.sock:/var/run/docker.sock \
            -e FLOCI_HOSTNAME=floci \
            -e FLOCI_DEFAULT_REGION="${AWS_REGION}" \
            -e FLOCI_SERVICES_DOCKER_NETWORK=floci-net \
            -e FLOCI_SERVICES_ECS_DOCKER_NETWORK=floci-net \
            -e FLOCI_SERVICES_ECS_TASK_ROLE_CREDENTIALS_ENABLED=true \
            "${FLOCI_IMAGE}" >/dev/null
    else
        emulator_docker start floci >/dev/null
    fi
    for _ in $(seq 1 90); do
        if curl -fsS "http://localhost:${EMULATOR_PORT}/_floci/health" >/dev/null 2>&1; then
            log "emulator ready at http://localhost:${EMULATOR_PORT}"
            return 0
        fi
        sleep 1
    done
    echo "Floci did not become ready; see: $0 docker logs floci" >&2
    return 1
}

down() {
    log "removing the emulator and its data"
    "${CONTAINER_CLI}" rm -f "${EMULATOR_CONTAINER}" >/dev/null 2>&1 || true
    "${CONTAINER_CLI}" volume rm "${EMULATOR_CONTAINER}-data" >/dev/null 2>&1 || true
}

status() {
    "${CONTAINER_CLI}" ps --filter "name=${EMULATOR_CONTAINER}" --format '{{.Names}} {{.Status}}'
    emulator_docker ps --format '{{.Names}}\t{{.Image}}\t{{.Status}}' 2>/dev/null || true
}

case "${1:-up}" in
    up) up ;;
    down) down ;;
    status) status ;;
    docker) shift; emulator_docker "$@" ;;
    *) echo "usage: $0 up|down|status|docker <args>" >&2; exit 2 ;;
esac
