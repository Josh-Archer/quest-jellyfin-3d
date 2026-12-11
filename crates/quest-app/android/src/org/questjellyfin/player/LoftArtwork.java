package org.questjellyfin.player;

/** Baked once per loft swapchain. Rectangles match environment.rs, with a
 * one-texel duplicate border for linear filtering next to transparent artwork. */
final class LoftArtwork {
    private interface Material { int sample(int x, int y); }

    static byte[] pixels() {
        byte[] rgba = new byte[512 * 256 * 4];
        paint(rgba, 1, 1, 214, 186, LoftArtwork::oak);
        paint(rgba, 218, 1, 274, 104, LoftArtwork::windowWall);
        paint(rgba, 218, 108, 291, 81, LoftArtwork::sideWall);
        paint(rgba, 258, 193, 252, 62, LoftArtwork::cushion);
        return rgba;
    }

    private static void paint(byte[] rgba, int left, int top, int w, int h, Material material) {
        for (int y = -1; y <= h; y++) {
            for (int x = -1; x <= w; x++) {
                int rgb = material.sample(Math.max(0, Math.min(w-1, x)), Math.max(0, Math.min(h-1, y)));
                int at = ((top+y) * 512 + left+x) * 4;
                rgba[at] = (byte)(rgb >> 16);
                rgba[at+1] = (byte)(rgb >> 8);
                rgba[at+2] = (byte)rgb;
                rgba[at+3] = (byte)255;
            }
        }
    }

    private static int rgb(int r, int g, int b) {
        return (r << 16) | (g << 8) | b;
    }

    // Stable grain and lit windows, independent of frame count and wall clock.
    private static int noise(int x, int y) {
        int v = x * 0x9E3779B9 + y * 0x6C8E9CF5;
        v = (v ^ (v >>> 16)) * 0x7FEB352D;
        return (v ^ (v >>> 15)) & 255;
    }

    private static int oak(int x, int y) {
        int row = y / 4;
        int joint = x + noise(17, row) % 46;
        int grain = noise(x / 9, y) % 5 + noise(x, y) % 3;
        int tone = noise(joint / 46, row) % 11 + grain;
        if (y % 4 == 0 || joint % 46 == 0) tone -= 11;
        // Window light falls away from the glass. Ground the sofa at z = +1.6 m.
        int sky = Math.max(0, 100-y) * Math.max(0, 85-Math.abs(x-107)) / 440;
        int shade = Math.max(0, 10 - Math.max(Math.abs(x-107)-21, Math.abs(y-118)-6));
        tone -= Math.max(0, 9-Math.min(Math.min(x,213-x), Math.min(y,185-y))) + shade;
        return rgb(55+tone+sky/2, 40+tone*3/4+sky, 32+tone/2+sky);
    }

    private static int windowWall(int x, int y) {
        if (y >= 99) return y == 99 ? 0x493a32 : 0x201b1b;
        if (x < 36 || x > 237 || y < 12 || y > 85) {
            int brick = x + (y / 5 % 2) * 8;
            int light = Math.min(16, Math.min(x, 273-x)) - 12;
            int tone = light + noise(brick / 16, y / 5) % 10 + noise(x, y) % 5;
            if (brick % 16 == 0 || y % 5 == 0) tone -= 9;
            if (y == 86 && x >= 33 && x <= 240) return 0x674937;
            return rgb(60+tone, 44+tone, 38+tone);
        }
        if (x < 40 || x > 233 || y < 16 || y > 81) return y == 82 ? 0x54433a : 0x15171b;
        int u = x-40, v = y-16;
        if (u % 32 < 2 || v == 17 || v == 18) return 0x16191e;
        if (u % 32 == 2 || v == 19) return 0x363b44;
        // Three depths of skyline against a low, warm band of twilight.
        for (int depth = 0; depth < 3; depth++) {
            int width = 13 - 4 * depth;
            int block = (u + 7*depth) / width;
            int roof = 43 - depth * 6 + noise(block, depth) % 22;
            if (v < roof) continue;
            int base = 17 + depth * 11 + noise(block, 20+depth) % 7;
            if (u % 3 == 0 && v % 3 == 1 && v > roof+1 && noise(u, v) < 47) {
                return (noise(v, u) & 3) == 0 ? 0x65798c : 0xb28a57;
            }
            return rgb(base, base+6, base+16);
        }
        int haze = Math.min(v, 44);
        return rgb(28+haze*2, 43+haze, 70+haze/2);
    }

    private static int sideWall(int x, int y) {
        if (y > 76) return y == 77 ? 0x493a32 : 0x201b1b;
        int bay = x % 58;
        int warm = Math.max(0, 29 - Math.abs(bay-29)) * Math.max(0, 49-y) / 43;
        if (y == 8 && bay > 16 && bay < 42) return 0xd7ac78;
        if (bay < 10 || bay >= 48 || y < 8 || y > 67) {
            int wood = noise(x, y/8) % 6 + (x % 4 == 0 ? -14 : 0);
            return rgb(50+wood+warm, 35+wood+warm/2, 27+wood+warm/4);
        }
        int felt = noise(x,y) % 5 - (bay == 10 || bay == 47 || y == 67 ? 9 : 0);
        return rgb(29+felt+warm, 30+felt+warm*2/3, 34+felt+warm/3);
    }

    private static int cushion(int x, int y) {
        int u = x % 84;
        int edge = Math.min(Math.min(u,83-u), Math.min(y,61-y));
        int weave = noise(x,y) % 6 + ((x+y) & 1) * 2;
        int loft = Math.min(10, edge) * 2 + (61-y)/6;
        if (edge == 3) loft += 7;
        if (edge == 5 && (x+y) % 3 == 0) loft += 10;
        int value = 18 + loft + weave;
        return rgb(value-5, value+2, value+9);
    }
}
