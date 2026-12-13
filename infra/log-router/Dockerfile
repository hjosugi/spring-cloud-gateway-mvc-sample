# FireLens log router: AWS for Fluent Bit with this project's routing rules.
ARG FLUENT_BIT_TAG=3.5.12
FROM public.ecr.aws/aws-observability/aws-for-fluent-bit:${FLUENT_BIT_TAG}
COPY extra.conf /fluent-bit/etc/extra.conf
COPY parsers.conf /fluent-bit/etc/app-parsers.conf
