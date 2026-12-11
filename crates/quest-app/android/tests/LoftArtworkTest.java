package org.questjellyfin.player;

import java.util.Arrays;

public class LoftArtworkTest {
    public static void main(String[] args) {
        byte[] pixels = LoftArtwork.pixels();
        if (pixels.length != 512 * 256 * 4 || !Arrays.equals(pixels, LoftArtwork.pixels()))
            throw new AssertionError("Unstable room atlas");
        boolean[] painted = new boolean[512 * 256];
        for (int[] rect : new int[][] {{1,1,214,186}, {218,1,274,104}, {218,108,291,81}, {258,193,252,62}}) {
            int left = rect[0], top = rect[1], w = rect[2], h = rect[3];
            int min = 255, max = 0;
            for (int y = -1; y <= h; y++) for (int x = -1; x <= w; x++) {
                int index = (top+y)*512 + left+x;
                int nearest = (top+Math.max(0, Math.min(h-1,y)))*512 + left+Math.max(0, Math.min(w-1,x));
                if (painted[index] || pixels[4*index+3] != -1) throw new AssertionError("Missing or overlapping paint");
                for (int i=0; i<4; i++) if (pixels[4*index+i] != pixels[4*nearest+i])
                    throw new AssertionError("Texture bleed at edge");
                painted[index] = true;
                min = Math.min(min, pixels[4*index] & 255);
                max = Math.max(max, pixels[4*index] & 255);
            }
            if (max-min < 25) throw new AssertionError("Missing material contrast");
        }
        for (int i=0; i<painted.length; i++) if (!painted[i] && pixels[4*i+3] != 0)
            throw new AssertionError("Room paint leaked outside reserved regions");
    }
}
