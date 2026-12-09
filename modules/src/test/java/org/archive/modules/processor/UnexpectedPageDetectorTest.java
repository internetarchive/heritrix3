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
package org.archive.modules.processor;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import org.archive.modules.CoreAttributeConstants;
import org.archive.modules.CrawlURI;
import org.archive.modules.ProcessResult;
import org.archive.modules.deciderules.DecideResult;
import org.archive.modules.deciderules.DecideRule;
import org.archive.modules.deciderules.DecideRuleSequence;
import org.archive.modules.deciderules.MatchesRegexDecideRule;
import org.archive.modules.deciderules.RejectDecideRule;
import org.archive.modules.deciderules.SourceSeedDecideRule;
import org.archive.modules.deciderules.TooManyHopsDecideRule;
import org.archive.modules.deciderules.TransclusionDecideRule;
import org.archive.modules.extractor.HTMLLinkContext;
import org.archive.modules.extractor.LinkContext;
import org.archive.net.UURIFactory;
import org.archive.util.Recorder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class UnexpectedPageDetectorTest {

    @TempDir
    Path tempDir;

    @Test
    void finishesOutOfScopePage() throws Exception {
        CrawlURI curi = curi("https://other.example/page", "LX");
        assertEquals(ProcessResult.FINISH, detector(scope()).process(curi));
        assertTrue(curi.getAnnotations().contains(UnexpectedPageDetector.ANNOTATION));
    }

    @Test
    void onlyAnnotatesWithoutSkipExtraction() throws Exception {
        UnexpectedPageDetector detector = detector(scope());
        detector.setSkipExtraction(false);
        CrawlURI curi = curi("https://other.example/page", "LX");
        assertEquals(ProcessResult.PROCEED, detector.process(curi));
        assertTrue(curi.getAnnotations().contains(UnexpectedPageDetector.ANNOTATION));
    }

    @Test
    void proceedsWithInScopePage() throws Exception {
        CrawlURI curi = curi("https://example.com/page", "LX");
        assertEquals(ProcessResult.PROCEED, detector(scope()).process(curi));
        assertTrue(curi.getAnnotations().isEmpty());
    }

    @Test
    void finishesOutOfScopeEmbeddedPages() throws Exception {
        assertEquals(ProcessResult.FINISH, detector(scope()).process(
                curi("https://other.example/", "LE", HTMLLinkContext.IMG_SRC)));
        assertEquals(ProcessResult.FINISH, detector(scope()).process(
                curi("https://other.example/", "LE", LinkContext.EMBED_MISC)));
        assertEquals(ProcessResult.FINISH, detector(scope()).process(
                curi("https://other.example/favicon.ico", "LI", LinkContext.INFERRED_MISC)));
    }

    @Test
    void proceedsWithPagesWherePagesAreExpected() throws Exception {
        for (String path : new String[]{"", "L", "LXL", "R"}) {
            CrawlURI curi = curi("https://other.example/page", path);
            assertEquals(ProcessResult.PROCEED, detector(scope()).process(curi), path);
        }
        for (String context : new String[]{"iframe/@src", "FRAME/@SRC", "OBJECT",
                "embed/@src"}) {
            CrawlURI curi = curi("https://other.example/page", "LE", HTMLLinkContext.get(context));
            assertEquals(ProcessResult.PROCEED, detector(scope()).process(curi), context);
        }
    }

    @Test
    void judgesRedirectTargetsByTheOriginalLink() throws Exception {
        LinkContext iframe = HTMLLinkContext.get("iframe/@src");
        assertEquals(ProcessResult.FINISH, detector(scope()).process(
                redirectTarget("https://other.example/", "LER", HTMLLinkContext.IMG_SRC)));
        assertEquals(ProcessResult.PROCEED, detector(scope()).process(
                redirectTarget("https://other.example/", "LER", iframe)));
    }

    @Test
    void replacesLastHopAndRedirectsWithNavlink() {
        assertEquals("LL", UnexpectedPageDetector.pathAsLink("LX"));
        assertEquals("LL", UnexpectedPageDetector.pathAsLink("LER"));
        assertEquals("L", UnexpectedPageDetector.pathAsLink("XRR"));
        assertEquals("21+LLL", UnexpectedPageDetector.pathAsLink("21+LLX"));
    }

    @Test
    void ignoresResourcesOtherThanPages() throws Exception {
        CrawlURI curi = curi("https://other.example/image.gif", "LX", "image/gif", "GIF89a");
        assertEquals(ProcessResult.PROCEED, detector(scope()).process(curi));
    }

    @Test
    void recognisesPagesLikeExtractorHtml() throws Exception {
        assertEquals(ProcessResult.FINISH, detector(scope()).process(curi(
                "https://other.example/page", "LX", "text/plain", "<!DOCTYPE html>")));
    }

    @Test
    void finishesRedirectPages() throws Exception {
        CrawlURI curi = curi("https://other.example/page", "LX");
        curi.setFetchStatus(302);
        assertEquals(ProcessResult.FINISH, detector(scope()).process(curi));
    }

    @Test
    void keepsSourceTag() throws Exception {
        SourceSeedDecideRule sourceSeed = new SourceSeedDecideRule();
        sourceSeed.setSourceSeeds(Set.of("https://example.com/"));
        sourceSeed.setDecision(DecideResult.ACCEPT);
        CrawlURI curi = curi("https://other.example/page", "X");
        curi.setSourceTag("https://example.com/");
        assertEquals(ProcessResult.PROCEED, detector(sequence(sourceSeed)).process(curi));
    }

    private static UnexpectedPageDetector detector(DecideRule scope) {
        UnexpectedPageDetector detector = new UnexpectedPageDetector();
        detector.setScope(scope);
        return detector;
    }

    private static DecideRule scope() {
        MatchesRegexDecideRule site = new MatchesRegexDecideRule();
        site.setRegex(Pattern.compile("https://example\\.com/.*"));
        site.setDecision(DecideResult.ACCEPT);
        TooManyHopsDecideRule tooManyHops = new TooManyHopsDecideRule();
        tooManyHops.setMaxHops(2);
        return sequence(site, tooManyHops, new TransclusionDecideRule());
    }

    private static DecideRule sequence(DecideRule... rules) {
        DecideRuleSequence sequence = new DecideRuleSequence();
        List<DecideRule> list = new ArrayList<>();
        list.add(new RejectDecideRule());
        list.addAll(Arrays.asList(rules));
        sequence.setRules(list);
        return sequence;
    }

    private CrawlURI redirectTarget(String uri, String path, LinkContext originalContext)
            throws Exception {
        CrawlURI curi = curi(uri, path, HTMLLinkContext.get("location:"));
        curi.getData().put(CoreAttributeConstants.A_ORIGINAL_VIA_CONTEXT, originalContext);
        return curi;
    }

    private CrawlURI curi(String uri, String path) throws Exception {
        return curi(uri, path, LinkContext.SPECULATIVE_MISC);
    }

    private CrawlURI curi(String uri, String path, LinkContext context) throws Exception {
        return curi(uri, path, context, "text/html", "<html></html>");
    }

    private CrawlURI curi(String uri, String path, String contentType, String body)
            throws Exception {
        return curi(uri, path, LinkContext.SPECULATIVE_MISC, contentType, body);
    }

    private CrawlURI curi(String uri, String path, LinkContext context, String contentType,
                          String body) throws Exception {
        CrawlURI curi = new CrawlURI(UURIFactory.getInstance(uri), path,
                UURIFactory.getInstance("https://example.com/"), context);
        curi.setFetchStatus(200);
        curi.setContentType(contentType);
        byte[] response = ("HTTP/1.1 200 OK\r\nContent-Type: " + contentType + "\r\n\r\n" + body)
                .getBytes(StandardCharsets.UTF_8);
        Recorder recorder = new Recorder(tempDir.toFile(), "speculative-" + System.nanoTime());
        curi.setRecorder(recorder);
        recorder.inputWrap(new ByteArrayInputStream(response));
        recorder.getRecordedInput().readFully();
        recorder.close();
        return curi;
    }
}
