//! The slot engine library: the pure booking rules.
//!
//! "Pure" means: no database, no network, no clock, no files.
//! Each function gets all its data as arguments and only returns a result.
//! The web server in `main.rs` uses this library. The library does not know about the server.

pub mod api;
pub mod availability;
pub mod booking;
pub mod schedule;
