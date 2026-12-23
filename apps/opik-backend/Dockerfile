FROM maven:3.10.3-amazoncorretto-25-al2023@sha256:0c2af2466c5316da4fc2998554fbe4fc0b026f442b8fd32f00446f38fba3579d AS build

WORKDIR /opt/opik-backend

# Copy parent POM first for dependency caching. lombok.config belongs here, where the code compiles: without it
# Lombok drops copyable annotations such as @Config from generated @Inject constructors, and Guice injects an empty
# config object instead of the configured one.
COPY pom.xml spotless.xml lombok.config ./
# All that the package step below needs, so that it downloads nothing. go-offline alone misses some project
# dependencies (resolve gets them) and the annotation processor (get, with the version of the pom).
RUN mvn dependency:go-offline dependency:resolve \
        dependency:get -Dartifact="org.mapstruct:mapstruct-processor:\${org.mapstruct.version}"

# Copy source code
COPY src/main ./src/main

# Build artifact
ARG OPIK_VERSION
ENV MAVEN_OPTS="-Xmx1G -XX:MaxMetaspaceSize=265m"
# The image only needs the shaded main jar. maven.test.skip drops test
# compilation (nothing consumes a test-jar), and source/javadoc skip drops
# artifacts the runtime image never uses — trimming the package stage without
# changing what ships. (-T is a no-op here: single-module build, no reactor.)
# sed sets the version, because the versions plugin is not in the dependency layer and would be downloaded each time.
# The jar name has the version, and entrypoint.sh runs it by that name, so grep stops the build if it was not set.
RUN sed -i "s|<version>1.0-SNAPSHOT</version>|<version>${OPIK_VERSION}</version>|" pom.xml && \
    grep -q "^    <version>${OPIK_VERSION}</version>" pom.xml && \
    mvn clean package -Dmaven.test.skip=true -Dmaven.source.skip=true -Dmaven.javadoc.skip=true -Dspotless.skip=true

###############################
# Plain AL2023 pinned to a dated release, not the amazoncorretto image: AL2023 locks yum to the base image's
# release, so OS fixes only arrive with a newer one. Renovate moves the date forward weekly, and each date has
# a fixed package set.
FROM public.ecr.aws/amazonlinux/amazonlinux:2023.12.20261217.0@sha256:fac8d9a44a3e7aa9bdff0457e32af541b2b317fe9673bf6cca3f0fc61f4670db

# Same as the amazoncorretto:25-al2023 image, whose four Corretto packages are installed below.
ENV LANG=C.UTF-8 \
    JAVA_HOME=/usr/lib/jvm/java-25-amazon-corretto

# Add metadata labels
LABEL org.opencontainers.image.title="Opik Backend"
LABEL org.opencontainers.image.description="Opik Backend Service"
LABEL org.opencontainers.image.vendor="Comet ML"

# Install dependencies, download and verify AWS RDS certificate bundle
# SHA256 checksum must match the official AWS RDS global bundle
# Update this checksum when AWS updates the bundle: https://truststore.pki.rds.amazonaws.com/global/global-bundle.pem
ARG RDS_CERT_SHA256=90a6f1a7978a1b1b096dca6c57511ca48d3b8cf052f8e704baf358f34ea2f21b
# Not a secret: `changeit` is the stock JDK truststore password, and this truststore holds only
# public AWS RDS CA certificates. Flagged because the variable name matches hadolint's heuristic.
# hadolint ignore=DL3064
ARG STORE_PASSWORD=changeit
COPY install_rds_cert.sh /tmp/install_rds_cert.sh
# perl is intentionally not installed: it pulls in perl-Archive-Tar, which is
# affected by CVE-2026-9538 (ALAS2023-2026-1805) and has no patched AL2023 RPM.
# install_rds_cert.sh uses sed/openssl instead of perl to extract the cert CN.
# pipefail so the `sha256sum -c` failing inside the piped RUN below aborts the build.
SHELL ["/bin/bash", "-o", "pipefail", "-c"]
# DL3033: AL2023 core packages track a rolling security channel; pinning exact
# RPM versions here would rot as AWS updates the base image's repos.
# hadolint ignore=DL3033
RUN yum install -y --allowerasing java-25-amazon-corretto-headless java-25-amazon-corretto \
        java-25-amazon-corretto-devel java-25-amazon-corretto-jmods \
        shadow ca-certificates openssl dos2unix curl && \
    yum clean all && \
    rm -rf /var/cache/yum && \
    mkdir -p /tmp/certs && \
    curl -fsSL -o /tmp/certs/global-bundle.pem https://truststore.pki.rds.amazonaws.com/global/global-bundle.pem && \
    echo "${RDS_CERT_SHA256}  /tmp/certs/global-bundle.pem" | sha256sum -c - && \
    dos2unix /tmp/install_rds_cert.sh && \
    chmod 700 /tmp/install_rds_cert.sh && \
    /tmp/install_rds_cert.sh /tmp/certs/global-bundle.pem $STORE_PASSWORD && \
    rm -f /tmp/install_rds_cert.sh /tmp/certs/global-bundle.pem && \
    rmdir /tmp/certs

# Set up application directory
WORKDIR /opt/opik

# Copy application files
COPY --chown=1001:1001 config.yml lombok.config entrypoint.sh run_db_migrations.sh rebaseline_db_changelog.sh provision_agent_insights_readonly_user.sh opik-otel-views.yaml ./
COPY --chown=1001:1001 redoc/ redoc/

# Prepare shell scripts
RUN dos2unix ./*.sh && chmod +x ./*.sh

# Copy built artifacts from build stage
COPY --from=build --chown=1001:1001 /opt/opik-backend/target/openapi.yaml redoc/
COPY --from=build --chown=1001:1001 /opt/opik-backend/target/*.jar ./

# Set environment variables
ARG OPIK_VERSION
ENV OPIK_VERSION=${OPIK_VERSION}

# Expose ports
EXPOSE 8080
EXPOSE 3003

# Set /tmp permissions with sticky bit (more secure than 777)
RUN chmod 1777 /tmp

# Switch to non-root user
USER 1001:1001

CMD ["./entrypoint.sh"]