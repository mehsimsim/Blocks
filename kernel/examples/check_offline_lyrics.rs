use blocks_kernel::module_host::{lyrics, Error, Lyrics, Track, MAX_COMPONENT};

fn main() -> Result<(), String> {
    let path = std::env::args_os()
        .nth(1)
        .ok_or("Pass the SDK example’s Wasm component path.")?;
    let bytes = std::fs::read(path).map_err(|error| error.to_string())?;
    let track = |title| Track {
        title,
        artist: "Example Artist",
        album: "",
        duration_ms: Some(180_000),
    };
    let result =
        lyrics(&bytes, "lyrics", track("Night Drive")).map_err(|error| format!("{error:?}"))?;
    assert!(matches!(result, Some(Lyrics::Plain { plain }) if plain.contains("Streetlights")));
    assert!(lyrics(&bytes, "lyrics", track("Another Song"))
        .unwrap()
        .is_none());
    assert!(lyrics(&bytes, "other", track("Night Drive"))
        .unwrap()
        .is_none());
    assert!(matches!(
        lyrics(b"invalid", "lyrics", track("Night Drive")),
        Err(Error::Runtime)
    ));
    assert!(matches!(
        lyrics(&vec![0; MAX_COMPONENT + 1], "lyrics", track("Night Drive")),
        Err(Error::Input)
    ));
    println!("Offline lyrics component and rejection checks passed.");
    Ok(())
}
