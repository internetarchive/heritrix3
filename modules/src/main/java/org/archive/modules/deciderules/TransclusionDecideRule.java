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

import org.archive.modules.CrawlURI;
import org.archive.modules.extractor.Hop;

/**
 * Rule ACCEPTs any CrawlURIs whose path-from-seed ('hopsPath' -- see
 * {@link CrawlURI#getPathFromSeed()} ends 
 * with at least one, but not more than, the given number of 
 * non-navlink ('L') hops. 
 * 
 * Otherwise, if the path-from-seed is empty or if a navlink ('L') occurs
 * within max-trans-hops of the tail of the path-from-seed, this rule
 * returns PASS.
 *  
 * <p>Thus, it allows things like embedded resources (frames/images/media) 
 * and redirects to be transitively included ('transcluded') in a crawl, 
 * even if they otherwise would not, for some reasonable number of hops
 * (usually 1-5).
 *
 * @see <a href="http://www.google.com/search?q=define%3Atransclusion&sourceid=mozilla&start=0&start=0&ie=utf-8&oe=utf-8">Transclusion</a>
 *
 * @author gojomo
 */
public class TransclusionDecideRule extends PredicatedDecideRule {

    private static final long serialVersionUID = -3975688876990558918L;

    {
        setMaxTransHops(2);
    }
    public int getMaxTransHops() {
        return (Integer) kp.get("maxTransHops");
    }
    /**
     * Maximum number of non-navlink (non-'L') hops to ACCEPT.
     */
    public void setMaxTransHops(int maxTransHops) {
        kp.put("maxTransHops", maxTransHops);
    }
    
    {
        setMaxSpeculativeHops(1);
    }
    public int getMaxSpeculativeHops() {
        return (Integer) kp.get("maxSpeculativeHops");
    }
    /**
     * Maximum number of speculative ('X') hops to ACCEPT.
     */
    public void setMaxSpeculativeHops(int maxSpeculativeHops) {
        kp.put("maxSpeculativeHops", maxSpeculativeHops);
    }

    public DecideRule getSpeculativePageScope() {
        return (DecideRule) kp.get("speculativePageScope");
    }
    /**
     * Rule deciding whether a page that was discovered speculatively, such as a URL found in
     * JavaScript, is in scope in its own right. When set, URIs discovered from an HTML page
     * reached by a speculative ('X') hop are only accepted if this rule ACCEPTs that page.
     * This stops out-of-scope pages from pulling in their own embedded resources, while
     * speculatively discovered images, scripts and other non-HTML resources are still accepted.
     * Usually set to the crawl's own scope, in which case this rule abstains while the page is
     * being checked so that the page must be in scope without the help of transclusion. When
     * unset, embeds of speculatively discovered pages are accepted like any others.
     */
    public void setSpeculativePageScope(DecideRule speculativePageScope) {
        kp.put("speculativePageScope", speculativePageScope);
    }

    /**
     * The speculatively discovered page currently being checked against the speculative page
     * scope by this thread. Transclusion rules abstain from deciding on it.
     */
    private static final ThreadLocal<CrawlURI> pageBeingChecked = new ThreadLocal<>();

    /**
     * Usual constructor. 
     */
    public TransclusionDecideRule() {
    }

    /**
     * Evaluate whether given object is within the acceptable thresholds of
     * transitive hops.
     * 
     * @param curi CrawlURI to make decision on.
     * @return true if the transitive hops &gt;0 and &lt;= max
     */
    protected boolean evaluate(CrawlURI curi) {
        if (pageBeingChecked.get() == curi) {
            return false;
        }
        String hopsPath = curi.getPathFromSeed();
        if (hopsPath == null || hopsPath.length() == 0) {
            return false; 
        }
        int allCount = 0;
        int nonrefCount = 0; 
        int specCount = 0; 
        for (int i = hopsPath.length() - 1; i >= 0; i--) {
            char c = hopsPath.charAt(i);
            if (c == Hop.NAVLINK.getHopChar() || c == Hop.SUBMIT.getHopChar() || c == Hop.MANIFEST.getHopChar()) {
                // end of hops counted here
                break;
            } 
            allCount++; 
            if (c != Hop.REFER.getHopChar()) {
                nonrefCount++;
            }
            if (c == Hop.SPECULATIVE.getHopChar()) {
                specCount++;
            }
        }
        // transclusion doesn't apply if there isn't at least one non-nav-hop
        if (allCount <= 0) {
            return false;
        }
        
        // too many speculative hops disqualify from transclusion
        if (specCount > getMaxSpeculativeHops()) {
            return false;
        }
        
        if (isFromOutOfScopeSpeculativePage(curi)) {
            return false;
        }

        // transclusion applies as long as non-ref hops less than max
        return nonrefCount <= getMaxTransHops();
    }

    /**
     * Whether the URI was discovered from a successfully fetched HTML page that was itself
     * reached speculatively (ignoring redirects) and isn't accepted by the speculative page
     * scope.
     */
    protected boolean isFromOutOfScopeSpeculativePage(CrawlURI curi) {
        DecideRule pageScope = getSpeculativePageScope();
        CrawlURI via = curi.getFullVia();
        if (pageScope == null || via == null || via.getContentType() == null
                || via.getFetchStatus() < 200 || via.getFetchStatus() >= 300) {
            return false;
        }
        String viaPath = via.getPathFromSeed();
        int i = viaPath.length() - 1;
        while (i >= 0 && viaPath.charAt(i) == Hop.REFER.getHopChar()) {
            i--;
        }
        if (i < 0 || viaPath.charAt(i) != Hop.SPECULATIVE.getHopChar()) {
            return false;
        }
        if (!via.hasContentType("text/html") &&
            !via.hasContentType("application/xhtml+xml")) {
            return false;
        }
        pageBeingChecked.set(via);
        try {
            return pageScope.decisionFor(via) != DecideResult.ACCEPT;
        } finally {
            pageBeingChecked.remove();
        }
    }


}
