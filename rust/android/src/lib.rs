//! The Kotlin face of the shared core. Types here are plain data; the core keeps the tokens.
use shelfskip_core::RequestError;
use std::path::Path;
use std::sync::Arc;

uniffi::setup_scaffolding!();

#[derive(Debug, thiserror::Error, uniffi::Error)]
pub enum CoreError {
    #[error("Server unavailable")]
    Unavailable,
    #[error("HTTP {status}")]
    Http { status: i32 },
    #[error("Link this device to Plex again")]
    LinkRequired,
    #[error("Plex returned a different viewer")]
    ViewerChanged,
    #[error("Core operation failed")]
    Failed,
}

impl From<anyhow::Error> for CoreError {
    fn from(error: anyhow::Error) -> Self {
        // Never pass through an arbitrary error message from a server or the OS.
        match error.downcast_ref::<RequestError>() {
            Some(RequestError::Unavailable | RequestError::TimedOut) => Self::Unavailable,
            Some(RequestError::Http(status)) => Self::Http {
                status: i32::from(*status),
            },
            Some(RequestError::LinkRequired) => Self::LinkRequired,
            Some(RequestError::ViewerChanged) => Self::ViewerChanged,
            None => Self::Failed,
        }
    }
}

#[derive(uniffi::Record)]
pub struct ServerSummary {
    pub name: String,
}

#[derive(uniffi::Record)]
pub struct ResourceKey {
    pub machine: String,
    pub provides: String,
    pub credential_slot: i32,
}

/// Pure discovery policy. No new install identity, network call or saved credentials.
#[uniffi::export]
pub fn group_plex_servers(rows: Vec<ResourceKey>) -> Vec<Vec<i32>> {
    shelfskip_core::plex_server_groups(
        rows.iter()
            .map(|r| (r.machine.as_str(), r.provides.as_str(), r.credential_slot)),
    )
    .into_iter()
    .map(|group| group.into_iter().map(|index| index as i32).collect())
    .collect()
}

/// One install's identity. Blocking: call off the main thread.
#[derive(uniffi::Object)]
pub struct Core {
    device: shelfskip_core::Device,
}

#[uniffi::export]
impl Core {
    /// Opens, or on first use creates, this install's device identity under `dir`.
    #[uniffi::constructor]
    pub fn open(dir: String) -> Result<Arc<Self>, CoreError> {
        Ok(Arc::new(Self {
            device: shelfskip_core::Device::open(Path::new(&dir))?,
        }))
    }

    pub fn device_id(&self) -> String {
        self.device.id().to_owned()
    }

    /// The Plex servers this account can reach, without connecting to any.
    pub fn plex_servers(&self, token: String) -> Result<Vec<ServerSummary>, CoreError> {
        let servers = self.device.plex_servers(&token)?;
        Ok(servers
            .iter()
            .map(|server| ServerSummary {
                name: server.name().to_owned(),
            })
            .collect())
    }
}
