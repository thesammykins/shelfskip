// The wall waits for every visible request, including failures. A normal launch
// only gives late pictures a head start; it never waits on the entire library.
pub fn ready(
    setup: bool,
    elapsed_ms: u64,
    home_ms: Option<u64>,
    settled: bool,
    skip: bool,
) -> bool {
    skip || elapsed_ms >= 15_000
        || home_ms.is_some_and(|age| {
            if setup {
                elapsed_ms >= 850 && settled
            } else {
                elapsed_ms >= 640 && (settled || age >= 800)
            }
        })
}
