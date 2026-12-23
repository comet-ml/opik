# syntax=docker/dockerfile:1@sha256:572cebbc2b15e6f84c077742952674889cb63cd5e9b80abdffcbe587b6f19183
#######################################################################
# Multi-stage build: Build stage
#######################################################################
FROM docker:29.10.1@sha256:788c403e819858c41171119a6fa32ac79431d3ea5b50596a9712a5a7db5a1679 AS builder

# Alpine base ships /bin/ash, not bash; ash honors -o pipefail for the RUN
# below whose pipe into xargs would otherwise mask a failing find.
SHELL ["/bin/ash", "-o", "pipefail", "-c"]

# Toolchain only for compiling native wheels (rust/cargo for pydantic-core).
# hadolint ignore=DL3018
RUN apk add --no-cache python3 py3-pip build-base python3-dev musl-dev gcc libffi-dev rust cargo

# uv is a drop-in faster pip; the binary is copied from the official distroless
# image (pinned) and used only in this builder stage — it never reaches runtime.
COPY --from=ghcr.io/astral-sh/uv:0.13.17@sha256:8378047194bd6f361220fb1a9af9cebb3f348ae967f2c7d5997d47fc3dd64fe9 /uv /usr/local/bin/uv

WORKDIR /opt/opik-python-backend

# Install deps into a venv that we copy whole into the runtime stage.
COPY requirements.txt .
RUN python3 -m venv /opt/venv
ENV PATH="/opt/venv/bin:$PATH"
RUN uv pip install --python /opt/venv/bin/python --no-cache -r requirements.txt

# Bytecode-only deps (-o 2, -b = fastest layout); strip source/stubs + package
# managers. src/ keeps its .py; *.dist-info kept for importlib.metadata.
# datasets + opik_optimizer keep their .py: both call inspect.getsource() at
# import time (datasets' packaged-module registry; opik_optimizer SDK-version
# probe), which raises OSError on a .pyc-only layout and breaks optimizer jobs.
RUN set -eux; \
    PY_SITE="$(/opt/venv/bin/python -c 'import sysconfig; print(sysconfig.get_path("purelib"))')"; \
    PYTHONNODEBUGRANGES=1 python -m compileall -o 2 -b "$PY_SITE"; \
    find "$PY_SITE" \
         -path "$PY_SITE/datasets/*" -prune -o \
         -path "$PY_SITE/opik_optimizer/*" -prune -o \
         -name '*.py' -type f -print0 | xargs -0 -r rm -f; \
    find "$PY_SITE" -type d -name '__pycache__' -prune -exec rm -rf {} +; \
    find "$PY_SITE" -name '*.pyi' -delete; \
    pip uninstall -y pip setuptools wheel || true; \
    rm -rf "$PY_SITE"/pip* "$PY_SITE"/setuptools* "$PY_SITE"/wheel* "$PY_SITE"/ensurepip*

#######################################################################
# Multi-stage build: Runtime stage
#######################################################################
FROM docker:29.10.1@sha256:788c403e819858c41171119a6fa32ac79431d3ea5b50596a9712a5a7db5a1679

# tini (PID 1 reaper) + python3 are the runtime-only OS deps. The buildx and compose CLI plugins are never
# run here (the executor uses the Docker SDK; the entrypoint only needs docker info/load) and only carry CVEs.
# hadolint ignore=DL3018
RUN apk add --no-cache tini python3 \
      busybox=1.37.0-r35 busybox-binsh=1.37.0-r35 ssl_client=1.37.0-r35 \
      openssl=3.5.10-r0 libssl3=3.5.10-r0 libcrypto3=3.5.10-r0 \
      libexpat=2.11.0-r0 zlib=1.4-r0 && \
    rm -rf /usr/local/libexec/docker/cli-plugins /usr/local/bin/docker-compose

WORKDIR /opt/opik-python-backend

# Slimmed, bytecode-only venv from the builder.
COPY --from=builder /opt/venv /opt/venv
ENV PATH="/opt/venv/bin:$PATH"

# LITELLM_MODE: avoid load_dotenv() frame inspection that breaks .pyc-only deps.
# PYTHONNODEBUGRANGES: cut 3.14 memory overhead (matches the build compile flag).
# PYTHONDONTWRITEBYTECODE: ship bytecode-only, never write .pyc at runtime.
ENV LITELLM_MODE=PRODUCTION \
    PYTHONNODEBUGRANGES=1 \
    PYTHONDONTWRITEBYTECODE=1

ENV PYTHON_CODE_EXECUTOR_ASSET_NAME="opik-sandbox-executor-python"
# Optional: copied if present, otherwise pulled at runtime before first use.
COPY *${PYTHON_CODE_EXECUTOR_ASSET_NAME}.tar.gz ./images/${PYTHON_CODE_EXECUTOR_ASSET_NAME}.tar.gz

# App source — kept as .py (subprocess scripts + from_pyfile config).
COPY src ./src

COPY entrypoint.sh demo_data_entrypoint.sh ./
RUN chmod u+x entrypoint.sh demo_data_entrypoint.sh

EXPOSE 8000

# Runs as root: needs the Docker socket to spawn sandbox-executor containers.
ENV DOCKER_HOST="unix:///var/run/docker.sock"
ENV TINI_SUBREAPER=""

ARG OPIK_VERSION
ENV PYTHON_CODE_EXECUTOR_IMAGE_REGISTRY="ghcr.io/comet-ml/opik"
ENV PYTHON_CODE_EXECUTOR_IMAGE_NAME="opik-sandbox-executor-python"
ENV PYTHON_CODE_EXECUTOR_IMAGE_TAG="${OPIK_VERSION}"
ENV PYTHON_CODE_EXECUTOR_PARALLEL_NUM=5
ENV PYTHON_CODE_EXECUTOR_EXEC_TIMEOUT_IN_SECS=3
ENV PYTHON_CODE_EXECUTOR_STRATEGY="docker"
ENV PYTHON_CODE_EXECUTOR_ALLOW_NETWORK=false
ENV OPIK_VERSION=${OPIK_VERSION}

ENTRYPOINT ["tini", "--"]
CMD ["./entrypoint.sh"]
