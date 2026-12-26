use std::process::ExitCode;

use clap::Parser;

// The published binary links musl, whose allocator makes parallel reads several times slower.
#[cfg(target_env = "musl")]
#[global_allocator]
static ALLOCATOR: mimalloc::MiMalloc = mimalloc::MiMalloc;

fn main() -> ExitCode {
    // clap exits with 2 on usage errors and 0 on --help/--version.
    let cli = zirkular::cli::Cli::parse();
    match zirkular::cli::run(cli) {
        Ok(()) => ExitCode::SUCCESS,
        Err(e) => {
            eprintln!("error: {}", e.message());
            ExitCode::from(1)
        }
    }
}
