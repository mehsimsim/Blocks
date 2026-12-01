//! Bounded execution for the first Blocks component job, offline lyrics.
use std::sync::OnceLock;
use wasmtime::component::{Component, HasSelf, Linker};
use wasmtime::{Config, Engine, Store, StoreLimits, StoreLimitsBuilder};

wasmtime::component::bindgen!({
    path: "../sdk/blocks.wit",
    world: "block",
});

use blocks::plugin::{host, types};

pub const MAX_COMPONENT: usize = 2 * 1024 * 1024;
const MAX_LYRICS: usize = 64 * 1024;
const FUEL: u64 = 5_000_000;

#[derive(Debug)]
pub enum Error {
    Input,
    Runtime,
    Response,
}

#[derive(Debug, serde::Serialize)]
pub struct TimedLine {
    pub time_ms: u64,
    pub text: String,
}

#[derive(Debug, serde::Serialize)]
#[serde(untagged)]
pub enum Lyrics {
    Plain { plain: String },
    Timed { lines: Vec<TimedLine> },
}

pub struct Track<'a> {
    pub title: &'a str,
    pub artist: &'a str,
    pub album: &'a str,
    pub duration_ms: Option<u64>,
}

pub fn lyrics(component: &[u8], endpoint: &str, track: Track<'_>) -> Result<Option<Lyrics>, Error> {
    if component.is_empty()
        || component.len() > MAX_COMPONENT
        || endpoint.is_empty()
        || endpoint.len() > 60
        || !endpoint
            .bytes()
            .all(|c| c.is_ascii_lowercase() || c.is_ascii_digit() || c == b'-')
        || [track.title, track.artist, track.album]
            .iter()
            .any(|field| field.len() > 1024)
    {
        return Err(Error::Input);
    }

    static ENGINE: OnceLock<Result<Engine, ()>> = OnceLock::new();
    let engine = ENGINE
        .get_or_init(|| {
            Engine::new(Config::new().consume_fuel(true).max_wasm_stack(256 * 1024)).map_err(|_| ())
        })
        .as_ref()
        .map_err(|_| Error::Runtime)?;
    let component = Component::from_binary(engine, component).map_err(|_| Error::Runtime)?;
    let mut linker = Linker::new(engine);
    Block::add_to_linker::<_, HasSelf<_>>(&mut linker, |state| state)
        .map_err(|_| Error::Runtime)?;
    let mut store = Store::new(
        engine,
        Host {
            limits: StoreLimitsBuilder::new()
                .memory_size(8 * 1024 * 1024)
                .table_elements(16_384)
                .memories(4)
                .tables(8)
                .instances(16)
                .build(),
        },
    );
    store.limiter(|host| &mut host.limits);
    store.set_fuel(FUEL).map_err(|_| Error::Runtime)?;
    let guest = Block::instantiate(&mut store, &component, &linker).map_err(|_| Error::Runtime)?;
    let duration_ms = track.duration_ms;
    let request = types::Request::Lyrics(types::TrackQuery {
        known: None,
        metadata: types::Track {
            source: types::EntityRef {
                endpoint: "local".into(),
                id: String::new(),
            },
            title: track.title.into(),
            artists: (!track.artist.is_empty())
                .then(|| track.artist.into())
                .into_iter()
                .collect(),
            album: (!track.album.is_empty()).then(|| track.album.into()),
            duration_ms,
            isrc: None,
            artwork_url: None,
        },
    });
    let reply = guest
        .blocks_plugin_implementation()
        .call_dispatch(&mut store, endpoint, &request)
        .map_err(|_| Error::Runtime)?;
    match reply {
        Ok(types::Response::Lyrics(reply)) => {
            check_lyrics(reply.original.content, duration_ms).map(Some)
        }
        Err(error)
            if matches!(
                error.code,
                types::ErrorCode::Missing | types::ErrorCode::Unsupported
            ) =>
        {
            Ok(None)
        }
        _ => Err(Error::Response),
    }
}

fn check_lyrics(reply: types::LyricText, duration_ms: Option<u64>) -> Result<Lyrics, Error> {
    fn readable(text: &str) -> bool {
        !text
            .chars()
            .any(|c| c.is_control() && !matches!(c, '\n' | '\r' | '\t'))
    }
    match reply {
        types::LyricText::Plain(plain)
            if !plain.trim().is_empty() && plain.len() <= MAX_LYRICS && readable(&plain) =>
        {
            Ok(Lyrics::Plain { plain })
        }
        types::LyricText::Timed(lines) if !lines.is_empty() && lines.len() <= 2048 => {
            let mut used = 0;
            let mut last_time = 0;
            let mut result = Vec::with_capacity(lines.len());
            for line in lines {
                used += line.text.len();
                if used > MAX_LYRICS
                    || !readable(&line.text)
                    || line.start_ms < last_time
                    || line.start_ms > duration_ms.unwrap_or(86_400_000)
                    || line.end_ms.is_some_and(|end| end < line.start_ms)
                {
                    return Err(Error::Response);
                }
                last_time = line.start_ms;
                result.push(TimedLine {
                    time_ms: line.start_ms,
                    text: line.text,
                });
            }
            if result.iter().all(|line| line.text.trim().is_empty()) {
                return Err(Error::Response);
            }
            Ok(Lyrics::Timed { lines: result })
        }
        _ => Err(Error::Response),
    }
}

struct Host {
    limits: StoreLimits,
}

impl types::Host for Host {}

impl host::Host for Host {
    fn http(&mut self, _: host::HttpRequest) -> Result<host::HttpResponse, types::Failure> {
        Err(denied())
    }
    fn storage_get(&mut self, _: String) -> Result<Option<Vec<u8>>, types::Failure> {
        Err(denied())
    }
    fn storage_put(&mut self, _: String, _: Vec<u8>) -> Result<(), types::Failure> {
        Err(denied())
    }
    fn storage_delete(&mut self, _: String) -> Result<(), types::Failure> {
        Err(denied())
    }
    fn secret_get(&mut self, _: String) -> Result<Option<Vec<u8>>, types::Failure> {
        Err(denied())
    }
    fn secret_put(&mut self, _: String, _: Vec<u8>) -> Result<(), types::Failure> {
        Err(denied())
    }
    fn secret_delete(&mut self, _: String) -> Result<(), types::Failure> {
        Err(denied())
    }
    fn evaluate_js(&mut self, _: String, _: String) -> Result<String, types::Failure> {
        Err(denied())
    }
    fn now_ms(&mut self) -> u64 {
        std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map(|value| value.as_millis() as u64)
            .unwrap_or(0)
    }
    fn log(&mut self, _: host::LogLevel, _: String) {}
}

fn denied() -> types::Failure {
    types::Failure {
        code: types::ErrorCode::PermissionDenied,
        retry_after_ms: None,
        message: None,
    }
}
