ARG BASE_IMAGE=debian:bookworm-slim
FROM ${BASE_IMAGE}

# Registry mirrors and Debian package mirrors are configured independently.
# Keep the Debian archive keyring and both regular/security repositories.
ARG APT_MIRROR=http://deb.debian.org
RUN sed -i "s|http://deb.debian.org|${APT_MIRROR}|g" /etc/apt/sources.list.d/debian.sources \
 && apt-get -o Acquire::Retries=3 update \
 && apt-get -o Acquire::Retries=3 install -y --no-install-recommends bubblewrap ca-certificates curl python3 tini \
 && rm -rf /var/lib/apt/lists/* \
 && groupadd --gid 10001 gooci \
 && useradd --uid 10001 --gid 10001 --home-dir /gooci-dsh/home --shell /usr/sbin/nologin gooci \
 && mkdir -p /gooci-dsh/data /gooci-dsh/home /run/gooci \
 && chown -R 10001:10001 /gooci-dsh

COPY gooci-dsh-linux-x64/ /opt/gooci-dsh/
COPY entrypoint /usr/local/bin/gooci-entrypoint
COPY healthcheck.mjs /usr/local/lib/gooci-healthcheck.mjs
COPY network.mjs /usr/local/lib/gooci-network.mjs
RUN chmod 755 /usr/local/bin/gooci-entrypoint /opt/gooci-dsh/bin/start /opt/gooci-dsh/bin/check

ENV PATH="/opt/gooci-dsh/runtime/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin" \
    DSH_HOME=/gooci-dsh/data \
    DSH_HOST=auto \
    DSH_PORT=3080 \
    DSH_ENV_FILE=/run/gooci/dsh.env \
    HOME=/gooci-dsh/home \
    DSH_TELEMETRY_DISABLED=1
WORKDIR /gooci-dsh
USER 10001:10001
EXPOSE 3080
HEALTHCHECK --interval=15s --timeout=5s --start-period=60s --retries=3 \
  CMD ["node", "--env-file=/run/gooci/dsh.env", "/usr/local/lib/gooci-healthcheck.mjs"]
ENTRYPOINT ["/usr/bin/tini", "--", "/usr/local/bin/gooci-entrypoint"]
CMD ["serve"]
