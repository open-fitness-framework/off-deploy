FROM software-factory-job:latest
USER root
# off-deploy is built with Java: the factory builds and tests with JDK 21 (minimum version). CI also tests on 25.
# shellcheck checks the host wrapper scripts/off-deploy (check "wrapper").
# The job has no Docker daemon: the stack end-to-end test runs only in CI.
RUN apt-get update && apt-get install -y --no-install-recommends openjdk-21-jdk-headless shellcheck && rm -rf /var/lib/apt/lists/*
USER pwuser
