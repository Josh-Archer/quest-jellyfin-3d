//! A furnished loft assembled from compositor surfaces, without resampling the movie.
use xr_core::spatial::{Quat, ScreenPose, Vec3};

/// Pixel size of drawable-nodpi/loft.jpg, uploaded once per loft session.
pub const LOFT_SIZE: (u32, u32) = (2304, 1024);

pub struct LoftSurface {
    pub pose: ScreenPose,
    pub size: (f32, f32),
    pub rect: (i32, i32, i32, i32),
}
/// The enclosing room comes first, followed by three adjacent sofa faces.
/// This is also compositor order, as quads do not share a depth buffer.
pub fn loft_surfaces(anchor: ScreenPose) -> [LoftSurface; 9] {
    use std::f32::consts::{FRAC_PI_2, PI};
    // Four replicated edge pixels per tile keep filtering inside the material.
    let floor = (1412, 4, 888, 760);
    let window = (4, 4, 1400, 504);
    let wall = (4, 516, 968, 392);
    let ceiling = (980, 516, 424, 504);
    let plinth = (4, 916, 968, 104);
    let upholstery = (1412, 772, 888, 248);
    [
        (
            Vec3::new(0.0, 0.0, 0.0),
            Quat::from_axis_angle(Vec3::UNIT_X, -FRAC_PI_2),
            (14.0, 12.0),
            floor,
        ),
        (
            Vec3::new(0.0, 2.5, -6.0),
            Quat::IDENTITY,
            (14.0, 5.0),
            window,
        ),
        (
            Vec3::new(-7.0, 2.5, 0.0),
            Quat::from_axis_angle(Vec3::UNIT_Y, FRAC_PI_2),
            (12.0, 5.0),
            wall,
        ),
        (
            Vec3::new(7.0, 2.5, 0.0),
            Quat::from_axis_angle(Vec3::UNIT_Y, -FRAC_PI_2),
            (12.0, 5.0),
            wall,
        ),
        (
            Vec3::new(0.0, 2.5, 6.0),
            Quat::from_axis_angle(Vec3::UNIT_Y, PI),
            (14.0, 5.0),
            wall,
        ),
        (
            Vec3::new(0.0, 5.0, 0.0),
            Quat::from_axis_angle(Vec3::UNIT_X, FRAC_PI_2),
            (14.0, 12.0),
            ceiling,
        ),
        (
            Vec3::new(0.0, 0.23, 1.1),
            Quat::from_axis_angle(Vec3::UNIT_Y, PI),
            (3.2, 0.46),
            plinth,
        ),
        (
            Vec3::new(0.0, 0.46, 1.6),
            Quat::from_axis_angle(Vec3::UNIT_X, -FRAC_PI_2),
            (3.2, 1.0),
            upholstery,
        ),
        (
            Vec3::new(0.0, 0.96, 2.1),
            Quat::from_axis_angle(Vec3::UNIT_Y, PI),
            (3.2, 1.0),
            upholstery,
        ),
    ]
    .map(|(position, orientation, size, rect)| LoftSurface {
        pose: ScreenPose::new(
            anchor.position + anchor.orientation.rotate_vec(position),
            anchor.orientation * orientation,
        ),
        size,
        rect,
    })
}

/// Reserve all actual foreground layers first, including subtitles and both
/// cursors. Reject a whole quad only when its furthest corner is behind both
/// eyes, with a small margin for head movement between prediction and display.
pub fn visible_loft(
    surfaces: &[LoftSurface; 9],
    head: ScreenPose,
    foreground: usize,
) -> impl Iterator<Item = &LoftSurface> {
    let budget = 16usize.saturating_sub(foreground);
    let forward = head.orientation.rotate_vec(-Vec3::UNIT_Z);
    let mut visible = surfaces.each_ref().map(|surface| {
        let depth = forward.dot(surface.pose.position - head.position);
        let extent = |axis, size: f32| {
            forward.dot(surface.pose.orientation.rotate_vec(axis)).abs() * size * 0.5
        };
        depth + extent(Vec3::UNIT_X, surface.size.0) + extent(Vec3::UNIT_Y, surface.size.1) > -0.15
    });
    // Under pressure from screen tools, never submit a partial piece of
    // furniture. Preserve the enclosure and discard the least visible wall last.
    if visible.iter().filter(|&&v| v).count() > budget {
        visible[6..].fill(false);
        let facing =
            |i: usize| forward.dot((surfaces[i].pose.position - head.position).normalize());
        while visible.iter().filter(|&&v| v).count() > budget {
            let Some(i) = (0..6)
                .filter(|&i| visible[i])
                .min_by(|&a, &b| facing(a).total_cmp(&facing(b)))
            else {
                break;
            };
            visible[i] = false;
        }
    }
    surfaces
        .iter()
        .zip(visible)
        .filter_map(|(surface, show)| show.then_some(surface))
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn loft_tiles_are_padded_and_anchored() {
        let anchor = ScreenPose::new(Vec3::new(2.0, 0.0, 3.0), Quat::IDENTITY);
        let surfaces = loft_surfaces(anchor);
        assert_eq!(surfaces[0].pose.position, anchor.position);
        assert!(
            (surfaces[0].pose.orientation.rotate_vec(Vec3::UNIT_Z) - Vec3::UNIT_Y).length() < 1e-5
        );
        for surface in &surfaces {
            assert!(surface.size.0 > 0.0 && surface.size.1 > 0.0);
            let (x, y, w, h) = surface.rect;
            assert!(x >= 4 && y >= 4 && w > 0 && h > 0);
            assert!(x + w + 4 <= LOFT_SIZE.0 as i32 && y + h + 4 <= LOFT_SIZE.1 as i32);
            for other in &surfaces {
                let (a, b, width, height) = other.rect;
                if surface.rect != other.rect {
                    assert!(
                        x + w + 8 <= a
                            || x >= a + width + 8
                            || y + h + 8 <= b
                            || y >= b + height + 8
                    );
                }
            }
        }
        let unique = surfaces
            .map(|s| s.rect)
            .into_iter()
            .collect::<std::collections::HashSet<_>>();
        assert_eq!(unique.len(), 6);
    }

    #[test]
    fn loft_is_closed_and_the_sofa_reaches_the_floor() {
        let surfaces = loft_surfaces(ScreenPose::new(Vec3::ZERO, Quat::IDENTITY));
        let viewer = Vec3::new(0.0, 1.56, 0.0);
        for s in &surfaces {
            assert!(
                s.pose
                    .orientation
                    .rotate_vec(Vec3::UNIT_Z)
                    .dot(viewer - s.pose.position)
                    > 0.0
            );
        }
        let base = &surfaces[6];
        let seat = &surfaces[7];
        assert_eq!(base.pose.position.y - 0.5 * base.size.1, 0.0);
        assert_eq!(
            base.pose.position.y + 0.5 * base.size.1,
            seat.pose.position.y
        );
        assert_eq!(
            base.pose.position.z,
            seat.pose.position.z - 0.5 * seat.size.1
        );
        let front = ScreenPose::new(viewer, Quat::IDENTITY);
        let back = ScreenPose::new(
            viewer,
            Quat::from_axis_angle(Vec3::UNIT_Y, std::f32::consts::PI),
        );
        assert_eq!(visible_loft(&surfaces, front, 2).count(), 5);
        assert_eq!(visible_loft(&surfaces, back, 2).count(), 8);
    }

    #[test]
    fn all_headings_reserve_video_subtitles_controls_handles_and_two_cursors() {
        let anchor = ScreenPose::new(
            Vec3::new(-2.0, 0.0, 5.0),
            Quat::from_axis_angle(Vec3::UNIT_Y, 0.7),
        );
        let surfaces = loft_surfaces(anchor);
        for yaw in (0..360).step_by(10) {
            for pitch in (-90..=90).step_by(15) {
                let orientation = Quat::from_axis_angle(Vec3::UNIT_Y, (yaw as f32).to_radians())
                    * Quat::from_axis_angle(Vec3::UNIT_X, (pitch as f32).to_radians());
                let head =
                    ScreenPose::new(anchor.position + Vec3::new(0.3, 1.56, 0.2), orientation);
                for foreground in 2..=16 {
                    let count = visible_loft(&surfaces, head, foreground).count();
                    assert!(count + foreground <= 16);
                    if foreground <= 2 + 1 + 1 + 5 + 2 {
                        assert!(count >= 3);
                    }
                }
            }
        }
    }
}
