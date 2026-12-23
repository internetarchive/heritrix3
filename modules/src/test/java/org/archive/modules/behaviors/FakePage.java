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
import org.archive.url.URIException;

import java.time.Duration;

/**
 * A page that returns a canned screenshot of its viewport.
 */
class FakePage implements Page {
    final CrawlURI curi;
    byte[] viewport;
    String requestedMediaType;

    FakePage() throws URIException {
        curi = new CrawlURI(UURIFactory.getInstance("https://example.org/"));
    }

    @Override
    public CrawlURI curi() {
        return curi;
    }

    @Override
    public byte[] screenshot(String mediaType, Double quality) {
        requestedMediaType = mediaType;
        return viewport;
    }

    @Override
    public byte[] screenshotFullPage(String mediaType, Double quality, int maxHeight) {
        throw new UnsupportedOperationException();
    }

    @Override
    public <T> T eval(String function, Object... args) {
        throw new UnsupportedOperationException();
    }

    @Override
    public <T> T eval(Duration timeout, String function, Object... args) {
        throw new UnsupportedOperationException();
    }

    @Override
    public <T> T evalUnsandboxed(Duration timeout, String function, Object... args) {
        throw new UnsupportedOperationException();
    }

    @Override
    public boolean awaitNetworkIdle() {
        throw new UnsupportedOperationException();
    }

    @Override
    public void logUriError(URIException e, String link) {
        throw new UnsupportedOperationException();
    }
}
