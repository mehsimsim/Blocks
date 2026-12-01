use std::fs::File;
use std::path::Path;

use blocks_kernel::audio::{inspect, TrackDecoder};
use symphonia::core::audio::{Audio, GenericAudioBufferRef};

#[test]
fn portable_lossless_tracks_preserve_source_precision() {
    for filename in ["pcm24-96khz.flac", "pcm24-96khz.m4a"] {
        let path = Path::new(env!("CARGO_MANIFEST_DIR"))
            .join("tests/fixtures")
            .join(filename);
        let source = || Box::new(File::open(&path).unwrap());
        let info = inspect(source()).unwrap();
        assert_eq!(info.sample_rate, Some(96_000), "{filename}");
        assert_eq!(info.bits_per_sample, Some(24), "{filename}");
        assert_eq!(info.channels, Some(2), "{filename}");

        let mut decoder = TrackDecoder::open(source()).unwrap();
        let mut count = 0;
        let expected = [-8_388_608_i32, 8_388_607, 0, 1, -1, 256, -256, 65_537];
        while let Some((_, buffer)) = decoder.read().unwrap() {
            let GenericAudioBufferRef::S32(samples) = buffer else {
                panic!("{filename} did not produce signed 32-bit samples");
            };
            let left = samples.plane(0).unwrap();
            let right = samples.plane(1).unwrap();
            for (&a, &b) in left.iter().zip(right) {
                assert_eq!(a, expected[count % expected.len()] << 8, "{filename}");
                assert_eq!(b, expected[(count + 1) % expected.len()] << 8, "{filename}");
                count += 2;
            }
        }
        assert_eq!(count, 512, "{filename}");
    }
}

#[test]
fn flac_inspection_reads_replay_gain_metadata() {
    let source = include_bytes!("fixtures/pcm24-96khz.flac");
    let comments = [
        "REPLAYGAIN_TRACK_GAIN=-3.5 dB",
        "REPLAYGAIN_TRACK_PEAK=1.25",
        "REPLAYGAIN_ALBUM_GAIN=-7.25 dB",
        "REPLAYGAIN_ALBUM_PEAK=0.9",
    ];
    let mut tags = vec![0, 0, 0, 0]; // Empty Vorbis vendor string.
    tags.extend_from_slice(&(comments.len() as u32).to_le_bytes());
    for comment in comments {
        tags.extend_from_slice(&(comment.len() as u32).to_le_bytes());
        tags.extend_from_slice(comment.as_bytes());
    }
    let mut file = source[..42].to_vec(); // Marker and STREAMINFO.
    file.push(0x84); // Last metadata block, Vorbis comments.
    file.extend_from_slice(&(tags.len() as u32).to_be_bytes()[1..]);
    file.extend_from_slice(&tags);
    file.extend_from_slice(&source[90..]); // Original audio frames.
    let info = inspect(Box::new(std::io::Cursor::new(file))).unwrap();
    assert_eq!(info.replay_gain.track_db, Some(-3.5));
    assert_eq!(info.replay_gain.track_peak, Some(1.25));
    assert_eq!(info.replay_gain.adjustment_db(false, 0.0), Some(-3.5));
    assert_eq!(info.replay_gain.adjustment_db(true, 0.0), Some(-7.25));
}

#[test]
fn flac_inspection_reads_embedded_cue_boundaries() {
    let source = include_bytes!("fixtures/pcm24-96khz.flac");
    let mut cue = vec![0; 395]; // Catalog, lead-in, flags and reserved bytes.
    cue.push(3);
    for (number, offset, indices) in [(1, 0_u64, 1), (2, 128_u64, 1), (255, 256_u64, 0)] {
        cue.extend_from_slice(&offset.to_be_bytes());
        cue.push(number);
        cue.extend_from_slice(&[0; 26]); // ISRC, flags and reserved bytes.
        cue.push(indices);
        if indices > 0 {
            cue.extend_from_slice(&[0; 8]); // This index starts at the track offset.
            cue.extend_from_slice(&[1, 0, 0, 0]);
        }
    }
    let mut file = source[..42].to_vec();
    file.push(0x85);
    file.extend_from_slice(&(cue.len() as u32).to_be_bytes()[1..]);
    file.extend_from_slice(&cue);
    file.extend_from_slice(&source[90..]);
    let info = inspect(Box::new(std::io::Cursor::new(file))).unwrap();
    assert_eq!(info.cue_boundaries_us, vec![0, 1_333, 2_666]);
}
