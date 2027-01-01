mod journal;

fn main() -> anyhow::Result<()> {
    journal::run(
        |server, dir| {
            let mut saved = false;
            for report in shelfskip_core::Journal::new(dir).pending(server)? {
                // The fixture can refuse a write. It must remain pending for the next connection.
                saved |= report.send().is_ok();
            }
            Ok(saved)
        },
        |_, _, _| Ok(false),
    )
}
