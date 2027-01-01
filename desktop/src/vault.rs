//! One active sign-in per desktop installation. A Plex Home switch replaces
//! the credential, even when both viewers use the same library preferences.
use anyhow::{Context, Result, ensure};
use keyring::{Entry, Error};
use serde_json::Value;
use shelfskip_core::{Device, Server};
use std::collections::HashSet;

pub struct Vault(Entry, String);

impl Vault {
    pub fn open(device: &Device) -> Result<Self> {
        Ok(Self(
            Entry::new("com.sammykins.shelfskip", device.id())
                .context("Cannot open the system keyring")?,
            device.id().to_owned(),
        ))
    }

    fn grant(&self, hash: &str) -> Result<Entry> {
        ensure!(
            hash.len() == 64 && hash.bytes().all(|b| b.is_ascii_hexdigit()),
            "Invalid saved Plex server selection"
        );
        Ok(Entry::new(
            "com.sammykins.shelfskip.plex",
            &format!("{}:{hash}", self.1),
        )?)
    }

    fn saved_grants(&self) -> Vec<String> {
        self.0
            .get_secret()
            .ok()
            .and_then(|bytes| serde_json::from_slice::<Value>(&bytes).ok())
            .and_then(|mut value| serde_json::from_value(value["desktop_plex_servers"].take()).ok())
            .unwrap_or_default()
    }

    pub fn read(&self, device: &Device) -> Result<Option<(Server, Vec<Server>, bool)>> {
        match self.0.get_secret() {
            Ok(bytes) => {
                let primary = device.restore(&bytes)?;
                let value: Value = serde_json::from_slice(&bytes)?;
                let mut extras = Vec::new();
                let mut missing = false;
                let mut scopes = HashSet::from([primary.scope()]);
                match &value["desktop_plex_servers"] {
                    Value::Null => {}
                    Value::Array(rows) => {
                        for row in rows {
                            let restored = (|| -> Result<Server> {
                                let hash = row.as_str().context("Invalid saved Plex scope")?;
                                let mut auth: Value =
                                    serde_json::from_slice(&self.grant(hash)?.get_secret()?)?;
                                for field in ["device", "plex"] {
                                    auth[field] = value[field].clone();
                                }
                                let server = device.restore(&serde_json::to_vec(&auth)?)?;
                                ensure!(
                                    primary.same_plex_viewer(&server)
                                        && server.scope().strip_prefix("Plex/") == Some(hash)
                                        && scopes.insert(server.scope()),
                                    "Saved Plex scope changed"
                                );
                                Ok(server)
                            })();
                            match restored {
                                Ok(server) => extras.push(server),
                                Err(_) => missing = true,
                            }
                        }
                    }
                    _ => missing = true,
                }
                Ok(Some((primary, extras, missing)))
            }
            Err(Error::NoEntry) => Ok(None),
            Err(e) => Err(e).context("Unlock the system keyring to restore sign-in"),
        }
    }

    pub fn validate(primary: &Server, extras: &[Server]) -> Result<()> {
        let mut scopes = HashSet::from([primary.scope()]);
        ensure!(
            extras.iter().all(|server| {
                primary.same_plex_viewer(server) && scopes.insert(server.scope())
            }),
            "Invalid or duplicate Plex server selection"
        );
        Ok(())
    }

    pub fn save(&self, server: &Server, extras: &[Server]) -> Result<()> {
        Self::validate(server, extras)?;
        let mut primary: Value = serde_json::from_slice(&server.credentials()?)?;
        let prior = self.saved_grants();
        let mut selected = Vec::new();
        if !extras.is_empty() {
            for s in extras {
                let scope = s.scope();
                let hash = scope
                    .strip_prefix("Plex/")
                    .context("Expected a Plex scope")?;
                let mut auth: Value = serde_json::from_slice(&s.credentials()?)?;
                let fields = auth.as_object_mut().context("Invalid Plex credential")?;
                // Each grant has its own server token and endpoint; the account
                // secret and signing key are stored once, in the old root entry.
                fields.remove("plex");
                fields.remove("device");
                self.grant(hash)?.set_secret(&serde_json::to_vec(&auth)?)?;
                selected.push(hash.to_owned());
            }
            primary["desktop_plex_servers"] = serde_json::to_value(&selected)?;
        }
        self.0
            .set_secret(&serde_json::to_vec(&primary)?)
            .context("Cannot remember this sign-in in the system keyring")?;
        self.remove_retired(prior, &selected);
        Ok(())
    }

    fn remove_retired(&self, previous: Vec<String>, selected: &[String]) {
        for hash in previous.into_iter().filter(|hash| !selected.contains(hash)) {
            if let Ok(grant) = self.grant(&hash) {
                let _ = grant.delete_credential();
            }
        }
    }

    pub fn forget(&self) -> Result<()> {
        let prior = self.saved_grants();
        match self.0.delete_credential() {
            Ok(()) | Err(Error::NoEntry) => Ok(()),
            Err(e) => Err(e).context("Cannot remove this sign-in from the system keyring"),
        }?;
        self.remove_retired(prior, &[]);
        Ok(())
    }
}
