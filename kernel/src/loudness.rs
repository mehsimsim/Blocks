#[derive(Debug, Default, PartialEq)]
pub struct ReplayGain {
    pub track_db: Option<f32>,
    pub track_peak: Option<f32>,
    pub album_db: Option<f32>,
    pub album_peak: Option<f32>,
}

impl ReplayGain {
    /// Computes a tag gain with peak protection when the file supplied a valid peak.
    /// Android's software volume only attenuates, so its adapter uses a ceiling of 0 dB.
    pub fn adjustment_db(&self, album: bool, ceiling_db: f32) -> Option<f32> {
        let (tag, peak) = if album && self.album_db.is_some() {
            (self.album_db, self.album_peak)
        } else {
            (self.track_db, self.track_peak)
        };
        let gain = tag?.min(ceiling_db);
        Some(match peak {
            Some(peak) => gain.min(-20.0 * peak.log10()),
            None => gain,
        })
    }
}

pub(crate) fn parse_gain(raw: &str) -> Option<f32> {
    let normalized = raw.trim().to_ascii_lowercase();
    let value = normalized.strip_suffix("db").unwrap_or(&normalized).trim();
    let db = value.parse::<f32>().ok()?;
    (-48.0..=24.0).contains(&db).then_some(db)
}

pub(crate) fn parse_peak(raw: &str) -> Option<f32> {
    let peak = raw.trim().parse::<f32>().ok()?;
    (peak > 0.0 && peak <= 64.0).then_some(peak)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn rejects_unbounded_or_nonfinite_metadata() {
        assert_eq!(parse_gain(" +2.25 dB "), Some(2.25));
        assert_eq!(parse_gain(" -9.10 DB "), Some(-9.1));
        for value in ["", "NaN", "Infinity", "72 dB", "-99 dB", "-9 cents"] {
            assert_eq!(parse_gain(value), None);
        }
        for value in ["", "inf", "0", "-1", "99"] {
            assert_eq!(parse_peak(value), None);
        }
    }

    #[test]
    fn falls_back_to_track_and_protects_peak() {
        let mut tags = ReplayGain {
            track_db: Some(-5.0),
            track_peak: Some(2.0),
            ..Default::default()
        };
        assert!((tags.adjustment_db(true, 0.0).unwrap() + 6.0206).abs() < 0.001);
        tags.album_db = Some(3.0);
        tags.album_peak = Some(0.5);
        assert_eq!(tags.adjustment_db(true, 0.0), Some(0.0));
        assert_eq!(tags.adjustment_db(true, 6.0), Some(3.0));
    }
}
