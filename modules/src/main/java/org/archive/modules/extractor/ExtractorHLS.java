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

package org.archive.modules.extractor;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.apache.commons.io.input.BoundedInputStream;
import org.archive.modules.CrawlURI;
import org.archive.net.UURI;
import org.archive.net.UURIFactory;
import org.archive.url.URIException;

/**
 * Extracts the media segment URLs from HTTP Live Streaming (HLS) playlists, so that the audio
 * and video of HLS streams can be archived and replayed.
 *
 * <p>Handles responses with the content types {@code application/vnd.apple.mpegurl},
 * {@code application/x-mpegurl}, {@code audio/mpegurl} and {@code audio/x-mpegurl}, and
 * responses for URLs ending in {@code .m3u8} or {@code .m3u}. Only responses starting with the
 * {@code #EXTM3U} header are treated as playlists, so other documents are left for later
 * extractors. Plain M3U playlists with this header, such as those of internet radio stations,
 * are handled too.
 *
 * <p>Extracts as embedded links the media segments and nested playlists listed in the
 * playlist, and the {@code URI} attribute of the {@code EXT-X-KEY}, {@code EXT-X-MAP},
 * {@code EXT-X-MEDIA}, {@code EXT-X-I-FRAME-STREAM-INF}, {@code EXT-X-SESSION-DATA} and
 * {@code EXT-X-SESSION-KEY} tags. A multivariant playlist lists every rendition of a stream,
 * such as each resolution or bitrate, and all of them are extracted. The {@code maxOutlinks}
 * limit of the crawl's extractor parameters applies to each playlist.
 *
 * <p>Live playlists are extracted as they were when fetched; they are not refetched to find
 * new segments. URLs containing variable references such as {@code {$name}} are skipped.
 */
public class ExtractorHLS extends ContentExtractor {
    private static final long serialVersionUID = 1L;
    private static final Logger LOGGER = Logger.getLogger(ExtractorHLS.class.getName());
    private static final List<String> MIME_TYPES = List.of("application/vnd.apple.mpegurl",
            "audio/mpegurl", "application/x-mpegurl", "audio/x-mpegurl");
    static final LinkContext URI_LINE = new LinkContext.SimpleLinkContext("URI");
    /** Tags with a URI attribute, and the link context of each. */
    private static final Map<String, LinkContext> URI_TAGS = Stream.of("EXT-X-KEY",
                    "EXT-X-MAP", "EXT-X-MEDIA", "EXT-X-I-FRAME-STREAM-INF", "EXT-X-SESSION-DATA",
                    "EXT-X-SESSION-KEY")
            .collect(Collectors.toUnmodifiableMap(tag -> tag,
                    tag -> new LinkContext.SimpleLinkContext(tag + ":URI")));
    // Match contiguous attributes so URI-like text inside another quoted value
    // cannot be mistaken for a URI attribute. Quoted values can contain commas.
    private static final Pattern ATTRIBUTE = Pattern.compile(
            "\\G\\s*([A-Z0-9-]+)=(?:\"([^\"\\r\\n]*)\"|([^,\"\\s]+))\\s*(?:,|$)");

    {
        setMaxSizeToParse(10 * 1024 * 1024L); // 10MB
    }
    public long getMaxSizeToParse() {
        return (Long) kp.get("maxSizeToParse");
    }
    /**
     * The maximum number of bytes of a playlist to parse, after any content encoding such as
     * gzip is decoded. Links after this point are not extracted.
     */
    public void setMaxSizeToParse(long maxSizeToParse) {
        kp.put("maxSizeToParse", maxSizeToParse);
    }

    @Override
    protected boolean shouldExtract(CrawlURI curi) {
        if (MIME_TYPES.stream().anyMatch(curi::hasContentType)) {
            return true;
        }
        try {
            String path = curi.getUURI().getPath();
            if (path == null) {
                return false;
            }
            path = path.toLowerCase(Locale.ROOT);
            return path.endsWith(".m3u8") || path.endsWith(".m3u");
        } catch (URIException e) {
            return false;
        }
    }

    @Override
    protected boolean innerExtract(CrawlURI curi) {
        try (BoundedInputStream in = BoundedInputStream.builder()
                .setInputStream(curi.getRecorder().getContentReplayInputStream())
                .setMaxCount(getMaxSizeToParse())
                .get();
             BufferedReader reader = new BufferedReader(
                     new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String header = reader.readLine();
            if (header != null && header.startsWith("\ufeff")) {
                header = header.substring(1);
            }
            if (header == null || !header.trim().equals("#EXTM3U")) {
                return false;
            }
            // Each line is extracted once the next is read, so that a line cut off at
            // maxSizeToParse isn't used.
            String previous = null;
            String line;
            while ((line = reader.readLine()) != null) {
                if (previous != null) {
                    extractLine(curi, previous);
                }
                previous = line;
            }
            if (previous != null && in.getRemaining() > 0) {
                extractLine(curi, previous);
            }
            return true;
        } catch (IOException e) {
            LOGGER.log(Level.FINE, "Unable to read HLS playlist " + curi, e);
            return false;
        }
    }

    private void extractLine(CrawlURI curi, String line) {
        line = line.trim();
        if (line.isEmpty()) {
            return;
        }
        if (!line.startsWith("#")) {
            extractLink(curi, line, URI_LINE);
        } else {
            int colon = line.indexOf(':');
            if (colon > 0) {
                LinkContext context = URI_TAGS.get(line.substring(1, colon));
                if (context != null) {
                    extractLink(curi, uriAttribute(line.substring(colon + 1)), context);
                }
            }
        }
    }

    private String uriAttribute(String attributes) {
        Matcher matcher = ATTRIBUTE.matcher(attributes);
        String uri = null;
        int end = 0;
        while (matcher.find()) {
            if (matcher.group(1).equals("URI")) {
                uri = matcher.group(2); // RFC 8216 requires a quoted URI.
            }
            end = matcher.end();
        }
        return end == attributes.length() ? uri : null;
    }

    private void extractLink(CrawlURI curi, String candidate, LinkContext context) {
        // Variable substitution belongs to newer HLS versions. Do not crawl
        // unresolved templates as literal URLs.
        if (candidate == null || candidate.isBlank() || candidate.contains("{$")) {
            return;
        }
        try {
            UURI destination = UURIFactory.getInstance(curi.getUURI(), candidate);
            if (!"http".equalsIgnoreCase(destination.getScheme())
                    && !"https".equalsIgnoreCase(destination.getScheme())) {
                return;
            }
            if (addRelativeToBase(curi, getExtractorParameters().getMaxOutlinks(),
                    destination.toString(), context, Hop.EMBED) != null) {
                numberOfLinksExtracted.incrementAndGet();
            }
        } catch (URIException e) {
            logUriError(e, curi.getUURI(), candidate);
        }
    }
}
