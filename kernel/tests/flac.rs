use blocks_kernel::audio::Flac;

#[test]
fn flac_frame_preserves_stereo_24_bit_samples() {
    let file = include_bytes!("fixtures/pcm24-96khz.flac");
    assert_eq!(&file[..4], b"fLaC");
    let mut frame = 4;
    loop {
        let final_block = file[frame] & 0x80 != 0;
        let length = usize::from(u16::from_be_bytes([file[frame + 2], file[frame + 3]]))
            + (usize::from(file[frame + 1]) << 16);
        frame += length + 4;
        if final_block {
            break;
        }
    }

    let mut decoder = Flac::new(&file[8..42]).unwrap();
    let mut pcm = [0u8; 512 * 4];
    let written = decoder.decode(&file[frame..], &mut pcm).unwrap();
    assert_eq!(written, pcm.len());
    let expected = [-8_388_608_i32, 8_388_607, 0, 1, -1, 256, -256, 65_537];
    for (i, sample) in pcm.chunks_exact(4).enumerate() {
        assert_eq!(
            i32::from_le_bytes(sample.try_into().unwrap()),
            expected[i % expected.len()] << 8,
            "sample {i}"
        );
    }

    assert!(Flac::new(&file[..7]).is_err());
    assert!(decoder.decode(&file[frame..], &mut [0u8; 4]).is_err());
}
