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
package org.archive.modules.deciderules;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.archive.modules.CrawlURI;
import org.archive.modules.deciderules.surt.SurtPrefixedDecideRule;
import org.archive.modules.extractor.Hop;
import org.archive.modules.extractor.LinkContext;
import org.archive.net.UURIFactory;
import org.archive.url.URIException;
import org.junit.jupiter.api.Test;

public class TransclusionDecideRuleTest {

    private static CrawlURI seed() throws URIException {
        CrawlURI seed = new CrawlURI(UURIFactory.getInstance("https://www.example.com/"));
        seed.setSeed(true);
        return seed;
    }

    private static CrawlURI fetched(CrawlURI curi, int status, String contentType) {
        curi.setFetchStatus(status);
        curi.setContentType(contentType);
        return curi;
    }

    private static CrawlURI discover(CrawlURI from, String url, Hop hop) throws URIException {
        CrawlURI curi = from.createCrawlURI(url, LinkContext.INFERRED_MISC, hop);
        curi.setFullVia(from);
        return curi;
    }

    private static TransclusionDecideRule ruleWithPageScope() throws URIException {
        SurtPrefixedDecideRule surts = new SurtPrefixedDecideRule();
        surts.addedSeed(seed());
        TransclusionDecideRule rule = new TransclusionDecideRule();
        rule.setSpeculativePageScope(surts);
        return rule;
    }

    @Test
    public void testEmbedsOfOutOfScopeSpeculativePageRejected() throws URIException {
        CrawlURI page = fetched(discover(seed(), "https://en.wikipedia.org/wiki/Sport",
                Hop.SPECULATIVE), 200, "text/html; charset=UTF-8");
        CrawlURI embed = discover(page, "https://upload.wikimedia.org/logo.png", Hop.EMBED);

        assertEquals(DecideResult.ACCEPT, new TransclusionDecideRule().decisionFor(embed));
        assertEquals(DecideResult.NONE, ruleWithPageScope().decisionFor(embed));
    }

    @Test
    public void testSpeculativeResourcesStillAccepted() throws URIException {
        TransclusionDecideRule rule = ruleWithPageScope();
        CrawlURI seed = fetched(seed(), 200, "text/html");
        CrawlURI image = discover(seed, "https://cdn.example.net/dog.jpg", Hop.SPECULATIVE);
        assertEquals(DecideResult.ACCEPT, rule.decisionFor(image));

        CrawlURI page = discover(seed, "https://other.example.net/page", Hop.SPECULATIVE);
        assertEquals(DecideResult.ACCEPT, rule.decisionFor(page));

        CrawlURI css = fetched(discover(seed, "https://cdn.example.net/style.css",
                Hop.SPECULATIVE), 200, "text/css");
        CrawlURI font = discover(css, "https://cdn.example.net/font.woff2", Hop.EMBED);
        assertEquals(DecideResult.ACCEPT, rule.decisionFor(font));
    }

    @Test
    public void testEmbedsOfInScopeSpeculativePageAccepted() throws URIException {
        CrawlURI page = fetched(discover(seed(), "https://www.example.com/about",
                Hop.SPECULATIVE), 200, "text/html");
        CrawlURI embed = discover(page, "https://cdn.example.net/photo.jpg", Hop.EMBED);
        assertEquals(DecideResult.ACCEPT, ruleWithPageScope().decisionFor(embed));
    }

    @Test
    public void testRedirectsFromSpeculativeUriAccepted() throws URIException {
        TransclusionDecideRule rule = ruleWithPageScope();
        CrawlURI spec = fetched(discover(seed(), "https://cdn.example.net/dog.jpg",
                Hop.SPECULATIVE), 301, "text/html");
        CrawlURI target = discover(spec, "https://cdn2.example.net/dog.jpg", Hop.REFER);
        assertEquals(DecideResult.ACCEPT, rule.decisionFor(target));

        CrawlURI page = fetched(discover(spec, "https://other.example.net/dog", Hop.REFER),
                200, "text/html");
        CrawlURI embed = discover(page, "https://other.example.net/dog.css", Hop.EMBED);
        assertEquals(DecideResult.NONE, rule.decisionFor(embed));
    }

    @Test
    public void testPageScopeOnlyAppliesToHtml() throws URIException {
        TransclusionDecideRule rule = ruleWithPageScope();
        CrawlURI svg = fetched(discover(seed(), "https://cdn.example.net/icons.svg",
                Hop.SPECULATIVE), 200, "image/svg+xml");
        CrawlURI embed = discover(svg, "https://cdn.example.net/icon.png", Hop.EMBED);
        assertEquals(DecideResult.ACCEPT, rule.decisionFor(embed));
    }

    @Test
    public void testHopLimits() throws URIException {
        TransclusionDecideRule rule = new TransclusionDecideRule();
        for (String path : List.of("E", "LE", "LX", "LER", "LRE", "LXE", "LEE")) {
            assertEquals(DecideResult.ACCEPT, rule.decisionFor(withPath(path)), path);
        }
        for (String path : List.of("", "L", "ELEEE", "LXX", "LEEE")) {
            assertEquals(DecideResult.NONE, rule.decisionFor(withPath(path)), path);
        }
    }

    private static CrawlURI withPath(String path) throws URIException {
        return new CrawlURI(UURIFactory.getInstance("https://www.example.com/x"), path, null,
                null);
    }
}
