# Use Noble, not the default Resolute image that includes Pebble. Keep curl for Compose readiness.
FROM eclipse-temurin:21-jre-noble@sha256:d8c4be3c3bfbb003cf84ce7ad32dd73533cee8f21bd8a0a1f9a38eaddcdfd443
# The pinned base predates Ubuntu's glibc fix. Require signed updates before adding the JAR.
RUN apt-get -o APT::Update::Error-Mode=any update \
    && DEBIAN_FRONTEND=noninteractive apt-get -y --no-install-recommends upgrade \
    && dpkg --compare-versions "$(dpkg-query -W -f='${Version}' libc6)" ge 2.39-0ubuntu8.13 \
    && rm -rf /var/lib/apt/lists/*
ARG SERVER_JAR
ARG SERVER_SHA256
ARG RELEASE_VERSION
ARG SOURCE_REVISION
LABEL org.opencontainers.image.title="LAS SSO Server" \
      org.opencontainers.image.version="${RELEASE_VERSION}" \
      org.opencontainers.image.revision="${SOURCE_REVISION}" \
      org.las.sso.jar.sha256="${SERVER_SHA256}"
WORKDIR /opt/las-sso
COPY ${SERVER_JAR} /opt/las-sso/server.jar
COPY deploy/docker/server-entrypoint.sh /opt/las-sso/server-entrypoint.sh
RUN test -n "$RELEASE_VERSION" && test -n "$SOURCE_REVISION" \
    && test "${#SERVER_SHA256}" -eq 64 \
    && printf '%s  %s\n' "$SERVER_SHA256" /opt/las-sso/server.jar | sha256sum -c - \
    && groupadd --gid 10001 las-sso && useradd --uid 10001 --gid 10001 --no-create-home las-sso \
    && chmod 0555 /opt/las-sso/server-entrypoint.sh && chmod 0444 /opt/las-sso/server.jar
USER 10001:10001
EXPOSE 9000 9091
STOPSIGNAL SIGTERM
ENTRYPOINT ["/opt/las-sso/server-entrypoint.sh"]
