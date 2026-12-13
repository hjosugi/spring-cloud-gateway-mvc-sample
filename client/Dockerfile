# The client: Apache JMeter and the comparison script on Amazon Linux 2023 with Corretto 17.
ARG AL2023_TAG=2023.12.20261211.0
FROM public.ecr.aws/amazonlinux/amazonlinux:${AL2023_TAG}

ARG JMETER_VERSION=5.6.3
# From https://downloads.apache.org/jmeter/binaries/apache-jmeter-5.6.3.tgz.sha512
ARG JMETER_SHA512=5978a1a35edb5a7d428e270564ff49d2b1b257a65e17a759d259a9283fc17093e522fe46f474a043864aea6910683486340706d745fcdf3db1505fd71e689083

RUN dnf install -y java-17-amazon-corretto-headless python3 tar gzip shadow-utils \
    && dnf clean all \
    && curl -fsSL -o /tmp/jmeter.tgz "https://archive.apache.org/dist/jmeter/binaries/apache-jmeter-${JMETER_VERSION}.tgz" \
    && echo "${JMETER_SHA512}  /tmp/jmeter.tgz" | sha512sum -c - \
    && tar -xzf /tmp/jmeter.tgz -C /opt \
    && rm /tmp/jmeter.tgz \
    && ln -s "/opt/apache-jmeter-${JMETER_VERSION}/bin/jmeter" /usr/local/bin/jmeter \
    && useradd --system --uid 10001 --home-dir /opt/client client

COPY --chown=10001 old-vs-new.jmx jmeter.properties old.properties new.properties compare.py run.sh /opt/client/
USER 10001
WORKDIR /opt/client
ENV JVM_ARGS="-Xms256m -Xmx512m"
ENTRYPOINT ["/opt/client/run.sh"]
