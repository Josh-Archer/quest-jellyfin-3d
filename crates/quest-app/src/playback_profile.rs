//! Quest 3 playback capability adjustments layered over `jellyfin-client`.
//!
//! The registry crate owns the shared Jellyfin models and Quest decode caps
//! (8K30 HEVC/AV1, H.264 60fps). This module keeps the optional measured-
//! hardware 8K60 override so a verified headset decoder can widen the HEVC tier.

use jellyfin_client::{
    evaluate_direct_play as evaluate_base, quest_device_profile as base_profile, BaseItem,
    DeviceProfile, DirectPlayDecision, MediaStreamType,
};

/// Returns the Quest 3 profile published by `jellyfin-client`.
pub fn quest_device_profile() -> DeviceProfile {
    base_profile()
}

fn set_limit(conditions: &mut [jellyfin_client::ProfileCondition], property: &str, value: &str) {
    if let Some(condition) = conditions
        .iter_mut()
        .find(|condition| condition.property == property)
    {
        condition.value = value.to_owned();
    }
}

/// Delegates to the shared Quest evaluator in `jellyfin-client`.
pub fn evaluate_direct_play(profile: &DeviceProfile, item: &BaseItem) -> DirectPlayDecision {
    evaluate_base(profile, item)
}

/// Use only the capability reported by a non-secure hardware decoder on this headset.
///
/// The returned profile caps HEVC at 7680 wide for every frame rate, so it must only be
/// sent for sources that fit that tier. Use [`profile_for_source`] when the item is known.
pub fn profile_for_decoder(hevc_8k60: bool) -> DeviceProfile {
    let mut profile = quest_device_profile();
    if hevc_8k60 {
        for codec in &mut profile.codec_profiles {
            if codec.codec == "hevc" {
                set_limit(&mut codec.conditions, "Width", "7680");
                set_limit(&mut codec.conditions, "VideoFramerate", "60");
            }
        }
    }
    profile
}

/// Picks the profile to advertise to Jellyfin for one item.
///
/// `jellyfin-client` profiles have no conditional (ApplyConditions) codec limits, so the
/// 8K60 tier is only advertised when the item's video fits 7680x4320. Wider sources such as
/// 8192x4096 VR masters keep the base 8192x4320@30 profile and still direct-play at 30fps.
pub fn profile_for_source(hevc_8k60: bool, item: &BaseItem) -> DeviceProfile {
    let fits_8k60_tier = item.video_stream().is_some_and(|video| {
        video.width.is_some_and(|w| w > 0 && w <= 7680)
            && video.height.is_some_and(|h| h > 0 && h <= 4320)
    });
    profile_for_decoder(hevc_8k60 && fits_8k60_tier)
}

pub fn evaluate_for_decoder(
    profile: &DeviceProfile,
    item: &BaseItem,
    hevc_8k60: bool,
) -> DirectPlayDecision {
    let Some(video) = item.video_stream() else {
        return evaluate_direct_play(profile, item);
    };
    let rate = video
        .real_frame_rate
        .or(video.average_frame_rate)
        .unwrap_or(0.0);
    let proven = hevc_8k60
        && matches!(video.codec.as_deref(), Some("hevc" | "h265"))
        && video.width.is_some_and(|w| w > 0 && w <= 7680)
        && video.height.is_some_and(|h| h > 0 && h <= 4320)
        && rate > 0.0
        && rate <= 60.0;
    if proven {
        // The shared evaluator keeps a fixed 8K30 check. Preserve every other rule
        // while using the real decoder's higher frame-rate tier for this exact source.
        let mut conservative = item.clone();
        for stream in &mut conservative.media_streams {
            if stream.stream_type == Some(MediaStreamType::Video) {
                stream.real_frame_rate = Some(30.0);
                stream.average_frame_rate = Some(30.0);
            }
        }
        return evaluate_direct_play(profile, &conservative);
    }
    evaluate_direct_play(profile, item)
}
