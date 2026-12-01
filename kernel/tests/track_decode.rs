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
