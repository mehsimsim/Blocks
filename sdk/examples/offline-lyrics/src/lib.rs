wit_bindgen::generate!({
    path: "../../blocks.wit",
    world: "block",
});

use blocks::plugin::types::{
    ErrorCode, Failure, LyricText, LyricVersion, LyricsResult, Request, Response,
};
use exports::blocks::plugin::implementation::Guest;

struct Demo;

impl Guest for Demo {
    fn dispatch(endpoint: String, request: Request) -> Result<Response, Failure> {
        let Request::Lyrics(query) = request else {
            return Err(failure(ErrorCode::Unsupported));
        };
        if endpoint != "lyrics"
            || query.metadata.title != "Night Drive"
            || query.metadata.artists != ["Example Artist"]
        {
            return Err(failure(ErrorCode::Missing));
        }
        Ok(Response::Lyrics(LyricsResult {
            original: LyricVersion {
                language: Some("en".into()),
                content: LyricText::Plain("Streetlights on the window\nOne more mile to go".into()),
            },
            translations: Vec::new(),
        }))
    }
}

fn failure(code: ErrorCode) -> Failure {
    Failure {
        code,
        retry_after_ms: None,
        message: None,
    }
}

export!(Demo);
