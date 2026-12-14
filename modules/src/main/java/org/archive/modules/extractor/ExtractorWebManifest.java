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

import java.io.IOException;
import java.io.InputStream;
import java.util.logging.Level;
import java.util.logging.Logger;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import org.archive.modules.CrawlURI;
import org.archive.net.UURI;
import org.archive.net.UURIFactory;
import org.archive.url.URIException;

/**
 * Extracts links from web app manifests: the start URL and shortcut URLs as navigation links,
 * and icons and screenshots as embedded links.
 *
 * <p>Handles responses with the content type {@code application/manifest+json} and responses
 * linked from an HTML {@code <link rel="manifest">} element. Place it before
 * {@link ExtractorJS} so that other manifest fields, such as the app name, aren't mistaken for
 * links. Manifests larger than 1 MiB are left for other extractors.
 */
public class ExtractorWebManifest extends ContentExtractor {
    private static final long serialVersionUID = 1L;
    private static final Logger LOGGER = Logger.getLogger(ExtractorWebManifest.class.getName());
    static final long MAX_SIZE = 1024 * 1024;
    private static final ObjectMapper MAPPER = JsonMapper.builder(JsonFactory.builder()
                    .streamReadConstraints(StreamReadConstraints.builder()
                            .maxDocumentLength(MAX_SIZE).build())
                    .build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();

    @Override
    protected boolean shouldExtract(CrawlURI curi) {
        LinkContext via = curi.getViaContext();
        return curi.hasContentType("application/manifest+json")
                || (via != null && "link[rel='manifest']/@href".equals(via.toString()));
    }

    @Override
    protected boolean innerExtract(CrawlURI curi) {
        try (InputStream input = curi.getRecorder().getContentReplayInputStream()) {
            JsonNode manifest = MAPPER.readTree(input);
            if (manifest == null || !manifest.isObject()) {
                return false;
            }
            extractLink(curi, manifest.path("start_url"), "start_url", Hop.NAVLINK);
            extractImages(curi, manifest.path("icons"), "icons");
            extractImages(curi, manifest.path("screenshots"), "screenshots");
            JsonNode shortcuts = manifest.path("shortcuts");
            if (shortcuts.isArray()) {
                for (JsonNode shortcut : shortcuts) {
                    extractLink(curi, shortcut.path("url"), "shortcuts/url", Hop.NAVLINK);
                    extractImages(curi, shortcut.path("icons"), "shortcuts/icons");
                }
            }
            return true;
        } catch (IOException e) {
            // Leave malformed manifests available for another content extractor.
            LOGGER.log(Level.FINE, "Unable to parse web app manifest " + curi, e);
            return false;
        }
    }

    private void extractImages(CrawlURI curi, JsonNode images, String field) {
        if (images.isArray()) {
            for (JsonNode image : images) {
                extractLink(curi, image.path("src"), field + "/src", Hop.EMBED);
            }
        }
    }

    private void extractLink(CrawlURI curi, JsonNode value, String field, Hop hop) {
        if (!value.isTextual() || value.textValue().isBlank()) {
            return;
        }
        String candidate = value.textValue().trim();
        try {
            UURI destination = UURIFactory.getInstance(curi.getUURI(), candidate);
            if (!"http".equalsIgnoreCase(destination.getScheme())
                    && !"https".equalsIgnoreCase(destination.getScheme())) {
                return;
            }
            CrawlURI link = addRelativeToBase(curi, getExtractorParameters().getMaxOutlinks(),
                    destination.toString(), HTMLLinkContext.get("manifest/" + field), hop);
            if (link != null) {
                numberOfLinksExtracted.incrementAndGet();
            }
        } catch (URIException e) {
            logUriError(e, curi.getUURI(), candidate);
        }
    }
}
