# Build each target separately. Supply reviewed, digest-pinned base images:
# PY_BASE=python:3.12-slim-bookworm@sha256:... JS_BASE=node:24-bookworm-slim@sha256:...
# Configure SkillRunner with the resulting local image IDs, not mutable tags.
ARG PY_BASE
ARG JS_BASE
FROM ${PY_BASE} AS python
WORKDIR /tmp
ENV HOME=/tmp TMPDIR=/tmp OPENBLAS_NUM_THREADS=1 OMP_NUM_THREADS=1 MPLCONFIGDIR=/tmp/mpl
# Only published wheels; no uploaded code or task files enter the build context.
RUN test -x /usr/bin/timeout && test -x /usr/local/bin/python3 && \
    /usr/local/bin/python3 -I -m pip install --no-cache-dir --only-binary=:all: --disable-pip-version-check openpyxl XlsxWriter matplotlib defusedxml
USER 65534:65534
ENTRYPOINT ["/usr/bin/timeout"]
CMD ["-s", "KILL", "60s", "/usr/local/bin/python3", "-I", "-B", "-"]

FROM ${JS_BASE} AS javascript
WORKDIR /tmp
ENV HOME=/tmp TMPDIR=/tmp NODE_OPTIONS=--max-old-space-size=320 UV_THREADPOOL_SIZE=2
RUN test -x /usr/bin/timeout && test -x /usr/local/bin/node
USER 65534:65534
ENTRYPOINT ["/usr/bin/timeout"]
CMD ["-s", "KILL", "60s", "/usr/local/bin/node", "-"]
