/*
 * This file is part of the Heritrix web crawler (crawler.archive.org).
 * Licensed to the Internet Archive (IA) by one or more individual contributors.
 * The IA licenses this file to You under the Apache License, Version 2.0.
 * You may obtain a copy at http://www.apache.org/licenses/LICENSE-2.0
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 */
package org.archive.modules.extractor;

import java.nio.charset.StandardCharsets;
import java.util.List;

import org.archive.modules.CrawlURI;
import org.archive.net.UURIFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class ExtractorWebManifestTest extends ContentExtractorTestBase {
    @Override
    protected Extractor makeExtractor() {
        ExtractorWebManifest result = new ExtractorWebManifest();
        result.setLoggerModule(new UnitTestUriLoggerModule());
        return result;
    }

    @Test
    void extractsLinks() throws Exception {
        CrawlURI curi = manifest("application/manifest+json", """
                {
                  "name": "example.com",
                  "id": "/identity",
                  "scope": "/scope/",
                  "start_url": "launch",
                  "icons": [{"src": " icon.png "}, {"src": ""}, {"src": "data:image/png;base64,AA=="}],
                  "screenshots": [{"src": "//images.example.org/screen.png"}],
                  "shortcuts": [{"url": "../compose", "icons": [{"src": "/shortcut.png"}]}]
                }
                """);
        extractor.process(curi);
        assertTrue(curi.hasBeenLinkExtracted());
        assertEquals(List.of(
                "E https://example.org/app/icon.png manifest/icons/src",
                "E https://example.org/shortcut.png manifest/shortcuts/icons/src",
                "E https://images.example.org/screen.png manifest/screenshots/src",
                "L https://example.org/app/launch manifest/start_url",
                "L https://example.org/compose manifest/shortcuts/url"), links(curi));
    }

    @Test
    void handlesManifestLinkedFromHtml() throws Exception {
        CrawlURI curi = manifest("application/json", "{\"start_url\": \"/\"}",
                HTMLLinkContext.get("link[rel='manifest']/@href"));
        extractor.process(curi);
        assertEquals(List.of("L https://example.org/ manifest/start_url"), links(curi));
    }

    @Test
    void ignoresOtherJson() throws Exception {
        CrawlURI curi = manifest("application/json", "{\"start_url\": \"/\"}");
        extractor.process(curi);
        assertFalse(curi.hasBeenLinkExtracted());
        assertTrue(curi.getOutLinks().isEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"{", "[]", "{} {}"})
    void leavesInvalidManifestsForOtherExtractors(String content) throws Exception {
        CrawlURI curi = manifest("application/manifest+json", content);
        extractor.process(curi);
        assertFalse(curi.hasBeenLinkExtracted());
        assertNoSideEffects(curi);
    }

    @Test
    void leavesOversizedManifestsForOtherExtractors() throws Exception {
        String name = "x".repeat((int) ExtractorWebManifest.MAX_SIZE);
        CrawlURI curi = manifest("application/manifest+json",
                "{\"start_url\": \"/\", \"name\": \"" + name + "\"}");
        extractor.process(curi);
        assertFalse(curi.hasBeenLinkExtracted());
        assertTrue(curi.getOutLinks().isEmpty());
    }

    private CrawlURI manifest(String contentType, String content) throws Exception {
        return manifest(contentType, content, LinkContext.EMBED_MISC);
    }

    private CrawlURI manifest(String contentType, String content, LinkContext viaContext)
            throws Exception {
        CrawlURI curi = new CrawlURI(UURIFactory.getInstance("https://example.org/app/manifest"),
                "E", UURIFactory.getInstance("https://example.org/"), viaContext);
        curi.setContentType(contentType);
        curi.setRecorder(createRecorder(content, "UTF-8"));
        curi.setContentSize(content.getBytes(StandardCharsets.UTF_8).length);
        curi.setFetchStatus(200);
        return curi;
    }

    private static List<String> links(CrawlURI curi) {
        return curi.getOutLinks().stream()
                .map(link -> link.getLastHop() + " " + link.getURI() + " " + link.getViaContext())
                .sorted()
                .toList();
    }
}
