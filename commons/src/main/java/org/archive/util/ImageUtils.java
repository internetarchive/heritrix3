/*
 *  This file is part of the Heritrix web crawler (crawler.archive.org).
 *
 *  Licensed to the Internet Archive (IA) by one or more individual
 *  contributors.
 *
 *  The IA licenses this file to You under the Apache License, Version 2.0
 *  (the "License"); you may not use this file except in compliance with
 *  the License.  You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.archive.util;

import java.awt.image.BufferedImage;

public class ImageUtils {
    private static final int[] SRGB_TO_LINEAR = new int[256];
    private static final byte[] LINEAR_TO_SRGB = new byte[65536];

    static {
        for (int i = 0; i < SRGB_TO_LINEAR.length; i++) {
            double c = i / 255.0;
            double linear = c <= 0.04045 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
            SRGB_TO_LINEAR[i] = (int) Math.round(linear * 65535);
        }
        for (int i = 0; i < LINEAR_TO_SRGB.length; i++) {
            double linear = i / 65535.0;
            double c = linear <= 0.0031308 ? linear * 12.92
                    : 1.055 * Math.pow(linear, 1 / 2.4) - 0.055;
            LINEAR_TO_SRGB[i] = (byte) Math.round(c * 255);
        }
    }

    /**
     * Scales an image down by averaging each block of pixels. The average is taken in linear
     * light, as averaging sRGB values directly would make fine detail such as text too dark.
     */
    public static BufferedImage scaleDown(BufferedImage source, int width, int height) {
        int sourceWidth = source.getWidth();
        int sourceHeight = source.getHeight();
        var scaled = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < height; y++) {
            int top = y * sourceHeight / height;
            int bottom = Math.max(top + 1, (y + 1) * sourceHeight / height);
            for (int x = 0; x < width; x++) {
                int left = x * sourceWidth / width;
                int right = Math.max(left + 1, (x + 1) * sourceWidth / width);
                long red = 0, green = 0, blue = 0;
                for (int sy = top; sy < bottom; sy++) {
                    for (int sx = left; sx < right; sx++) {
                        int rgb = source.getRGB(sx, sy);
                        red += SRGB_TO_LINEAR[(rgb >> 16) & 0xff];
                        green += SRGB_TO_LINEAR[(rgb >> 8) & 0xff];
                        blue += SRGB_TO_LINEAR[rgb & 0xff];
                    }
                }
                long pixels = (long) (bottom - top) * (right - left);
                scaled.setRGB(x, y, toSrgb(red, pixels) << 16 | toSrgb(green, pixels) << 8
                        | toSrgb(blue, pixels));
            }
        }
        return scaled;
    }

    private static int toSrgb(long linearSum, long pixels) {
        return LINEAR_TO_SRGB[(int) ((linearSum + pixels / 2) / pixels)] & 0xff;
    }
}
