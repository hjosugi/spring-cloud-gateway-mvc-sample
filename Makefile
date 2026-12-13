# Settings come from .env (see .env.example). TARGET=local uses the Floci emulator, TARGET=aws your account.
#
# The wiretap and sample-api's request capture write what was sent without masking, so they are off unless
# set to true. The old/new comparison needs both:
#
#   make deploy client verify GATEWAY_WIRETAP_ENABLED=true SAMPLE_API_CAPTURE_ENABLED=true
#
# A value given on the make command line wins over the one in .env.
SHELL := bash
.DEFAULT_GOAL := help

.PHONY: help format test build compare compose-down emulator-up emulator-down emulator-status deploy client verify destroy all-local

help: ## List the targets
	@grep -hE '^[a-z-]+:.*## ' $(MAKEFILE_LIST) | awk -F':.*## ' '{printf "  %-16s %s\n", $$1, $$2}'

test: ## Unit and integration tests (byte-level old/new comparison, masking, wiretap)
	./mvnw -B verify

build: ## Build the application images locally
	podman-compose --profile client build

compare: ## Local old/new comparison with JMeter, without AWS
	podman-compose up -d --build --wait sample-api gateway
	podman-compose --profile client run --rm client

compose-down: ## Stop the local containers
	podman-compose --profile client down

emulator-up: ## Start the local AWS emulator (Floci)
	infra/scripts/emulator.sh up

emulator-down: ## Remove the local AWS emulator and its data
	infra/scripts/emulator.sh down

emulator-status: ## Show the emulator and the task containers it runs
	infra/scripts/emulator.sh status

deploy: ## Build, push and deploy to TARGET (local emulator or AWS)
	infra/scripts/deploy.sh

client: ## Run the JMeter client once as an ECS task and report the comparison (needs the request capture on)
	infra/scripts/run-client.sh

verify: ## Check FireLens output: all logs in S3, errors only in CloudWatch Logs
	infra/scripts/verify-logs.sh

destroy: ## Delete the stacks from TARGET
	infra/scripts/destroy.sh

all-local: emulator-up deploy client verify ## Everything against the emulator (wiretap and capture on)
