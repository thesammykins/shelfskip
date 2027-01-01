//! Windows system media controls. Callbacks only enqueue ticketed commands;
//! all player and party decisions remain on the app thread.
use crate::{Host, player::Player};
use raw_window_handle::RawWindowHandle;
use serde_json::{Value, json};
use std::path::PathBuf;
use std::sync::{
    Arc,
    atomic::{AtomicU64, Ordering},
    mpsc,
};
use windows::{
    Foundation::{TimeSpan, TypedEventHandler},
    Media::{
        MediaPlaybackStatus, MediaPlaybackType, PlaybackPositionChangeRequestedEventArgs,
        SystemMediaTransportControls, SystemMediaTransportControlsButton,
        SystemMediaTransportControlsButtonPressedEventArgs,
        SystemMediaTransportControlsTimelineProperties,
    },
    Storage::{StorageFile, Streams::RandomAccessStreamReference},
    Win32::{Foundation::HWND, System::WinRT::ISystemMediaTransportControlsInterop},
    core::{HSTRING, factory},
};

#[derive(Clone, Copy)]
pub enum Command {
    Play,
    Pause,
    Next,
    Seek(u64),
}

pub struct Media {
    controls: SystemMediaTransportControls,
    ticket: Arc<AtomicU64>,
    rx: mpsc::Receiver<(u64, Command)>,
    art_tx: mpsc::Sender<(u64, RandomAccessStreamReference)>,
    art_rx: mpsc::Receiver<(u64, RandomAccessStreamReference)>,
    cache: PathBuf,
    button: i64,
    seek: i64,
    current: Option<u64>,
    last: Option<(u64, String, u64, u64, bool, bool, bool, bool, bool)>,
}

fn time(ms: u64) -> TimeSpan {
    TimeSpan {
        Duration: ms.min(i64::MAX as u64 / 10_000) as i64 * 10_000,
    }
}

impl Media {
    pub fn new(
        window: RawWindowHandle,
        cache: PathBuf,
        ctx: eframe::egui::Context,
    ) -> windows::core::Result<Self> {
        let RawWindowHandle::Win32(window) = window else {
            unreachable!()
        };
        let interop: ISystemMediaTransportControlsInterop =
            factory::<SystemMediaTransportControls, _>()?;
        let controls: SystemMediaTransportControls =
            unsafe { interop.GetForWindow(HWND(window.hwnd.get() as _))? };
        controls.SetIsEnabled(false)?;
        let (tx, rx) = mpsc::channel();
        let (art_tx, art_rx) = mpsc::channel();
        let ticket = Arc::new(AtomicU64::new(0));
        let button_ticket = ticket.clone();
        let button_tx = tx.clone();
        let button_ctx = ctx.clone();
        let button = controls.ButtonPressed(&TypedEventHandler::new(
            move |_,
                  args: windows::core::Ref<
                '_,
                SystemMediaTransportControlsButtonPressedEventArgs,
            >| {
                let command = match args.ok()?.Button()? {
                    SystemMediaTransportControlsButton::Play => Command::Play,
                    SystemMediaTransportControlsButton::Pause => Command::Pause,
                    SystemMediaTransportControlsButton::Next => Command::Next,
                    _ => return Ok(()),
                };
                let _ = button_tx.send((button_ticket.load(Ordering::Acquire), command));
                button_ctx.request_repaint();
                Ok(())
            },
        ))?;
        let seek_ticket = ticket.clone();
        let seek = controls.PlaybackPositionChangeRequested(&TypedEventHandler::new(
            move |_, args: windows::core::Ref<'_, PlaybackPositionChangeRequestedEventArgs>| {
                let ticks = args.ok()?.RequestedPlaybackPosition()?.Duration;
                if ticks >= 0 {
                    let _ = tx.send((
                        seek_ticket.load(Ordering::Acquire),
                        Command::Seek(ticks as u64 / 10_000),
                    ));
                    ctx.request_repaint();
                }
                Ok(())
            },
        ));
        let seek = match seek {
            Ok(token) => token,
            Err(error) => {
                let _ = controls.RemoveButtonPressed(button);
                return Err(error);
            }
        };
        Ok(Self {
            controls,
            ticket,
            rx,
            art_tx,
            art_rx,
            cache,
            button,
            seek,
            current: None,
            last: None,
        })
    }

    pub fn commands(&self) -> impl Iterator<Item = (u64, Command)> + '_ {
        self.rx.try_iter()
    }

    pub fn clear(&mut self) {
        self.ticket.store(0, Ordering::Release);
        if self.current.is_none() {
            return;
        }
        self.current = None;
        self.last = None;
        let _ = self.controls.SetIsEnabled(false);
        let _ = self
            .controls
            .SetPlaybackStatus(MediaPlaybackStatus::Stopped);
        if let Ok(updater) = self.controls.DisplayUpdater() {
            let _ = updater.ClearAll();
            let _ = updater.Update();
        }
    }

    pub fn update(&mut self, p: &Player, guest: bool, host: &mut Host) {
        for (ticket, stream) in self.art_rx.try_iter() {
            if self.current == Some(ticket)
                && let Ok(updater) = self.controls.DisplayUpdater()
            {
                let _ = updater.SetThumbnail(&stream);
                let _ = updater.Update();
            }
        }
        let Some((ticket, title, id, position, duration, paused, ended, next, seekable)) =
            p.media_state(guest)
        else {
            if self.current.is_some() {
                self.clear();
            }
            return;
        };
        if self.current != Some(ticket) {
            self.clear();
            self.current = Some(ticket);
            self.ticket.store(ticket, Ordering::Release);
            if !id.is_empty() {
                host.send(json!({"action":"art","id":id,"request":["windows_media",ticket]}));
            }
        }
        let state = (
            ticket,
            title.to_owned(),
            position,
            duration,
            paused,
            ended,
            next,
            guest,
            seekable,
        );
        if self.last.as_ref() == Some(&state) {
            return;
        }
        if (|| -> windows::core::Result<()> {
            let updater = self.controls.DisplayUpdater()?;
            updater.SetType(MediaPlaybackType::Video)?;
            updater.VideoProperties()?.SetTitle(&HSTRING::from(title))?;
            updater.Update()?;
            self.controls.SetIsEnabled(true)?;
            self.controls.SetIsPlayEnabled(!guest && !ended)?;
            self.controls.SetIsPauseEnabled(!guest && !ended)?;
            self.controls.SetIsNextEnabled(!guest && next)?;
            self.controls.SetPlaybackStatus(if ended {
                MediaPlaybackStatus::Stopped
            } else if paused {
                MediaPlaybackStatus::Paused
            } else {
                MediaPlaybackStatus::Playing
            })?;
            let timeline = SystemMediaTransportControlsTimelineProperties::new()?;
            timeline.SetStartTime(time(0))?;
            timeline.SetMinSeekTime(time(if seekable { 0 } else { position.min(duration) }))?;
            timeline.SetEndTime(time(duration))?;
            timeline.SetMaxSeekTime(time(if seekable {
                duration
            } else {
                position.min(duration)
            }))?;
            timeline.SetPosition(time(position.min(duration)))?;
            self.controls.UpdateTimelineProperties(&timeline)?;
            Ok(())
        })()
        .is_ok()
        {
            self.last = Some(state);
        }
    }

    pub fn receive_art(&self, event: &Value) {
        if event["request"][0] != "windows_media" || event["request"][1].as_u64() != self.current {
            return;
        }
        let Some(path) = event["path"]
            .as_str()
            .filter(|p| std::path::Path::new(p).is_absolute())
        else {
            return;
        };
        let path = path.to_owned();
        let cache = self.cache.clone();
        let ticket = self.current.unwrap();
        let tx = self.art_tx.clone();
        std::thread::spawn(move || {
            let _ = (|| -> windows::core::Result<()> {
                let Ok(cache) = cache.canonicalize() else {
                    return Ok(());
                };
                let Ok(resolved) = std::path::Path::new(&path).canonicalize() else {
                    return Ok(());
                };
                if !resolved.starts_with(cache) {
                    return Ok(());
                }
                let file = StorageFile::GetFileFromPathAsync(&HSTRING::from(path))?.get()?;
                let stream = RandomAccessStreamReference::CreateFromFile(&file)?;
                let _ = tx.send((ticket, stream));
                Ok(())
            })();
        });
    }
}

impl Drop for Media {
    fn drop(&mut self) {
        self.clear();
        let _ = self.controls.RemoveButtonPressed(self.button);
        let _ = self
            .controls
            .RemovePlaybackPositionChangeRequested(self.seek);
    }
}
