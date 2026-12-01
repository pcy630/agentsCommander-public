# Agents Master gateway (R6).
#
# nginx serves the built console and proxies the API; the application is never published directly.
# The static root comes out of the app image instead of being rebuilt here, so a gateway can only
# ever serve the frontend that belongs to the jar it sits in front of:
#
#   docker build -f ops/docker/gateway/Dockerfile -t agentscommander-gateway:local \
#     --build-arg APP_IMAGE=agentscommander:local ops/docker/gateway
#
# Both tags are mutable on purpose: this file must not invent a digest. Pin them (and the app image)
# from ops/docker/images.lock.json in a release build, the same way ops/docker/Dockerfile does.
ARG APP_IMAGE=agentscommander:local
ARG NGINX_IMAGE=nginx:1.29-alpine

# The payload stage exists only to be copied from: no build tool, no package manager, no shell.
FROM ${APP_IMAGE} AS payload

FROM ${NGINX_IMAGE}

# The nginx tag is rebuilt on nginx's schedule, not Alpine's, so the OS packages inside it can lag
# the security updates the Alpine repositories already publish. Measured on the release image built
# from nginx:1.29-alpine: 48 HIGH across curl/libcurl, libexpat, libuuid, pcre2, openssl and four
# more, every one of them with a fixed version available from the same repositories. Upgrading here
# is what makes the scan of the built image clean; the evidence is the scan of this image, not this
# comment. Same transaction, same layer as the rest of the base, no cache left behind.
#
# APK_MIRROR exists because the default CDN is not always reachable: on 2026-10-28
# dl-cdn.alpinelinux.org started answering `TLS: unspecified error` for the index and every build
# from this host failed with exit 99, while mirrors.tuna.tsinghua.edu.cn served the same signed
# index. Empty by default, so a normal build keeps the base image's own repositories; setting it
# rewrites them for this build only, before the upgrade, and nothing about the mirror survives in
# the configuration afterwards.
ARG APK_MIRROR=""
RUN if [ -n "$APK_MIRROR" ]; then \
        branch="v$(cut -d. -f1,2 /etc/alpine-release)"; \
        printf '%s/%s/main\n%s/%s/community\n' "$APK_MIRROR" "$branch" "$APK_MIRROR" "$branch" \
            > /etc/apk/repositories; \
    fi \
    && apk upgrade --no-cache \
    && rm -rf /var/cache/apk/*

# The whole configuration, replacing the image's default: conf.d/ is not read, and nginx.conf itself
# carries the SSE, upload-size and caching decisions in one reviewable place.
COPY nginx.conf /etc/nginx/nginx.conf
COPY --from=payload /opt/agentsmaster/web/ /opt/agentsmaster/web/

# Non-root, and no privileged port: the compose file publishes host loopback -> 8080 and drops every
# capability, so nginx must not need CAP_NET_BIND_SERVICE, CAP_CHOWN or CAP_SETUID at run time. The
# image's docker-entrypoint.d scripts are bypassed for the same reason: they rewrite /etc/nginx, and
# the container's root filesystem is mounted read-only.
USER nginx
EXPOSE 8080
ENTRYPOINT ["nginx", "-g", "daemon off;"]
