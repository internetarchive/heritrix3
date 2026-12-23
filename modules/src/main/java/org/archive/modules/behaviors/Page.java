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

import java.time.Duration;

/**
 * Represents a {@link CrawlURI} loaded as web page that a @{@link Behavior} can
 * interact with.
 */
public interface Page {
    CrawlURI curi();

    /**
     * Evaluates a JavaScript function and returns its result. For example,
     * {@code page.eval("(a, b) => a + b", 1, 2)} returns 3. If the function returns a promise,
     * waits for the result. The function is sandboxed: it can use the page's DOM, but not the
     * variables defined by the page's own scripts.
     */
    <T> T eval(String function, Object... args);

    /**
     * Like {@link #eval(String, Object...)}, but waits up to the given timeout instead of the
     * default of 30 seconds. The function isn't stopped if it times out.
     */
    <T> T eval(Duration timeout, String function, Object... args);

    /**
     * @deprecated {@link #eval(String, Object...)} waits for promises too
     */
    @Deprecated
    default <T> T evalPromise(String function, Object... args) {
        return eval(function, args);
    }

    /**
     * Like {@link #eval(Duration, String, Object...)}, but runs the function in the same
     * environment as the page's own scripts, so they can use each other's variables.
     */
    <T> T evalUnsandboxed(Duration timeout, String function, Object... args);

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
