# syntax=docker/dockerfile:1

# Build stage: static binary, standard library only, so no module download step.
FROM golang:1.24-alpine AS build
WORKDIR /src
COPY go.mod ./
COPY cmd ./cmd
COPY internal ./internal
RUN CGO_ENABLED=0 go build -trimpath -ldflags="-s -w" -o /out/sync-worker ./cmd/sync-worker \
    && mkdir -p /out/data

# Runtime stage: distroless, no shell, runs as its built-in nonroot user (uid/gid 65532).
FROM gcr.io/distroless/static-debian12:nonroot
COPY --from=build /out/sync-worker /app/sync-worker
# /data holds the processed idempotency keys; mount a volume here to keep them across restarts.
COPY --from=build --chown=65532:65532 /out/data /data
ENV LISTEN_ADDR=:8081 \
    STATE_FILE=/data/processed-keys.json
USER 65532:65532
EXPOSE 8081
HEALTHCHECK --interval=10s --timeout=3s --start-period=5s --retries=3 \
    CMD ["/app/sync-worker", "healthcheck"]
ENTRYPOINT ["/app/sync-worker"]
