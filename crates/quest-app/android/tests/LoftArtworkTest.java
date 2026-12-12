package org.questjellyfin.player;

import java.awt.image.BufferedImage;
import java.io.File;
import javax.imageio.ImageIO;

public class LoftArtworkTest {
    public static void main(String[] args) throws Exception {
        BufferedImage image = ImageIO.read(new File(args[0]));
        if (image.getWidth() != 2304 || image.getHeight() != 1024 || image.getColorModel().hasAlpha())
            throw new AssertionError("Expected opaque unscaled room atlas");
        for (int[] rect : new int[][] {{1412,4,888,760}, {4,4,1400,504}, {4,516,968,392}, {980,516,424,504}, {4,916,968,104}, {1412,772,888,248}}) {
            int left = rect[0], top = rect[1], w = rect[2], h = rect[3];
            int min = 255, max = 0;
            long error = 0;
            for (int y = -1; y <= h; y++) for (int x = -1; x <= w; x++) {
                int rgb = image.getRGB(left+x, top+y);
                int red = rgb >> 16 & 255;
                min = Math.min(min, red);
                max = Math.max(max, red);
                if (x < 0 || y < 0 || x == w || y == h) {
                    int edge = image.getRGB(left+Math.max(0, Math.min(w-1,x)), top+Math.max(0, Math.min(h-1,y)));
                    for (int shift = 0; shift < 24; shift += 8)
                        error += Math.abs((rgb >> shift & 255) - (edge >> shift & 255));
                }
            }
            // JPEG can perturb replicated border pixels slightly.
            if (error > 6L * (w+h+2) * 5 || max-min < 90)
                throw new AssertionError("Missing contrast or broken filtering gutter");
        }
    }
}
