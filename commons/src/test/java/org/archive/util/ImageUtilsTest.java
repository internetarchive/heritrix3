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

import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ImageUtilsTest {
    @Test
    void scaleDownKeepsTheBrightnessOfFineDetail() {
        var checkerboard = new BufferedImage(4, 2, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 2; y++) {
            for (int x = 0; x < 4; x++) {
                checkerboard.setRGB(x, y, (x + y) % 2 == 0 ? 0xffffff : 0);
            }
        }

        BufferedImage scaled = ImageUtils.scaleDown(checkerboard, 2, 1);

        assertEquals(2, scaled.getWidth());
        assertEquals(1, scaled.getHeight());
        // half black and half white looks 50% bright, which is 188 in sRGB, not 128
        assertEquals(0xbcbcbc, scaled.getRGB(0, 0) & 0xffffff);
        assertEquals(0xbcbcbc, scaled.getRGB(1, 0) & 0xffffff);
    }
}
