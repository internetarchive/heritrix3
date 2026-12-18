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

import static org.archive.modules.CoreAttributeConstants.A_HERITABLE_KEYS;

import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import org.archive.modules.CrawlURI;
import org.archive.modules.ProcessResult;
import org.archive.modules.Processor;
import org.archive.modules.deciderules.DecideResult;
import org.archive.modules.deciderules.DecideRule;
import org.archive.modules.extractor.ExtractorHTML;
import org.archive.modules.extractor.Hop;
import org.archive.modules.extractor.LinkContext;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Detects out-of-scope HTML pages found where a page wasn't expected: URLs discovered
 * speculatively, such as in JavaScript, embeds such as images that turn out to be pages, and
 * inferred URLs such as /favicon.ico. Such a page is accepted into the crawl by transclusion and
 * then, without this processor, pulls in all of its own embedded resources as well. A typical case
 * is a broken image on another site that redirects to that site's home page.
 * <p>
 * A page is out of scope if the crawl scope wouldn't accept it as an ordinary link. Pages in
 * frames, iframes and object or embed elements are expected, so they aren't detected, and nor are
 * pages that are in scope or resources other than HTML. Embeds whose element isn't known, such as
 * documents a script in the browser requested, count as unexpected.
 * <p>
 * Detected pages are annotated "unexpectedPage" in the crawl log. If {@code skipExtraction} is
 * enabled (the default) the rest of the fetch chain is skipped for them, so neither the link
 * extractors nor the browser processor see them. Either way they're still archived.
 * <p>
 * Add it to the fetch chain after ExtractorHTTP, which finds redirect targets, and before the
 * other extractors.
 */
public class UnexpectedPageDetector extends Processor {
    public static final String ANNOTATION = "unexpectedPage";

    /** Link contexts of embeds that are expected to be pages. */
    private static final Pattern PAGE_CONTEXT =
            Pattern.compile("(?i)(i?frame|object|embed)(/@.*)?");

    {
        setSkipExtraction(true);
    }
    public boolean getSkipExtraction() {
        return (Boolean) kp.get("skipExtraction");
    }
    /**
     * Whether to skip the rest of the fetch chain for unexpected pages.
     */
    public void setSkipExtraction(boolean skipExtraction) {
        kp.put("skipExtraction", skipExtraction);
    }

    protected DecideRule scope;
    public DecideRule getScope() {
        return scope;
    }
    /**
     * The crawl scope.
     */
    @Autowired
    public void setScope(DecideRule scope) {
        this.scope = scope;
    }

    @Override
    protected boolean shouldProcess(CrawlURI curi) {
        return curi.getFetchStatus() > 0 && !isPageExpected(curi);
    }

    @Override
    protected void innerProcess(CrawlURI curi) {
        throw new AssertionError("innerProcessResult is overridden");
    }

    @Override
    protected ProcessResult innerProcessResult(CrawlURI curi) {
        if (!ExtractorHTML.isHtml(curi) || scope.decisionFor(asLink(curi)) == DecideResult.ACCEPT) {
            return ProcessResult.PROCEED;
        }
        curi.getAnnotations().add(ANNOTATION);
        return getSkipExtraction() ? ProcessResult.FINISH : ProcessResult.PROCEED;
    }

    /**
     * Whether the URI was reached, directly or by redirects, by a navlink or by an embed in a
     * frame-like element.
     */
    protected static boolean isPageExpected(CrawlURI curi) {
        String path = curi.getPathFromSeed();
        int i = lastHopBeforeRedirects(path);
        if (i < 0) return true;
        char hop = path.charAt(i);
        if (hop == Hop.SPECULATIVE.getHopChar() || hop == Hop.INFERRED.getHopChar()) return false;
        if (hop != Hop.EMBED.getHopChar()) return true;
        LinkContext context = curi.getOriginalViaContext();
        return context != null && PAGE_CONTEXT.matcher(context.toString()).matches();
    }

    /**
     * A copy of the URI as the scope would have seen it if it had been an ordinary link on the
     * page that referenced it.
     */
    protected static CrawlURI asLink(CrawlURI curi) {
        CrawlURI link = new CrawlURI(curi.getUURI(), pathAsLink(curi.getPathFromSeed()),
                curi.getVia(), curi.getOriginalViaContext());
        Map<String, Object> data = curi.getData();
        @SuppressWarnings("unchecked")
        Set<String> heritableKeys = (Set<String>) data.get(A_HERITABLE_KEYS);
        if (heritableKeys != null) {
            for (String key : heritableKeys) {
                link.getData().put(key, data.get(key));
            }
        }
        return link;
    }

    /**
     * Replaces the last hop and any redirects after it with a single navlink, so the page is
     * judged as if it had been linked to directly. If the redirects were kept, the scope would
     * accept the page as the target of a redirect from a link, wherever it is.
     */
    protected static String pathAsLink(String path) {
        return path.substring(0, Math.max(lastHopBeforeRedirects(path), 0))
                + Hop.NAVLINK.getHopChar();
    }

    private static int lastHopBeforeRedirects(String path) {
        int i = path.length() - 1;
        while (i >= 0 && path.charAt(i) == Hop.REFER.getHopChar()) {
            i--;
        }
        return i;
    }
}
