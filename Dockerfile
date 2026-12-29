# syntax=docker/dockerfile:1
# The Zirkular server image. CI builds it once per architecture, natively, and
# publishes the binary it holds, so the image and the download are the same file.
#
#   docker build -t zirkular --build-arg ZIRKULAR_BUILD_SHA="$(git rev-parse HEAD)" .

FROM node:22-alpine AS web
WORKDIR /src/web
COPY web/package.json web/package-lock.json ./
RUN npm ci --no-audit --no-fund
COPY web ./
RUN npm run build

FROM rust:1-alpine AS server
RUN apk add --no-cache musl-dev
WORKDIR /src
COPY Cargo.toml Cargo.lock build.rs build_identity.rs ./
COPY src src
COPY skills skills
COPY docs/llms.txt docs/llms.txt
COPY docs/start docs/start
COPY changelog.json changelog.json
COPY --from=web /src/web/dist web/dist
# What the build calls itself; see build_identity.rs. All are optional.
ARG ZIRKULAR_BUILD_SHA
ARG ZIRKULAR_BUILD_VERSION
ARG ZIRKULAR_BUILD_CHANNEL
ARG ZIRKULAR_BUILD_NUMBER
ARG ZIRKULAR_BUILD_TIME
ARG CARGO_BUILD_JOBS
RUN cargo build --release --locked && install -D target/release/zirkular /out/zirkular

# The binary alone, at <architecture>/zirkular. CI takes it from here to publish
# it, and hands the same files back as this stage (--build-context binary=<dir>)
# to assemble the image of both architectures without compiling again.
FROM scratch AS binary
ARG TARGETARCH
COPY --from=server /out/zirkular /${TARGETARCH}/zirkular

FROM scratch AS data
WORKDIR /data

# Static binary, CA certificates, a non-root user (65532) and nothing else. No
# RUN here: both architectures can be assembled on one machine.
FROM gcr.io/distroless/static-debian12:nonroot
ARG TARGETARCH
ARG ZIRKULAR_BUILD_SHA
ARG ZIRKULAR_BUILD_VERSION
LABEL org.opencontainers.image.source="https://github.com/uesteibar/zirkular" \
      org.opencontainers.image.revision="${ZIRKULAR_BUILD_SHA}" \
      org.opencontainers.image.version="${ZIRKULAR_BUILD_VERSION}" \
      org.opencontainers.image.licenses="MIT"
COPY --from=binary --chmod=755 /${TARGETARCH}/zirkular /usr/local/bin/zirkular
# A new volume takes its owner from the image's folder.
COPY --from=data --chown=65532:65532 /data /data
# ZIRKULAR_CONTAINER: the binary is replaced by pulling a new image, not in place.
ENV ZIRKULAR_HOME=/data ZIRKULAR_CONTAINER=1
VOLUME /data
EXPOSE 7780
ENTRYPOINT ["zirkular"]
# Inside the container every address: publish the port on 127.0.0.1 or behind a proxy.
CMD ["serve", "--init", "--bind", "0.0.0.0"]
