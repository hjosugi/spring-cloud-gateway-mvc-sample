# syntax=docker/dockerfile:1
# One image definition for both applications: --build-arg MODULE=sample-api or MODULE=gateway.
# Build and runtime both run on Amazon Linux 2023 with Amazon Corretto 17.

ARG AL2023_TAG=2023.12.20261211.0

FROM public.ecr.aws/amazonlinux/amazonlinux:${AL2023_TAG} AS build
RUN dnf install -y java-17-amazon-corretto-devel tar gzip findutils && dnf clean all
WORKDIR /src
COPY mvnw pom.xml ./
COPY .mvn .mvn
COPY sample-api/pom.xml sample-api/pom.xml
COPY gateway/pom.xml gateway/pom.xml
COPY sample-api/src sample-api/src
COPY gateway/src gateway/src
ARG MODULE
COPY .github/toolchains.xml /tmp/toolchains.xml
# Tests run in CI and with `task test`; the image build only packages. The build compiles with JDK 17
# through Maven Toolchains, which reads the JDK's location from ~/.m2/toolchains.xml.
RUN --mount=type=cache,target=/root/.m2 \
    mkdir -p /root/.m2 \
    && sed "s|JDK17_HOME|$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")|" \
        /tmp/toolchains.xml > /root/.m2/toolchains.xml \
    && ./mvnw -B -ntp -pl "${MODULE}" -am -DskipTests package \
    && cp "${MODULE}"/target/"${MODULE}"-*-exec.jar /app.jar

FROM public.ecr.aws/amazonlinux/amazonlinux:${AL2023_TAG}
RUN dnf install -y java-17-amazon-corretto-headless shadow-utils \
    && dnf clean all \
    && useradd --system --uid 10001 --home-dir /opt/app app
COPY --from=build /app.jar /opt/app/app.jar
USER 10001
WORKDIR /opt/app
EXPOSE 8080 8081
# curl (curl-minimal in the base image) serves the container health check.
HEALTHCHECK --interval=10s --timeout=3s --start-period=60s --retries=3 \
    CMD curl -fsS http://localhost:8081/actuator/health/readiness || exit 1
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-XX:+ExitOnOutOfMemoryError", "-jar", "/opt/app/app.jar"]
