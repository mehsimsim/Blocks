pub const MAX_DOWNLOAD_BYTES: u64 = 8 * 1024 * 1024 * 1024;

#[derive(Debug, PartialEq, Eq)]
pub struct ResponsePlan {
    pub offset: u64,
    pub body_bytes: Option<u64>,
    pub total_bytes: Option<u64>,
}

/// Validates the response geometry after the transport checked its representation validator.
pub fn response_plan(
    status: u16,
    content_range: &str,
    content_length: Option<u64>,
    requested_offset: u64,
    previous_total: Option<u64>,
) -> Option<ResponsePlan> {
    match status {
        200 if content_range.is_empty()
            && content_length.is_none_or(|n| n <= MAX_DOWNLOAD_BYTES) =>
        {
            Some(ResponsePlan {
                offset: 0,
                body_bytes: content_length,
                total_bytes: content_length,
            })
        }
        206 if requested_offset > 0 => {
            let (bounds, total) = content_range.strip_prefix("bytes ")?.split_once('/')?;
            let (start, end) = bounds.split_once('-')?;
            let start = number(start)?;
            let end = number(end)?;
            let total = number(total)?;
            if start != requested_offset
                || start > end
                || end >= total
                || total > MAX_DOWNLOAD_BYTES
                || previous_total.is_some_and(|expected| total != expected)
            {
                return None;
            }
            let body_bytes = end - start + 1;
            if content_length.is_some_and(|length| length != body_bytes) {
                return None;
            }
            Some(ResponsePlan {
                offset: start,
                body_bytes: Some(body_bytes),
                total_bytes: Some(total),
            })
        }
        _ => None,
    }
}

fn number(value: &str) -> Option<u64> {
    if value.is_empty() || !value.bytes().all(|byte| byte.is_ascii_digit()) {
        return None;
    }
    value.parse().ok()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn resumes_only_matching_ranges_and_lengths() {
        assert_eq!(
            response_plan(206, "bytes 40-59/100", Some(20), 40, Some(100)),
            Some(ResponsePlan {
                offset: 40,
                body_bytes: Some(20),
                total_bytes: Some(100),
            })
        );
        assert_eq!(response_plan(206, "bytes 0-59/100", None, 40, None), None);
        assert_eq!(response_plan(206, "bytes 40-100/100", None, 40, None), None);
        assert_eq!(
            response_plan(206, "bytes 40-59/100", Some(21), 40, None),
            None
        );
        assert_eq!(
            response_plan(206, "bytes 40-59/100", None, 40, Some(120)),
            None
        );
        assert_eq!(response_plan(206, "bytes 40-59/*", None, 40, None), None);
    }

    #[test]
    fn full_response_restarts_and_ignores_old_representation_length() {
        assert_eq!(
            response_plan(200, "", Some(63), 40, Some(100)),
            Some(ResponsePlan {
                offset: 0,
                body_bytes: Some(63),
                total_bytes: Some(63),
            })
        );
        assert_eq!(
            response_plan(200, "", Some(MAX_DOWNLOAD_BYTES + 1), 0, None),
            None
        );
        assert_eq!(response_plan(416, "bytes */63", None, 63, Some(63)), None);
    }
}
