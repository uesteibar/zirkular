//! The image is built from the files that `Dockerfile` and `.dockerignore` name, and only a run
//! of `main` builds it. A file that the server includes and they forget would stop there, not here.

use std::path::{Path, PathBuf};

fn root() -> &'static Path {
    Path::new(env!("CARGO_MANIFEST_DIR"))
}

fn sources(dir: &Path) -> Vec<PathBuf> {
    std::fs::read_dir(dir)
        .unwrap()
        .map(|entry| entry.unwrap().path())
        .flat_map(|path| {
            if path.is_dir() {
                sources(&path)
            } else {
                vec![path]
            }
        })
        // The image has no tests in it.
        .filter(|path| path.extension().is_some_and(|e| e == "rs") && !path.ends_with("tests.rs"))
        .collect()
}

/// The files outside `src` that the code includes, from the root of the repository.
fn included() -> Vec<String> {
    let mut files = Vec::new();
    for source in sources(&root().join("src")) {
        let text = std::fs::read_to_string(&source).unwrap();
        for after in text.split("include_str!(\"").skip(1) {
            let named = after.split('"').next().unwrap();
            let file = source.parent().unwrap().join(named).canonicalize().unwrap();
            let file = file.strip_prefix(root().canonicalize().unwrap()).unwrap();
            files.push(file.to_str().unwrap().to_string());
        }
    }
    files.retain(|file| !file.starts_with("src/"));
    files
}

#[test]
fn the_image_is_built_with_every_file_the_server_includes() {
    let read = |name: &str| std::fs::read_to_string(root().join(name)).unwrap();
    let (docker, ignore) = (read("Dockerfile"), read(".dockerignore"));
    let copied: Vec<&str> = docker
        .lines()
        .filter_map(|line| line.strip_prefix("COPY "))
        .flat_map(str::split_whitespace)
        .collect();
    let kept: Vec<&str> = ignore.lines().filter_map(|l| l.strip_prefix('!')).collect();
    let holds = |list: &[&str], file: &str| list.iter().any(|at| Path::new(file).starts_with(at));

    let files = included();
    assert!(files.len() > 5, "only {files:?} found in src");
    for file in &files {
        assert!(holds(&copied, file), "{file} is not copied in Dockerfile");
        assert!(holds(&kept, file), "{file} is not let in by .dockerignore");
    }
}
