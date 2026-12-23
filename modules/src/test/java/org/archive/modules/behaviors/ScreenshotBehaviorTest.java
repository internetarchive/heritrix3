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

package org.archive.modules.behaviors;

import org.archive.modules.AttachedResource;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ScreenshotBehaviorTest {
    @Test
    void scalesDownFromLosslessKeepingProportions() throws IOException {
        var page = new FakePage();
        page.viewport = png(1280, 960, 0x336699);
        var behavior = new ScreenshotBehavior();
        behavior.setScaleToWidth(320);
        behavior.setFormat(ScreenshotBehavior.Format.JPEG);

        behavior.run(page);

        assertEquals("image/png", page.requestedMediaType);
        AttachedResource resource = page.curi.getAttachedResources().get(0);
        assertEquals("image/jpeg", resource.contentType());
        assertEquals((byte) 0xff, resource.body()[0], "should start like a JPEG");
        BufferedImage image = ImageIO.read(new ByteArrayInputStream(resource.body()));
        assertEquals(320, image.getWidth());
        assertEquals(240, image.getHeight());
    }

    @Test
    void doesNotEnlarge() throws IOException {
        var page = new FakePage();
        page.viewport = png(200, 100, 0x336699);
        var behavior = new ScreenshotBehavior();
        behavior.setScaleToWidth(640);

        behavior.run(page);

        BufferedImage image = ImageIO.read(new ByteArrayInputStream(
                page.curi.getAttachedResources().get(0).body()));
        assertEquals(200, image.getWidth());
        assertEquals(100, image.getHeight());
        assertEquals(0x336699, image.getRGB(100, 50) & 0xffffff);
    }

    @Test
    void rejectsPrefixesThatDontMakeAUri() {
        var behavior = new ScreenshotBehavior();
        assertThrows(IllegalArgumentException.class, () -> behavior.setUriPrefix("view"));
        assertThrows(IllegalArgumentException.class, () -> behavior.setUriPrefix(":"));
    }

    private static byte[] png(int width, int height, int rgb) throws IOException {
        var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                image.setRGB(x, y, rgb);
            }
        }
        var out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }
}
