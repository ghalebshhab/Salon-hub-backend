//! SalonHub slot engine.
//!
//! This service calculates free appointment times.
//! It has no database. The Java backend sends all the data in each request.
//! Endpoints: `GET /health` and `POST /v1/availability`.

use std::net::SocketAddr;

use axum::{
    Json, Router,
    routing::{get, post},
};
use serde::Serialize;
use tracing_subscriber::EnvFilter;

/// The body of the `/health` answer.
#[derive(Serialize)]
struct Health {
    status: &'static str,
    service: &'static str,
    version: &'static str,
}

/// GET /health: tells Java and Render that the service is alive.
async fn health() -> Json<Health> {
    Json(Health {
        status: "UP",
        service: env!("CARGO_PKG_NAME"),
        version: env!("CARGO_PKG_VERSION"),
    })
}

/// Make the list of routes (URL -> function).
fn app() -> Router {
    Router::new()
        .route("/health", get(health))
        .route("/v1/availability", post(slot_engine::api::availability))
}

#[tokio::main]
async fn main() {
    // Logs. Change the level with RUST_LOG, for example RUST_LOG=debug.
    tracing_subscriber::fmt()
        .with_env_filter(
            EnvFilter::try_from_default_env().unwrap_or_else(|_| EnvFilter::new("info")),
        )
        .init();

    // HOST and PORT come from the environment.
    // Local default: 127.0.0.1:8090 (only this computer can connect).
    // On Render we set HOST=0.0.0.0, and Render sets PORT.
    let host = std::env::var("HOST").unwrap_or_else(|_| "127.0.0.1".to_string());
    let port: u16 = std::env::var("PORT")
        .ok()
        .and_then(|value| value.parse().ok())
        .unwrap_or(8090);
    let address: SocketAddr = format!("{host}:{port}")
        .parse()
        .expect("HOST and PORT must make a valid address");

    let listener = tokio::net::TcpListener::bind(address)
        .await
        .expect("cannot open the port");
    tracing::info!("slot-engine is listening on http://{address}");

    axum::serve(listener, app())
        .with_graceful_shutdown(shutdown_signal())
        .await
        .expect("server stopped with an error");
}

/// Wait for Ctrl+C, then let the server finish open requests and stop.
async fn shutdown_signal() {
    tokio::signal::ctrl_c()
        .await
        .expect("cannot listen for Ctrl+C");
    tracing::info!("slot-engine is stopping");
}
