# MinIO 镜像（ADR-15）：官方镜像已从 Docker Hub 下架，按官方源码固定发布标签构建，推送到项目 GHCR。
# 构建：.github/workflows/minio-image.yml；升级时修改 MINIO_RELEASE，并同步 deploy/images/minio/VERSION 与引用处。
ARG MINIO_RELEASE=RELEASE.2025-10-15T17-29-55Z

# 编译阶段在构建机原生架构运行，交叉编译到目标架构
FROM --platform=$BUILDPLATFORM golang:1.26 AS build
ARG MINIO_RELEASE
ARG TARGETOS TARGETARCH
RUN git clone --depth 1 --branch "$MINIO_RELEASE" https://github.com/minio/minio.git /src
WORKDIR /src
RUN go mod download
# 版本信息与官方发布一致：脚本的 MINIO_RELEASE 环境变量是发布前缀（RELEASE），不是完整标签；
# 参数为 2025-10-15T17:29:55Z 形式（官方 Makefile hotfix-vars 同样转换）。
RUN version=$(echo "$MINIO_RELEASE" | sed -E 's/^RELEASE\.([0-9]+-[0-9]+-[0-9]+)T([0-9]+)-([0-9]+)-([0-9]+)Z$/\1T\2:\3:\4Z/') \
    && LDFLAGS="$(MINIO_RELEASE=RELEASE go run buildscripts/gen-ldflags.go "$version")" \
    && CGO_ENABLED=0 GOOS=$TARGETOS GOARCH=$TARGETARCH go build -trimpath -tags kqueue -ldflags "$LDFLAGS" -o /out/minio . \
    && mkdir -p /out/data

FROM gcr.io/distroless/static-debian12:nonroot
ARG MINIO_RELEASE
LABEL org.opencontainers.image.title="minio" \
      org.opencontainers.image.version="$MINIO_RELEASE" \
      org.opencontainers.image.source="https://github.com/dreamerlife/cloud-migration-assistant" \
      org.opencontainers.image.description="MinIO built from upstream source tag $MINIO_RELEASE" \
      org.opencontainers.image.licenses="AGPL-3.0-only"
COPY --from=build /out/minio /usr/bin/minio
COPY --from=build --chown=65532:65532 /out/data /data

EXPOSE 9000 9001
VOLUME ["/data"]
ENTRYPOINT ["/usr/bin/minio"]
CMD ["server", "/data", "--console-address", ":9001"]
