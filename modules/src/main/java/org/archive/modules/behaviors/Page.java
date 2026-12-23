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
import org.archive.url.URIException;

/**
 * Represents a {@link CrawlURI} loaded as web page that a @{@link Behavior} can
 * interact with.
 */
public interface Page {
    CrawlURI curi();

    <T> T eval(String script, Object... args);

    <T> T evalPromise(String script, Object... args);

    /**
     * Takes a screenshot of the viewport.
     *
     * @param mediaType the image format, {@code image/png} or {@code image/jpeg}
     * @param quality the quality of lossy formats from 0 to 1, or null for the browser's
     *                default
     */
    byte[] screenshot(String mediaType, Double quality);

    /**
     * Takes a screenshot of the whole page, cut off at {@code maxHeight} pixels.
     */
    byte[] screenshotFullPage(String mediaType, Double quality, int maxHeight);

    /**
     * Waits until the page has made no network requests for a short period, giving requests
     * that scripts start after a delay time to begin.
     *
     * @return false if the page was still making requests when the wait timed out
     */
    boolean awaitNetworkIdle();

    /**
     * Logs a link found on the page that couldn't be parsed.
     */
    void logUriError(URIException e, String link);
}
