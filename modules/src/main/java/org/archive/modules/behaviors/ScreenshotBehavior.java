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
import org.archive.util.ImageUtils;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;

/**
 * Takes a screenshot of the page. It's written to the WARC file as a resource record with a URI
 * like {@code urn:view:https://example.org/}, as long as the WARC writer's chain includes the
 * {@link org.archive.modules.warc.AttachedResourceRecordBuilder}.
 * <p>
 * To take several screenshots, such as a thumbnail and the full page, add one of these for each
 * with a different {@code uriPrefix}.
 * <p>
 * Behaviors run in the order they're listed, so put this first to capture the page as it loaded,
 * before other behaviors scroll or click on it. To capture the page after the other behaviors
 * have run, put this at the end with a {@link ScrollToTopBehavior} before it.
 */
public class ScreenshotBehavior implements Behavior {
    public enum Format {
        PNG("image/png", false), JPEG("image/jpeg", true);

        private final String mediaType;
        private final boolean lossy;

        Format(String mediaType, boolean lossy) {
            this.mediaType = mediaType;
            this.lossy = lossy;
        }
    }

    private String uriPrefix = "urn:view:";
    private boolean fullPage;
    private int maxPageHeight = 10000;
    private int scaleToWidth;
    private Format format = Format.PNG;
    private double quality = 0.9;

    /**
     * Put before the page's URL to make the resource record's URI. It must end with a colon.
     * Give each screenshot of a page a different prefix.
     * <p>
     * There's no standard for these. Browsertrix uses {@code urn:view:}, {@code urn:fullPage:} and
     * {@code urn:thumbnail:}. Brozzler uses {@code screenshot:} and {@code thumbnail:}.
     */
    public void setUriPrefix(String uriPrefix) {
        if (!uriPrefix.matches("[A-Za-z][A-Za-z0-9+.:_-]*:")) {
            throw new IllegalArgumentException("Expected a uriPrefix like 'urn:view:' but got '"
                    + uriPrefix + "'");
        }
        this.uriPrefix = uriPrefix;
    }

    public String getUriPrefix() {
        return uriPrefix;
    }

    /**
     * Whether to capture the whole page, instead of only the part visible in the browser window
     * without scrolling.
     */
    public void setFullPage(boolean fullPage) {
        this.fullPage = fullPage;
    }

    public boolean isFullPage() {
        return fullPage;
    }

    /**
     * The height in pixels at which {@code fullPage} screenshots are cut off, before any scaling.
     * This limits the memory and WARC space used by very long pages, such as those that keep
     * loading more content as they're scrolled.
     */
    public void setMaxPageHeight(int maxPageHeight) {
        this.maxPageHeight = maxPageHeight;
    }

    public int getMaxPageHeight() {
        return maxPageHeight;
    }

    /**
     * The width in pixels to scale the screenshot down to, keeping its proportions. If 0, or
     * wider than the page, the screenshot isn't scaled.
     */
    public void setScaleToWidth(int scaleToWidth) {
        this.scaleToWidth = scaleToWidth;
    }

    public int getScaleToWidth() {
        return scaleToWidth;
    }

    /**
     * The image format, {@code PNG} or {@code JPEG}. PNG is lossless. JPEG is smaller for pages
     * with photos, but blurs text.
     */
    public void setFormat(Format format) {
        this.format = format;
    }

    public Format getFormat() {
        return format;
    }

    /**
     * The quality of {@code JPEG} screenshots, from 0 to 1. It has no effect on PNG images.
     */
    public void setQuality(double quality) {
        this.quality = quality;
    }

    public double getQuality() {
        return quality;
    }

    @Override
    public void run(Page page) {
        byte[] image;
        if (scaleToWidth > 0) {
            image = scaleDown(capture(page, Format.PNG));
        } else {
            image = capture(page, format);
        }
        page.curi().getAttachedResources().add(
                new AttachedResource(uriPrefix, format.mediaType, image));
    }

    private byte[] capture(Page page, Format format) {
        Double quality = format.lossy ? this.quality : null;
        return fullPage ? page.screenshotFullPage(format.mediaType, quality, maxPageHeight)
                : page.screenshot(format.mediaType, quality);
    }

    private byte[] scaleDown(byte[] screenshot) {
        try {
            BufferedImage source = ImageIO.read(new ByteArrayInputStream(screenshot));
            int scaledWidth = Math.min(scaleToWidth, source.getWidth());
            int scaledHeight = Math.max(1, Math.round(
                    (float) scaledWidth * source.getHeight() / source.getWidth()));
            return encode(ImageUtils.scaleDown(source, scaledWidth, scaledHeight));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private byte[] encode(BufferedImage image) throws IOException {
        ImageWriter writer = ImageIO.getImageWritersByMIMEType(format.mediaType).next();
        try {
            ImageWriteParam param = writer.getDefaultWriteParam();
            if (format.lossy) {
                param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                param.setCompressionQuality((float) quality);
            }
            var out = new ByteArrayOutputStream();
            try (var imageOut = new MemoryCacheImageOutputStream(out)) {
                writer.setOutput(imageOut);
                writer.write(null, new IIOImage(image, null, null), param);
            }
            return out.toByteArray();
        } finally {
            writer.dispose();
        }
    }
}
