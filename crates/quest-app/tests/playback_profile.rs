use jellyfin_client::{DeviceProfile, DirectPlayDecision};
use quest_app::playback_profile::{evaluate_direct_play, quest_device_profile};
use serde_json::{json, Value};

fn item(codec: &str, width: i32, height: i32, fps: f64) -> jellyfin_client::BaseItem {
    serde_json::from_value(json!({
        "Id": "cap-test",
        "Name": "Cap test",
        "Container": "mkv",
        "MediaStreams": [{
            "Type": "Video",
            "Codec": codec,
            "Width": width,
            "Height": height,
            "RealFrameRate": fps
        }]
    }))
    .unwrap()
}

fn profile_json() -> Value {
    serde_json::to_value(quest_device_profile()).unwrap()
}

#[test]
fn quest_device_profile_advertises_jellyfin_codec_limits() {
    let profile = profile_json();
    assert_eq!(profile["Name"], "Meta Quest 3");
    assert_eq!(profile["DirectPlayProfiles"][0]["Type"], "Video");
    assert_eq!(
        profile["DirectPlayProfiles"][0]["VideoCodec"],
        "hevc,h265,av1,avc,h264,vp9"
    );
    for codec in ["hevc", "av1"] {
        let limits = profile["CodecProfiles"]
            .as_array()
            .unwrap()
            .iter()
            .find(|entry| entry["Codec"] == codec)
            .unwrap();
        assert_eq!(limits["Conditions"][0]["Value"], "8192");
        assert_eq!(limits["Conditions"][1]["Value"], "4320");
        assert_eq!(limits["Conditions"][2]["Property"], "VideoFramerate");
        assert_eq!(limits["Conditions"][2]["Value"], "30");
    }
    let h264 = profile["CodecProfiles"]
        .as_array()
        .unwrap()
        .iter()
        .find(|entry| entry["Codec"] == "h264")
        .unwrap();
    assert_eq!(h264["Conditions"][0]["Value"], "4096");
    assert_eq!(h264["Conditions"][1]["Value"], "4096");
    assert_eq!(h264["Conditions"][2]["Value"], "60");
    let _: DeviceProfile = serde_json::from_value(profile).unwrap();
}

#[test]
fn public_evaluate_enforces_8k30_and_h264_60_caps() {
    // Exercises jellyfin-client 0.1.2 caps through the app's public evaluate path.
    let profile = quest_device_profile();
    for codec in ["hevc", "av1"] {
        match evaluate_direct_play(&profile, &item(codec, 7680, 4320, 30.1)) {
            DirectPlayDecision::TranscodeRequired { reason } => {
                assert!(reason.contains("8K30 hardware cap"), "{reason}");
            }
            other => panic!("Expected 8K30 transcode decision, got {other:?}"),
        }
        assert_eq!(
            evaluate_direct_play(&profile, &item(codec, 7680, 4320, 30.0)),
            DirectPlayDecision::DirectPlay
        );
    }
    match evaluate_direct_play(&profile, &item("h264", 1920, 1080, 60.1)) {
        DirectPlayDecision::TranscodeRequired { reason } => {
            assert!(reason.contains("H.264 60fps hardware cap"), "{reason}");
        }
        other => panic!("Expected H.264 transcode decision, got {other:?}"),
    }
    assert_eq!(
        evaluate_direct_play(&profile, &item("h264", 1920, 1080, 60.0)),
        DirectPlayDecision::DirectPlay
    );
}

#[test]
fn measured_hardware_tier_preserves_8k60_hevc_without_widening_other_caps() {
    use quest_app::playback_profile::{evaluate_for_decoder, profile_for_decoder};
    let measured = profile_for_decoder(true);
    let hevc = item("hevc", 7680, 3840, 60.0);
    assert_eq!(
        evaluate_for_decoder(&measured, &hevc, true),
        DirectPlayDecision::DirectPlay
    );
    assert!(matches!(
        evaluate_for_decoder(&measured, &hevc, false),
        DirectPlayDecision::TranscodeRequired { .. }
    ));
    for unsupported in [
        item("hevc", 8192, 4320, 60.0),
        item("hevc", 7680, 4320, 60.1),
        item("av1", 7680, 3840, 60.0),
    ] {
        assert!(matches!(
            evaluate_for_decoder(&measured, &unsupported, true),
            DirectPlayDecision::TranscodeRequired { .. }
        ));
    }
}

fn hevc_limit(profile: &DeviceProfile, property: &str) -> String {
    profile
        .codec_profiles
        .iter()
        .find(|codec| codec.codec == "hevc")
        .and_then(|codec| codec.conditions.iter().find(|c| c.property == property))
        .map(|c| c.value.clone())
        .unwrap()
}

#[test]
fn wide_8192_sources_keep_the_base_hevc_profile_on_an_8k60_decoder() {
    use quest_app::playback_profile::{evaluate_for_decoder, profile_for_source};
    // 8192x4096@30 is the common VR180/VR360 master size. The 8K60 tier caps width at
    // 7680, so advertising it would make Jellyfin transcode a source the decoder plays.
    let wide = item("hevc", 8192, 4096, 30.0);
    let advertised = profile_for_source(true, &wide);
    assert_eq!(advertised, quest_device_profile());
    assert_eq!(hevc_limit(&advertised, "Width"), "8192");
    assert_eq!(hevc_limit(&advertised, "VideoFramerate"), "30");
    assert_eq!(
        evaluate_for_decoder(&advertised, &wide, true),
        DirectPlayDecision::DirectPlay
    );

    // Sources inside 7680x4320 still get the measured 60fps tier.
    let uhd8k60 = item("hevc", 7680, 4320, 60.0);
    let advertised = profile_for_source(true, &uhd8k60);
    assert_eq!(hevc_limit(&advertised, "Width"), "7680");
    assert_eq!(hevc_limit(&advertised, "VideoFramerate"), "60");
    assert_eq!(
        evaluate_for_decoder(&advertised, &uhd8k60, true),
        DirectPlayDecision::DirectPlay
    );

    // Without the measured decoder, or without known dimensions, stay on the base profile.
    assert_eq!(profile_for_source(false, &uhd8k60), quest_device_profile());
    let unknown: jellyfin_client::BaseItem =
        serde_json::from_value(json!({"Id": "x", "Name": "x"})).unwrap();
    assert_eq!(profile_for_source(true, &unknown), quest_device_profile());
}
