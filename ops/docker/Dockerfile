# Agents Master production image (R5).
#
# Build context is the REPOSITORY ROOT and the ignore rules live in the root .dockerignore:
#
#   docker build -f ops/docker/Dockerfile -t agentscommander:local .
#
# Pinning. Every base image default below is a MUTABLE tag on purpose. The reproducible
# `tag@sha256:...` references belong in ops/docker/images.lock.json, which only the release
# pipeline can fill: a digest typed into this file by hand would be a guess, and a guessed digest
# fails the build instead of proving provenance. Once the lock file is resolved, pass each locked
# reference as the matching build argument, e.g.
#
#   docker build -f ops/docker/Dockerfile \
#     --build-arg BASE_RUNTIME="$(jq -r '.images[]|select(.arg=="BASE_RUNTIME")|.reference' ops/docker/images.lock.json)" \
#     --build-arg BASE_MAVEN="$(jq -r '.images[]|select(.arg=="BASE_MAVEN")|.reference' ops/docker/images.lock.json)" \
#     --build-arg BASE_NODE="$(jq -r '.images[]|select(.arg=="BASE_NODE")|.reference' ops/docker/images.lock.json)" \
#     -t agentscommander:local .
#
# A build without those arguments still works, and the resulting image ID is what gets recorded --
# the difference is visible in the build command, never silently assumed.
#
# Layer contract: no credentials, no .git, no envInfo/, no .local/, no docs/superpowers/, no stale
# target/ or node_modules/. The .dockerignore files enforce it; this Dockerfile never copies the
# whole context.

ARG BASE_RUNTIME=eclipse-temurin:21-jre-noble
ARG BASE_MAVEN=maven:3.9-eclipse-temurin-21
ARG BASE_NODE=node:24.14.0-bookworm-slim

# ---------------------------------------------------------------------------------------------
# Frontend: the gateway's static root (frontend/dist). pnpm comes from corepack, pinned by
# frontend/package.json's packageManager field and installed with the committed lockfile only.
# ---------------------------------------------------------------------------------------------
FROM ${BASE_NODE} AS frontend
ARG PNPM_VERSION=12.10.1
ENV CI=true \
    COREPACK_ENABLE_DOWNLOAD_PROMPT=0 \
    NPM_CONFIG_AUDIT=false \
    NPM_CONFIG_FUND=false
WORKDIR /build
COPY frontend/ /build/frontend/
COPY contracts/ /build/contracts/
# corepack is bundled with node 24 but is on its way out of node; global npm install is the fallback so
# the frontend stage does not depend on a deprecation schedule. Only npm is copied to the runtime image
# below, so this stage may install whatever tooling it needs.
RUN if command -v corepack >/dev/null 2>&1; then \
        corepack enable && corepack prepare "pnpm@${PNPM_VERSION}" --activate; \
    else \
        npm install --global --no-audit --no-fund "pnpm@${PNPM_VERSION}"; \
    fi \
    && pnpm --version
RUN pnpm --dir /build/frontend install --frozen-lockfile
RUN pnpm --dir /build/frontend build

# ---------------------------------------------------------------------------------------------
# Backend: the executable jar. The image's own mvn is preferred, because the wrapper would download
# a Maven distribution; the wrapper is the fallback when the image ships an older Maven than the
# enforcer floor in the root pom ([3.9.16,4)).
# ---------------------------------------------------------------------------------------------
FROM ${BASE_MAVEN} AS backend
ARG MAVEN_MIN_VERSION=3.9.16
WORKDIR /build
COPY pom.xml mvnw /build/
COPY .mvn/ /build/.mvn/
COPY backend/ /build/backend/
RUN chmod 0755 /build/mvnw
# Optional command-scoped Maven proxy/settings. BuildKit mounts this only for the build step;
# it is not copied into a layer. Omit --secret to keep Maven's ordinary defaults.
RUN --mount=type=secret,id=maven_settings,target=/root/.m2/settings.xml \
    set -eu; \
    image_maven="$(mvn -v 2>/dev/null | sed -n '1s/.*Apache Maven \([0-9][0-9.]*\).*/\1/p')"; \
    if [ -n "$image_maven" ] \
        && [ "$(printf '%s\n%s\n' "$MAVEN_MIN_VERSION" "$image_maven" | sort -V | head -n 1)" = "$MAVEN_MIN_VERSION" ]; then \
        cli=mvn; \
    else \
        cli=./mvnw; \
    fi; \
    echo "backend build uses $cli (image maven: ${image_maven:-absent}, floor $MAVEN_MIN_VERSION)"; \
    "$cli" --batch-mode -pl backend/web -am -DskipTests package

# ---------------------------------------------------------------------------------------------
# Agent CLIs: installed against the same node that will run them, in a stage that may keep npm.
# npm itself is *not* carried into the runtime image. The product never calls it -- install_cli.py
# verifies and installs the pinned tarballs here, and the CLIs are started through node -- so
# shipping npm would only add its bundled dependency tree to every host (1 CRITICAL and 13 HIGH
# findings on the 2026-10-28 scan, none of them executable by this product).
# ops/docker/test_image_layers.py fails the build if that tree comes back.
# ---------------------------------------------------------------------------------------------
FROM ${BASE_NODE} AS cli
ARG DEBIAN_FRONTEND=noninteractive
# curl is what install_cli.py downloads with, python3 runs it: both used to come from the runtime
# stage, which this stage replaces. Nothing else from that list is needed here.
RUN apt-get update \
    && apt-get install -y --no-install-recommends ca-certificates curl python3 \
    && rm -rf /var/lib/apt/lists/*
WORKDIR /tmp/cli
# The pinned agent CLIs (Codex, CodeBuddy, DeepSeek Harness), from the pinned npm tarballs only
# (sha256 + npm integrity verified before install, no lifecycle scripts). pins.json is the same
# verified list the CLI compatibility probe uses, so the image cannot drift from it. The DSH entry
# also declares its dependency closure: the top tarball's hash proves one file, not the 600 packages
# npm resolves from it, and install_cli.py refuses a resolved tree that does not match.
COPY ops/docker/probe/cli_compat/pins.json /tmp/cli/pins.json
COPY ops/docker/install/install_cli.py /tmp/cli/install_cli.py
RUN python3 /tmp/cli/install_cli.py --pins /tmp/cli/pins.json --prefix /opt/cli \
    && rm -rf /tmp/cli

# ---------------------------------------------------------------------------------------------
# Runtime: JRE 21 (no JDK), git and python3 for the product, node for the pinned agent CLIs.
# The entrypoint is python3 and execv's the JVM, so the JVM is PID 1 -- no init shim, no supervisor
# process and no restart loop inside the container.
# ---------------------------------------------------------------------------------------------
FROM ${BASE_RUNTIME} AS runtime
ARG DEBIAN_FRONTEND=noninteractive

ENV PYTHONUNBUFFERED=1 \
    PYTHONDONTWRITEBYTECODE=1 \
    LANG=C.UTF-8

RUN apt-get update \
    && apt-get install -y --no-install-recommends \
        ca-certificates \
        curl \
        git \
        python3 \
        libstdc++6 \
        zlib1g \
    && rm -rf /var/lib/apt/lists/*

# node, copied out of the verified node image: the Debian/Ubuntu packaged node is far too old for
# the CLI packages. Only the binary is taken -- not npm's tree (see the cli stage above), not
# corepack, not pnpm, not the frontend stage's install cache.
COPY --from=frontend /usr/local/bin/node /usr/local/bin/node
RUN node --version

# The agent CLIs, installed in the cli stage above and copied as one tree. Nothing here
# resolves a package: the bytes are the ones install_cli.py verified.
COPY --from=cli /opt/cli /opt/cli

# Application payload.
COPY --from=backend /build/backend/web/target/web-0.1.0-exec.jar /opt/agentsmaster/app/app.jar
COPY --from=frontend /build/frontend/dist/ /opt/agentsmaster/web/
COPY ops/docker/runtime/run_helper.py /opt/agentsmaster/runtime/run_helper.py
COPY ops/docker/install/layout.py /opt/agentsmaster/bin/layout.py
COPY contracts/release-contract.json /opt/agentsmaster/bin/release-contract.json
COPY ops/docker/install/entrypoint.py /opt/agentsmaster/bin/entrypoint.py
COPY ops/docker/install/install_init.py /opt/agentsmaster/bin/install-init.py
COPY ops/docker/install/migrate.py /opt/agentsmaster/bin/migrate.py

# Non-root runtime identity and the persistent layout. The data directories are owned by 10001 and
# 0700 here; a volume mounted over them keeps whatever ownership the volume was created with, which
# is why install-init repairs it on every start. /etc/agentsmaster is deliberately NOT created: it is
# a runtime mount, and an image-local copy of the private configuration must not exist.
RUN groupadd --gid 10001 agentsmaster \
    && useradd --uid 10001 --gid 10001 --no-create-home --home-dir /var/lib/agentsmaster/cli-home \
        --shell /bin/false agentsmaster \
    && install -d -m 0755 /opt/agentsmaster/app /opt/agentsmaster/bin \
        /opt/agentsmaster/runtime /opt/agentsmaster/web /opt/agentsmaster/licenses \
    && chmod 0644 /opt/agentsmaster/app/app.jar /opt/agentsmaster/runtime/run_helper.py \
    && chmod 0755 /opt/agentsmaster/bin/entrypoint.py /opt/agentsmaster/bin/install-init.py \
        /opt/agentsmaster/bin/migrate.py /opt/agentsmaster/bin/layout.py \
    && install -d -m 0755 -o 10001 -g 10001 /var/lib/agentsmaster \
    && install -d -m 0700 -o 10001 -g 10001 \
        /var/lib/agentsmaster/projects \
        /var/lib/agentsmaster/attachments \
        /var/lib/agentsmaster/logs \
        /var/lib/agentsmaster/cli-home \
        /var/lib/agentsmaster/helper-state \
        /var/lib/agentsmaster/helper-sockets \
        /var/lib/agentsmaster/live

# Licence material travels with the bytes it covers. THIRD_PARTY_NOTICES.md names these files by
# path, and ops/docker/sbom.py refuses an image that does not contain them: a notice that exists
# only in the source tree is not a notice the recipient received. Both Ratatui texts are separate
# files because they are separate works (ratatui core and ratatui-macros carry different MIT text).
COPY LICENSE NOTICE THIRD_PARTY_NOTICES.md /opt/agentsmaster/licenses/
COPY docs/third-party/qrcode-LICENSE.txt /opt/agentsmaster/licenses/
COPY docs/third-party/codex/ratatui-LICENSE /opt/agentsmaster/licenses/ratatui-LICENSE
COPY docs/third-party/codex/ratatui-macros-LICENSE /opt/agentsmaster/licenses/ratatui-macros-LICENSE

ENV PATH=/opt/agentsmaster/bin:/opt/cli/node_modules/.bin:$PATH
# The agent CLIs keep their login/state under $HOME. Pointing it at the persistent cli-home volume
# keeps that state out of the deployment root and out of the image, and lets a rebuilt container keep
# the operator's CLI login (R6 mounts the volume).
ENV HOME=/var/lib/agentsmaster/cli-home
# DSH's own defaults are `$HOME/.dsh` and `$HOME/.agents`; both are named explicitly so the
# persisted session/profile root cannot move if HOME ever changes. They are inside the one writable
# data volume (`./data:/var/lib/agentsmaster`), so a recreated container inherits the profiles and
# the resumable sessions. Nothing here is created by the image or by install-init: the CLI creates
# them on first use, exactly as it creates `.codex`/`.codebuddy`, and `layout.DSH_HOME` names the
# same path for the health entry and the docs. Credentials are NEVER written here by the build or by
# the installer: `~/.dsh/.credentials.yaml` is the operator's file inside the volume, and the image
# ships no credential file of any kind.
ENV DSH_HOME=/var/lib/agentsmaster/cli-home/.dsh \
    DSH_AGENTS_HOME=/var/lib/agentsmaster/cli-home/.agents

# A stop signal must reach the JVM directly: it is PID 1 and owns the run groups it starts.
STOPSIGNAL SIGTERM
WORKDIR /var/lib/agentsmaster
USER 10001:10001

# Ordinary start: reset the previous live identity, then execv the JVM (ENTRYPOINT contract in
# ops/docker/install/entrypoint.py). One-shot operator commands are passed through to the jar.
ENTRYPOINT ["python3", "/opt/agentsmaster/bin/entrypoint.py"]
