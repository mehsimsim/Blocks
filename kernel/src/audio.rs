use crate::loudness::{parse_gain, parse_peak, ReplayGain};
use symphonia::core::{
    audio::{Audio, GenericAudioBufferRef},
    codecs::audio::{
        well_known::{CODEC_ID_ALAC, CODEC_ID_FLAC},
        AudioCodecId, AudioCodecParameters, AudioDecoder, AudioDecoderOptions,
    },
    common::Limit,
    errors::Error,
    formats::{probe::Hint, FormatOptions, FormatReader, SeekMode, SeekTo, SeekedTo, TrackType},
    io::{MediaSource, MediaSourceStream},
    meta::{ChapterGroup, ChapterGroupItem, MetadataOptions, StandardTag},
    packet::PacketRef,
    units::{Duration, Time, Timestamp},
};

/// Decodes framed lossless audio into interleaved, little-endian PCM.
pub struct LosslessFrames {
    decoder: Box<dyn AudioDecoder>,
    bytes_per_sample: usize,
}

pub type Flac = LosslessFrames;

impl LosslessFrames {
    /// STREAMINFO is the 34-byte block payload without the FLAC marker or block header.
    pub fn new(stream_info: &[u8]) -> Result<Self, Error> {
        if stream_info.len() != 34 {
            return Err(Error::DecodeError("Invalid FLAC STREAMINFO length"));
        }
        Self::with_codec(CODEC_ID_FLAC, stream_info, None)
    }

    /// Accept the ALAC configuration payload used by Media3's MP4 extractor.
    pub fn alac(cookie: &[u8]) -> Result<Self, Error> {
        Self::with_codec(CODEC_ID_ALAC, cookie, Some(alac_bits(cookie)?))
    }

    fn with_codec(codec: AudioCodecId, extra: &[u8], bits: Option<u32>) -> Result<Self, Error> {
        let mut params = AudioCodecParameters::new();
        params.for_codec(codec).with_extra_data(extra.into());
        if let Some(bits) = bits {
            params.with_bits_per_sample(bits);
        }
        let decoder = symphonia::default::get_codecs()
            .make_audio_decoder(&params, &AudioDecoderOptions::default())?;
        let bits = bits
            .or(decoder.codec_params().bits_per_sample)
            .unwrap_or(32);
        let bytes_per_sample = if bits <= 16 { 2 } else { 4 };
        Ok(Self {
            decoder,
            bytes_per_sample,
        })
    }

    pub fn decode(&mut self, frame: &[u8], pcm: &mut [u8]) -> Result<usize, Error> {
        let packet = PacketRef::new(0, Timestamp::ZERO, Duration::ZERO, frame);
        let GenericAudioBufferRef::S32(samples) = self.decoder.decode_ref(&packet)? else {
            return Err(Error::DecodeError("Expected signed lossless PCM"));
        };
        let channels = samples.spec().channels().count();
        let frames = samples.frames();
        let length = frames * channels * self.bytes_per_sample;
        let output = pcm
            .get_mut(..length)
            .ok_or(Error::DecodeError("PCM buffer is too small"))?;

        // Symphonia left-aligns FLAC and ALAC precision in each signed 32-bit sample.
        for channel in 0..channels {
            let plane = samples
                .plane(channel)
                .ok_or(Error::DecodeError("Missing PCM channel"))?;
            let destinations = output
                .chunks_exact_mut(self.bytes_per_sample)
                .skip(channel)
                .step_by(channels);
            for (&sample, destination) in plane.iter().zip(destinations) {
                let bytes = sample.to_le_bytes();
                destination.copy_from_slice(&bytes[4 - self.bytes_per_sample..]);
            }
        }
        Ok(length)
    }

    pub fn reset(&mut self) {
        self.decoder.reset();
    }
}

fn alac_bits(cookie: &[u8]) -> Result<u32, Error> {
    if !matches!(cookie.len(), 24 | 48) {
        return Err(Error::DecodeError("Invalid ALAC configuration length"));
    }
    let frames = u32::from_be_bytes(cookie[0..4].try_into().unwrap());
    let bits = u32::from(cookie[5]);
    let rate = u32::from_be_bytes(cookie[20..24].try_into().unwrap());
    if !(1..=65_536).contains(&frames)
        || cookie[4] != 0
        || !matches!(bits, 16 | 20 | 24 | 32)
        || !(1..=8).contains(&cookie[9])
        || !(1..=768_000).contains(&rate)
    {
        return Err(Error::DecodeError("Invalid ALAC configuration"));
    }
    Ok(bits)
}

/// Source properties read from the container, independent of the platform output.
pub struct SourceInfo {
    pub codec: &'static str,
    pub sample_rate: Option<u32>,
    pub bits_per_sample: Option<u32>,
    pub channels: Option<usize>,
    pub lyrics: Option<String>,
    pub replay_gain: ReplayGain,
    pub cue_boundaries_us: Vec<i64>,
}

fn probe(
    source: Box<dyn MediaSource>,
) -> Result<(Box<dyn FormatReader>, u32, AudioCodecParameters), Error> {
    let media = MediaSourceStream::new(source, Default::default());
    let metadata = MetadataOptions::default()
        .limit_tag_bytes(Limit::Maximum(256 * 1024))
        .limit_visual_bytes(Limit::Maximum(0));
    let format = symphonia::default::get_probe().probe(
        &Hint::new(),
        media,
        FormatOptions::default(),
        metadata,
    )?;
    let track = format
        .default_track(TrackType::Audio)
        .ok_or(Error::DecodeError("No audio track found"))?;
    let id = track.id;
    let mut audio = track
        .codec_params
        .as_ref()
        .and_then(|params| params.audio())
        .ok_or(Error::DecodeError("No audio parameters found"))?
        .clone();
    if audio.codec == CODEC_ID_ALAC {
        let cookie = audio
            .extra_data
            .as_deref()
            .ok_or(Error::DecodeError("No ALAC configuration"))?;
        audio.with_bits_per_sample(alac_bits(cookie)?);
    }
    Ok((format, id, audio))
}

pub fn inspect(source: Box<dyn MediaSource>) -> Result<SourceInfo, Error> {
    let (mut format, track, audio) = probe(source)?;
    let codec = symphonia::default::get_codecs()
        .get_audio_decoder(audio.codec)
        .ok_or(Error::Unsupported(
            "Source codec is outside the enabled Symphonia formats",
        ))?
        .codec
        .info
        .short_name;
    let mut lyrics = None;
    let mut replay_gain = ReplayGain::default();
    if let Some(revision) = format.metadata().current() {
        let track_tags = revision
            .per_track
            .iter()
            .filter(|tags| tags.track_id == u64::from(track))
            .flat_map(|tags| &tags.metadata.tags);
        for tag in revision.media.tags.iter().chain(track_tags) {
            match &tag.std {
                Some(StandardTag::Lyrics(text))
                    if text.len() <= 256 * 1024 && !text.trim().is_empty() =>
                {
                    lyrics = Some(text.as_ref().clone());
                }
                Some(StandardTag::ReplayGainTrackGain(text)) => {
                    replay_gain.track_db = parse_gain(text).or(replay_gain.track_db);
                }
                Some(StandardTag::ReplayGainTrackPeak(text)) => {
                    replay_gain.track_peak = parse_peak(text).or(replay_gain.track_peak);
                }
                Some(StandardTag::ReplayGainAlbumGain(text)) => {
                    replay_gain.album_db = parse_gain(text).or(replay_gain.album_db);
                }
                Some(StandardTag::ReplayGainAlbumPeak(text)) => {
                    replay_gain.album_peak = parse_peak(text).or(replay_gain.album_peak);
                }
                _ => {}
            }
        }
    }
    let cue_boundaries_us = if audio.codec == CODEC_ID_FLAC {
        format.chapters().and_then(flac_cues).unwrap_or_default()
    } else {
        Vec::new()
    };
    Ok(SourceInfo {
        codec,
        sample_rate: audio.sample_rate,
        bits_per_sample: audio.bits_per_coded_sample.or(audio.bits_per_sample),
        channels: audio.channels.as_ref().map(|mask| mask.count()),
        lyrics,
        replay_gain,
        cue_boundaries_us,
    })
}

fn flac_cues(group: &ChapterGroup) -> Option<Vec<i64>> {
    let (lead_out, tracks) = group.items.split_last()?;
    if !(2..=99).contains(&tracks.len()) {
        return None;
    }
    let ChapterGroupItem::Chapter(lead_out) = lead_out else {
        return None;
    };
    let mut boundaries = Vec::with_capacity(group.items.len());
    for track in tracks {
        let ChapterGroupItem::Group(indices) = track else {
            return None;
        };
        let index = indices.items.iter().find_map(|entry| match entry {
            ChapterGroupItem::Chapter(chapter)
                if chapter
                    .tags
                    .iter()
                    .any(|tag| matches!(tag.std, Some(StandardTag::CdTrackIndex(1)))) =>
            {
                Some(chapter)
            }
            _ => None,
        })?;
        boundaries.push(i64::try_from(index.start_time.as_micros()).ok()?);
    }
    boundaries.push(i64::try_from(lead_out.start_time.as_micros()).ok()?);
    if boundaries[0] < 0 || boundaries.windows(2).any(|times| times[0] >= times[1]) {
        return None;
    }
    Some(boundaries)
}

/// Portable demux + decoder for file, stream and future platform playback adapters.
/// The PCM buffer preserves the codec's native sample type and is borrowed until the next call.
pub struct TrackDecoder {
    format: Box<dyn FormatReader>,
    decoder: Box<dyn AudioDecoder>,
    track_id: u32,
}

impl TrackDecoder {
    pub fn open(source: Box<dyn MediaSource>) -> Result<Self, Error> {
        let (format, track_id, audio) = probe(source)?;
        let decoder = symphonia::default::get_codecs()
            .make_audio_decoder(&audio, &AudioDecoderOptions::default())?;
        Ok(Self {
            format,
            decoder,
            track_id,
        })
    }

    pub fn read(&mut self) -> Result<Option<(Timestamp, GenericAudioBufferRef<'_>)>, Error> {
        let packet = loop {
            let Some(packet) = self.format.next_packet()? else {
                return Ok(None);
            };
            if packet.track_id == self.track_id {
                break packet;
            }
        };
        Ok(Some((packet.pts, self.decoder.decode(&packet)?)))
    }

    /// The returned seek range lets the platform discard decoded frames before the requested time.
    pub fn seek(&mut self, milliseconds: u64) -> Result<SeekedTo, Error> {
        let result = self.format.seek(
            SeekMode::Accurate,
            SeekTo::Time {
                time: Time::from_millis_u64(milliseconds),
                track_id: Some(self.track_id),
            },
        )?;
        self.decoder.reset();
        Ok(result)
    }
}
