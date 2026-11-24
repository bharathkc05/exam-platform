# MinIO + mc built from pinned source tags (AGPLv3). The upstream project stopped publishing community images
# and archived its repository, so we build the last releases ourselves (ARCHITECTURE §6.5, AD-19).
# Used by docker compose (minio, minio-init) and by the Testcontainers integration suite.

ARG MINIO_TAG=RELEASE.2025-10-15T17-29-55Z
ARG MC_TAG=RELEASE.2025-08-13T08-35-41Z

FROM golang:1.24-alpine AS build
ARG MINIO_TAG
ARG MC_TAG
RUN apk add --no-cache git
ENV CGO_ENABLED=0 GOFLAGS=-trimpath
WORKDIR /src
RUN git clone --depth 1 --branch "${MINIO_TAG}" https://github.com/minio/minio.git minio \
 && cd minio \
 && go build -tags kqueue \
      -ldflags "-s -w -X github.com/minio/minio/cmd.Version=$(echo ${MINIO_TAG} | sed -E 's/RELEASE\.([0-9-]+)T([0-9]+)-([0-9]+)-([0-9]+)Z/\1T\2:\3:\4Z/') -X github.com/minio/minio/cmd.ReleaseTag=${MINIO_TAG}" \
      -o /out/minio .
RUN git clone --depth 1 --branch "${MC_TAG}" https://github.com/minio/mc.git mc \
 && cd mc \
 && go build -ldflags "-s -w" -o /out/mc .

FROM alpine:3.22
RUN apk add --no-cache ca-certificates curl \
 && addgroup -S minio && adduser -S -G minio minio \
 && mkdir -p /data && chown minio:minio /data
COPY --from=build /out/minio /out/mc /usr/bin/
USER minio
EXPOSE 9000 9001
VOLUME ["/data"]
ENTRYPOINT ["/usr/bin/minio"]
CMD ["server", "/data", "--console-address", ":9001"]
