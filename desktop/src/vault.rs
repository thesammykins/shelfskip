//! One active sign-in per desktop installation. A Plex Home switch replaces
//! the credential, even when both viewers use the same library preferences.
use anyhow::{Context, Result};
use keyring::{Entry, Error};
use shelfskip_core::{Device, Server};

pub struct Vault(Entry);

impl Vault {
    pub fn open(device: &Device) -> Result<Self> {
        Ok(Self(
            Entry::new("com.sammykins.shelfskip", device.id())
                .context("Cannot open the system keyring")?,
        ))
    }

    pub fn read(&self, device: &Device) -> Result<Option<Server>> {
        match self.0.get_secret() {
            Ok(bytes) => device.restore(&bytes).map(Some),
            Err(Error::NoEntry) => Ok(None),
            Err(e) => Err(e).context("Unlock the system keyring to restore sign-in"),
        }
    }

    pub fn save(&self, server: &Server) -> Result<()> {
        self.0
            .set_secret(&server.credentials()?)
            .context("Cannot remember this sign-in in the system keyring")
    }

    pub fn forget(&self) -> Result<()> {
        match self.0.delete_credential() {
            Ok(()) | Err(Error::NoEntry) => Ok(()),
            Err(e) => Err(e).context("Cannot remove this sign-in from the system keyring"),
        }
    }
}
