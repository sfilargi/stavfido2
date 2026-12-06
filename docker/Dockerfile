# SPDX-License-Identifier: GPL-3.0-only
# Android toolchain for stavfido2 (docker/README.md): JDK 21 + Android SDK command-line tools.
# build-tools 36.0.0 = the version AGP 9.5.3 asks for (it auto-installed it on the first build, 2026-12-05).
# SDK package versions from https://dl.google.com/android/repository/repository2-3.xml (fetched 2026-12-05).
# Base image pinned by digest (docker image inspect, 2026-12-05).
FROM debian:trixie-slim@sha256:8aa5a7bf5a1955bddbe7d74fcdd0b91ab30e74362a8b73af672b0481b35b44a0

ARG UID=1000
ARG GID=1000
# cmdline-tools 24.0 = commandlinetools-linux-17093898_latest.zip, sha1 from repository2-3.xml
ARG CMDLINE_ZIP=commandlinetools-linux-17093898_latest.zip
ARG CMDLINE_SHA1=004febf4fc1c08a429c3a8bb9811ce5b48c69652

ENV ANDROID_HOME=/opt/android-sdk \
    GRADLE_USER_HOME=/gradle
ENV PATH=$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/platform-tools:$PATH

RUN set -eux; \
    apt-get update; \
    DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends \
        openjdk-21-jdk-headless curl unzip ca-certificates git python3; \
    rm -rf /var/lib/apt/lists/*; \
    groupadd -o -g "${GID}" dev; \
    useradd -o -m -u "${UID}" -g "${GID}" dev; \
    mkdir -p /work "$ANDROID_HOME/cmdline-tools" /gradle; \
    curl -fsSL -o /tmp/cmdline.zip "https://dl.google.com/android/repository/${CMDLINE_ZIP}"; \
    echo "${CMDLINE_SHA1}  /tmp/cmdline.zip" | sha1sum -c -; \
    unzip -q /tmp/cmdline.zip -d /tmp/cl; mv /tmp/cl/cmdline-tools "$ANDROID_HOME/cmdline-tools/latest"; \
    rm -rf /tmp/cmdline.zip /tmp/cl; \
    yes | sdkmanager --licenses >/dev/null; \
    sdkmanager --install "platforms;android-37.0" "build-tools;36.0.0" "platform-tools"; \
    chown -R dev:dev /work "$ANDROID_HOME" /gradle

USER dev
WORKDIR /work
CMD ["bash"]
