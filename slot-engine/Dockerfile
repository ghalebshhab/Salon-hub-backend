# ── Stage 1: Build ─────────────────────────────────────────────────────────
# Alpine builds a static (musl) program: it needs no system libraries to run.
# Keep this version the same as rust-toolchain.toml.
FROM rust:1.100.1-alpine AS build
RUN apk add --no-cache musl-dev
WORKDIR /app

# Build the libraries first with an empty program, so Docker can cache this layer.
# rust-toolchain.toml is not copied: the image already has the right Rust version.
COPY Cargo.toml Cargo.lock ./
RUN mkdir src && echo "fn main() {}" > src/main.rs && touch src/lib.rs \
    && cargo build --release --locked \
    && rm -rf src

# Build the real program.
COPY src/ src/
RUN touch src/main.rs src/lib.rs && cargo build --release --locked

# ── Stage 2: Runtime ───────────────────────────────────────────────────────
FROM alpine:3
RUN adduser -D -H slotengine
COPY --from=build /app/target/release/slot-engine /usr/local/bin/slot-engine
USER slotengine

# Listen on all network cards inside the container. Render sets PORT.
ENV HOST=0.0.0.0 PORT=8090 RUST_LOG=info
EXPOSE 8090
ENTRYPOINT ["/usr/local/bin/slot-engine"]
