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

import org.archive.modules.CrawlURI;
import org.archive.net.UURIFactory;
import org.archive.spring.KeyedProperties;
import org.archive.spring.Sheet;
import org.archive.url.URIException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class AbstractBehaviorTest {
    @Test
    void sheetsOverrideSettings() throws URIException {
        var screenshot = new ScreenshotBehavior();
        screenshot.setEnabled(false);
        var beanFactory = new DefaultListableBeanFactory();
        beanFactory.registerSingleton("screenshot", screenshot);
        var sheet = new Sheet();
        sheet.setBeanFactory(beanFactory);
        sheet.setMap(Map.of("screenshot.enabled", "true",
                "screenshot.scaleToWidth", "640",
                "screenshot.format", "JPEG"));
        sheet.prime();
        var curi = new CrawlURI(UURIFactory.getInstance("https://example.org/"));
        curi.setOverlayMapsSource(name -> sheet.getMap());
        curi.getOverlayNames().add("sheet");

        KeyedProperties.withOverridesDo(curi, () -> {
            assertTrue(screenshot.getEnabled());
            assertEquals(640, screenshot.getScaleToWidth());
            assertEquals(ScreenshotBehavior.Format.JPEG, screenshot.getFormat());
        });
        assertFalse(screenshot.getEnabled());
        assertEquals(0, screenshot.getScaleToWidth());
        assertEquals(ScreenshotBehavior.Format.PNG, screenshot.getFormat());
    }
}
