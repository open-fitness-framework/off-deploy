# syntax=docker/dockerfile:1
# The off-deploy release image: the CLI's runnable JAR (with the token server), the Docker CLI and the
# Compose plugin, restic and the PostgreSQL client (PROJ-10). Default command: the token server. Every CLI command runs from this image.
# Base images are pinned by digest; Docker CLI, Compose, restic and the PostgreSQL client by version and
# SHA-256. Dependabot updates the base images; the tools are updated by hand (docs/operations.md,
# section 8). Only linux/amd64 is built (.factory/delivery.json).

# Build stage: Maven on the build platform; tests and quality gates run in CI, not here.
FROM --platform=$BUILDPLATFORM eclipse-temurin:21-jdk-noble@sha256:94b1944cddd1829ecf6adec6f7b0dd9eb8727320d91309cf053ee9429baf5630 AS build
SHELL ["/bin/bash", "-o", "pipefail", "-c"]
WORKDIR /src
COPY .mvn/ .mvn/
COPY mvnw pom.xml .java-version LICENSE ./
COPY off-deploy-token/ off-deploy-token/
COPY off-deploy-cli/ off-deploy-cli/
COPY scripts/ scripts/
COPY off-deploy-e2e/pom.xml off-deploy-e2e/pom.xml
# The wrapper downloads Maven with a single wget call. .mvn/wgetrc makes wget retry (Maven Central
# rate-limits busy CI addresses with HTTP 429); on top of that the download alone (mvnw --version) is
# tried up to three times, and MVNW_VERBOSE shows wget's own error instead of only "Failed to fetch".
RUN --mount=type=cache,target=/root/.m2 \
    for attempt in 1 2 3; do \
      MVNW_VERBOSE=true WGETRC=/src/.mvn/wgetrc ./mvnw -B --version && break; \
      if [ "$attempt" -eq 3 ]; then exit 1; fi; \
      echo "Maven download failed (attempt ${attempt} of 3), retrying in 60 s" >&2; sleep 60; \
    done \
    && ./mvnw -B -q -DskipTests -pl off-deploy-cli -am package \
    && cp off-deploy-cli/target/off-deploy-cli-*-all.jar /off-deploy.jar

# Docker CLI and Compose plugin for linux/amd64, checked against fixed checksums.
ARG DOCKER_VERSION=29.10.2
ARG DOCKER_SHA256=6813af07af22b513006ef8c5a06ce9de8e19342274fdd300999ebd11ef5501d9
ARG COMPOSE_VERSION=5.8.1
ARG COMPOSE_SHA256=cf2713394ca63900da5d00e0be12045634cea93a504e1ab2f2ae24eed7f2d359
RUN curl -fsSL --retry 5 -o /tmp/docker.tgz "https://download.docker.com/linux/static/stable/x86_64/docker-${DOCKER_VERSION}.tgz" \
    && echo "${DOCKER_SHA256}  /tmp/docker.tgz" | sha256sum -c - \
    && tar -xzf /tmp/docker.tgz -C /tmp docker/docker \
    && install -D -m 0755 /tmp/docker/docker /out/usr/local/bin/docker \
    && curl -fsSL --retry 5 -o /tmp/docker-compose "https://github.com/docker/compose/releases/download/v${COMPOSE_VERSION}/docker-compose-linux-x86_64" \
    && echo "${COMPOSE_SHA256}  /tmp/docker-compose" | sha256sum -c - \
    && install -D -m 0755 /tmp/docker-compose /out/usr/local/lib/docker/cli-plugins/docker-compose \
    && rm -rf /tmp/docker.tgz /tmp/docker /tmp/docker-compose

# restic, and pg_dump and pg_restore with their libpq from the PostgreSQL project's packages for this
# Ubuntu release (its archive keeps every version). The client's major version is that of the bundle's
# PostgreSQL (compose.yml): pg_dump refuses a newer server.
ARG RESTIC_VERSION=0.20.0
ARG RESTIC_SHA256=0ccd9fa7885074a24603b051e01bf9bd8b5e45d6a1791e9d9887e9e9372107f7
ARG POSTGRES_CLIENT_VERSION=19.0-2.pgdg24.04+1
ARG POSTGRES_CLIENT_SHA256=92cb001d8fe485449a02e8646a13a561a632104e5bacf0cbb70c0bff9013e04e
ARG LIBPQ_SHA256=d1fce6ced54ff6ced4f8f4ef04d2f5519007a26286731571cfc195406301f31f
RUN apt-get update && apt-get install -y --no-install-recommends bzip2 && rm -rf /var/lib/apt/lists/* \
    && curl -fsSL --retry 5 -o /tmp/restic.bz2 "https://github.com/restic/restic/releases/download/v${RESTIC_VERSION}/restic_${RESTIC_VERSION}_linux_amd64.bz2" \
    && echo "${RESTIC_SHA256}  /tmp/restic.bz2" | sha256sum -c - \
    && bunzip2 /tmp/restic.bz2 \
    && install -D -m 0755 /tmp/restic /out/usr/local/bin/restic \
    && pool=https://apt-archive.postgresql.org/pub/repos/apt/pool/main/p/postgresql-19 \
    && curl -fsSL --retry 5 -o /tmp/client.deb "${pool}/postgresql-client-19_${POSTGRES_CLIENT_VERSION}_amd64.deb" \
    && echo "${POSTGRES_CLIENT_SHA256}  /tmp/client.deb" | sha256sum -c - \
    && curl -fsSL --retry 5 -o /tmp/libpq.deb "${pool}/libpq5_${POSTGRES_CLIENT_VERSION}_amd64.deb" \
    && echo "${LIBPQ_SHA256}  /tmp/libpq.deb" | sha256sum -c - \
    && dpkg -x /tmp/client.deb /tmp/pg && dpkg -x /tmp/libpq.deb /tmp/pg \
    && install -m 0755 /tmp/pg/usr/lib/postgresql/19/bin/pg_dump /tmp/pg/usr/lib/postgresql/19/bin/pg_restore /out/usr/local/bin/ \
    && install -d /out/usr/local/lib && cp -P /tmp/pg/usr/lib/x86_64-linux-gnu/libpq.so.5* /out/usr/local/lib/ \
    && rm -rf /tmp/restic /tmp/client.deb /tmp/libpq.deb /tmp/pg

# Runtime stage
FROM eclipse-temurin:21-jre-noble@sha256:24993b031606539deb2743c4623a63285995177fcabbf8f99378a241dddab5f7
ARG GIT_COMMIT=unknown
ARG APP_VERSION=0.0.0
LABEL org.opencontainers.image.title="off-deploy" \
      org.opencontainers.image.description="Runs the OFF reference implementation (OFE, OFC, OVA) as one Docker Compose stack" \
      org.opencontainers.image.licenses="Apache-2.0" \
      org.opencontainers.image.revision="${GIT_COMMIT}" \
      org.opencontainers.image.version="${APP_VERSION}"
ENV GIT_COMMIT=${GIT_COMMIT} \
    APP_VERSION=${APP_VERSION}

# Non-root user off-deploy (10001). /deployment is where an operator's deployment folder is mounted;
# secrets/ inside it is private to that user.
RUN groupadd --system --gid 10001 off-deploy \
    && useradd --system --uid 10001 --gid 10001 --home-dir /deployment --no-create-home \
       --shell /usr/sbin/nologin off-deploy \
    && mkdir -p /deployment/secrets \
    && chown -R 10001:10001 /deployment \
    && chmod 0700 /deployment/secrets

# The libraries of the PostgreSQL client, and the public CAs for a backup to an S3 store
RUN apt-get update \
    && apt-get install -y --no-install-recommends ca-certificates libgssapi-krb5-2 libldap2 liblz4-1 libssl3t64 libzstd1 zlib1g \
    && rm -rf /var/lib/apt/lists/*

COPY --from=build /out/ /
COPY --from=build /off-deploy.jar /opt/off-deploy/off-deploy.jar
# Fails the build if a program lacks a library
RUN ldconfig && restic version && pg_dump --version && pg_restore --version

USER 10001
WORKDIR /deployment
EXPOSE 8080
# -XX:TieredStopAtLevel=1: only the quick C1 compiler. Under the token server's limit of 0.5 vCPU
# (docs/operations.md) C2 compiling during a burst of requests costs more CPU time than it saves; the
# short CLI commands start faster too (PROJ-4, AC-24).
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-XX:TieredStopAtLevel=1", "-jar", "/opt/off-deploy/off-deploy.jar"]
CMD ["token", "serve"]
