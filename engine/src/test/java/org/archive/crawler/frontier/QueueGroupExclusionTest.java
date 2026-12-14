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
package org.archive.crawler.frontier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.Arrays;
import java.util.regex.Pattern;

import org.archive.crawler.frontier.QueueGroupHotSwapTest.TestFrontier;
import org.archive.modules.CrawlURI;
import org.archive.modules.deciderules.MatchesRegexDecideRule;
import org.archive.net.UURIFactory;
import org.archive.util.ObjectIdentityMemCache;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Per-group exclusions ({@code addExclusionBy*} / {@code removeExclusionBy*}):
 * a queue matching an exclusion is never a member of the group, whatever the
 * member matchers say. Use case: include {@code *.europe.org}, exclude
 * {@code france.europe.org}.
 */
public class QueueGroupExclusionTest {

    private static final String INCLUDE_REGEX = ".*\\.europe\\.org";

    private QueueGroupManager mgr;
    private QueueGroup group;
    private TestFrontier frontier;

    @BeforeEach
    public void setUp() {
        mgr = new QueueGroupManager();
        group = new QueueGroup("europe");
        group.setGroupMembersByRegex(Arrays.asList(Pattern.compile(INCLUDE_REGEX)));
        mgr.addGroup(group);
        frontier = new TestFrontier();
        frontier.setQueueGroupManager(mgr);
        // the report looks discovered queues up in allQueues
        frontier.allQueues = new ObjectIdentityMemCache<WorkQueue>(701, .9f, 100);
    }

    private String report() {
        StringWriter stringWriter = new StringWriter();
        PrintWriter writer = new PrintWriter(stringWriter);
        frontier.appendQueueGroupReport(writer);
        writer.flush();
        return stringWriter.toString();
    }

    private static CrawlURI curi(String uri, String classKey) throws Exception {
        CrawlURI c = new CrawlURI(UURIFactory.getInstance(uri));
        c.setClassKey(classKey);
        return c;
    }

    @Test
    public void excludedHostLeavesTheGroupWithItsPortVariants() {
        assertSame(group, mgr.groupFor("france.europe.org#443"));
        assertSame(group, mgr.groupFor("france.europe.org"));
        assertSame(group, mgr.groupFor("spain.europe.org#443"));

        // one value, no "#443" needed: http and https queues go together
        assertTrue(mgr.addExclusionByHost("europe", "france.europe.org"));

        assertNull(mgr.groupFor("france.europe.org"));
        assertNull(mgr.groupFor("france.europe.org#443"));
        assertNull(mgr.groupFor("france.europe.org#8080"));
        assertNull(mgr.groupFor("france.europe.org+sub"));
        assertSame(group, mgr.groupFor("spain.europe.org#443"));
        // an exact host exclusion does not reach sub-domains
        assertSame(group, mgr.groupFor("api.france.europe.org#443"));
    }

    @Test
    public void excludedQueueIsDroppedFromTheRotationAndTheSummary() {
        mgr.groupFor("france.europe.org#443");
        mgr.groupFor("spain.europe.org#443");
        assertEquals(Arrays.asList("france.europe.org#443", "spain.europe.org#443"),
                group.memberKeys());

        assertEquals(group.memberKeys().size(), 2);
        mgr.addExclusionByHost("europe", "france.europe.org");

        assertEquals(group.memberKeys().size(), 1);
        assertEquals(Arrays.asList("spain.europe.org#443"), group.memberKeys());
        String report = report();
        assertTrue(report.contains("excluded by host (1):\n"
                + "     - france.europe.org"));
        assertTrue(report.contains("discovered queues (1):\n"
                + "     - spain.europe.org#443"));
        assertFalse(report.contains("discovered queues (1):\n"
                + "     - france.europe.org#443"));
    }

    @Test
    public void summaryShowsNoExclusionSectionWhenThereIsNone() {
        assertFalse(report().contains("excluded by"));
    }

    @Test
    public void excludeGroupMembersByRegexCoversSubDomains() {
        assertTrue(mgr.addExclusionByRegex("europe", "(.*\\.)?france\\.europe\\.org"));

        assertNull(mgr.groupFor("france.europe.org#443"));
        assertNull(mgr.groupFor("api.france.europe.org#443"));
        assertSame(group, mgr.groupFor("spain.europe.org#443"));
    }

    @Test
    public void excludeGroupMembersBySurtTakesSurtSyntax() {
        assertTrue(mgr.addExclusionBySurt("europe", "(org,europe,france,"));

        // host, port variants, sub-queues and sub-domains
        assertNull(mgr.groupFor("france.europe.org"));
        assertNull(mgr.groupFor("france.europe.org#443"));
        assertNull(mgr.groupFor("france.europe.org+sub"));
        assertNull(mgr.groupFor("api.france.europe.org#443"));
        assertSame(group, mgr.groupFor("spain.europe.org#443"));
        // a SURT is not a prefix of the plain classKey any more
        assertSame(group, mgr.groupFor("francex.europe.org#443"));
    }

    @Test
    public void excludeGroupMembersBySurtAcceptsSchemeAndParenthesisForms() {
        for (String surt : new String[] {"org,europe,france,", "(org,europe,france,",
                "http://(org,europe,france,", "https://(org,europe,france,"}) {
            QueueGroup g = new QueueGroup("g");
            g.setExcludeGroupMembersBySurt(Arrays.asList(surt));
            assertTrue(g.isExcluded("france.europe.org#443"), surt);
            assertTrue(g.isExcluded("api.france.europe.org"), surt);
            assertFalse(g.isExcluded("spain.europe.org#443"), surt);
        }
    }

    @Test
    public void excludeGroupMembersBySurtClosingParenthesisMeansExactHost() {
        assertTrue(mgr.addExclusionBySurt("europe", "http://(org,europe,france,)"));

        assertNull(mgr.groupFor("france.europe.org"));
        assertNull(mgr.groupFor("france.europe.org#443"));
        // the closing parenthesis stops at the host: sub-domains stay
        assertSame(group, mgr.groupFor("api.france.europe.org#443"));
        assertSame(group, mgr.groupFor("spain.europe.org#443"));
    }

    @Test
    public void excludeGroupMembersBySurtOnAParentDomainCoversTheWholeDomain() {
        assertTrue(mgr.addExclusionBySurt("europe", "(org,europe,"));
        assertNull(mgr.groupFor("france.europe.org#443"));
        assertNull(mgr.groupFor("spain.europe.org#443"));
    }

    @Test
    public void excludeGroupMembersBySurtIsCaseInsensitiveOnTheHost() {
        assertTrue(mgr.addExclusionBySurt("europe", "(ORG,Europe,France,"));
        assertNull(mgr.groupFor("france.europe.org#443"));
        assertNull(mgr.groupFor("France.Europe.ORG#443"));
    }

    @Test
    public void excludeGroupMembersBySurtRefusesAnEmptySurt() {
        assertFalse(mgr.addExclusionBySurt("europe", "()"));
        assertFalse(mgr.addExclusionBySurt("europe", "http://("));
        assertFalse(mgr.addExclusionBySurt("europe", "  "));
        assertTrue(group.getExcludeGroupMembersBySurt().isEmpty());
    }

    @Test
    public void exclusionWinsOverEveryMemberMatcher() {
        assertTrue(mgr.addMemberByHost("europe", "france.europe.org"));
        assertTrue(mgr.addMemberBySurt("europe", "france."));
        assertSame(group, mgr.groupFor("france.europe.org#443"));

        assertTrue(mgr.addExclusionByHost("europe", "france.europe.org"));

        assertNull(mgr.groupFor("france.europe.org#443"));
    }

    @Test
    public void exclusionWinsOverTheDecideRule() throws Exception {
        QueueGroup ruleGroup = new QueueGroup("regle");
        ruleGroup.setGroupMembersByDecideRule(rule("https?://.*\\.example\\.net/.*"));
        mgr.addGroup(ruleGroup);
        CrawlURI a = curi("https://a.example.net/x", "a.example.net#443");
        CrawlURI b = curi("https://b.example.net/x", "b.example.net#443");
        assertSame(ruleGroup, mgr.groupFor(a));
        assertSame(ruleGroup, mgr.groupFor(b));

        assertTrue(mgr.addExclusionByHost("regle", "a.example.net"));

        assertNull(mgr.groupFor(a));
        assertSame(ruleGroup, mgr.groupFor(b));
        assertEquals(Arrays.asList("b.example.net#443"), ruleGroup.memberKeys());
    }

    @Test
    public void decideRuleGroupThenExclusionThenLift() throws Exception {
        QueueGroup ruleGroup = new QueueGroup("regle");
        ruleGroup.setGroupMembersByDecideRule(rule("https?://.*\\.example\\.net/.*"));
        mgr.addGroup(ruleGroup);
        CrawlURI a = curi("https://a.example.net/x", "a.example.net#443");
        CrawlURI b = curi("https://b.example.net/x", "b.example.net#443");
        assertSame(ruleGroup, mgr.groupFor(a));
        assertSame(ruleGroup, mgr.groupFor(b));
        assertEquals(Arrays.asList("a.example.net#443", "b.example.net#443"),
                ruleGroup.memberKeys());

        assertTrue(mgr.addExclusionByHost("regle", "a.example.net"));

        assertNull(mgr.groupFor(a));
        assertSame(ruleGroup, mgr.groupFor(b));
        assertEquals(Arrays.asList("b.example.net#443"), ruleGroup.memberKeys());
        assertEquals(Arrays.asList("a.example.net"), ruleGroup.getExcludeGroupMembersByHost());

        assertTrue(mgr.removeExclusionByHost("regle", "a.example.net"));

        // the rule cannot be evaluated on the key alone
        assertNull(mgr.groupFor("a.example.net#443"));
        // resolved again with the CrawlURI
        assertSame(ruleGroup, mgr.groupFor(a));
        assertSame(ruleGroup, mgr.groupFor("a.example.net#443"));
    }

    @Test
    public void addingAnExclusionKeepsRuleAttachedQueuesOfOtherGroups()
            throws Exception {
        QueueGroup ruleGroup = new QueueGroup("regle");
        ruleGroup.setGroupMembersByDecideRule(rule("https?://.*\\.example\\.net/.*"));
        mgr.addGroup(ruleGroup);
        CrawlURI b = curi("https://b.example.net/x", "b.example.net#443");
        assertSame(ruleGroup, mgr.groupFor(b));

        // only the excluded queues are evicted, not the whole cache
        mgr.addExclusionByHost("europe", "france.europe.org");

        assertSame(ruleGroup, mgr.groupFor("b.example.net#443"));
        assertEquals(Arrays.asList("b.example.net#443"), ruleGroup.memberKeys());
    }

    @Test
    public void excludedQueueFallsIntoTheNextGroupThatSelectsIt() {
        QueueGroup fallback = new QueueGroup("fallback");
        fallback.setGroupMembersByRegex(Arrays.asList(Pattern.compile(".*\\.org")));
        mgr.addGroup(fallback);
        assertSame(group, mgr.groupFor("france.europe.org#443"));

        mgr.addExclusionByHost("europe", "france.europe.org");

        assertSame(fallback, mgr.groupFor("france.europe.org#443"));
        assertEquals(Arrays.asList("france.europe.org#443"), fallback.memberKeys());
        assertFalse(group.memberKeys().contains("france.europe.org#443"));
    }

    @Test
    public void removingTheExclusionBringsTheQueueBack() {
        mgr.addExclusionByHost("europe", "france.europe.org");
        assertNull(mgr.groupFor("france.europe.org#443"));

        assertTrue(mgr.removeExclusionByHost("europe", "france.europe.org"));

        assertSame(group, mgr.groupFor("france.europe.org#443"));
        assertTrue(group.memberKeys().contains("france.europe.org#443"));
        // second removal: nothing left
        assertFalse(mgr.removeExclusionByHost("europe", "france.europe.org"));
    }

    @Test
    public void removeExclusionByRegexAndSurt() {
        mgr.addExclusionByRegex("europe", "(.*\\.)?france\\.europe\\.org");
        mgr.addExclusionBySurt("europe", "(org,europe,spain,");
        assertNull(mgr.groupFor("api.france.europe.org#443"));
        assertNull(mgr.groupFor("spain.europe.org#443"));

        assertTrue(mgr.removeExclusionByRegex("europe", "(.*\\.)?france\\.europe\\.org"));
        assertSame(group, mgr.groupFor("api.france.europe.org#443"));
        assertNull(mgr.groupFor("spain.europe.org#443"));

        assertTrue(mgr.removeExclusionBySurt("europe", "(org,europe,spain,"));
        assertSame(group, mgr.groupFor("spain.europe.org#443"));
        assertFalse(mgr.removeExclusionBySurt("europe", "(org,europe,spain,"));
        assertFalse(mgr.removeExclusionByRegex("europe", "unknown"));
    }

    @Test
    public void exclusionRequiresTheExactTextToBeLifted() {
        mgr.addExclusionByHost("europe", "france.europe.org");

        // the queue name is not the configured exclusion
        assertFalse(mgr.removeExclusionByHost("europe", "france.europe.org#443"));
        assertNull(mgr.groupFor("france.europe.org#443"));
    }

    @Test
    public void duplicatesAndInvalidArgumentsAreRefused() {
        assertTrue(mgr.addExclusionByHost("europe", "france.europe.org"));
        assertFalse(mgr.addExclusionByHost("europe", "france.europe.org"));
        assertTrue(mgr.addExclusionByRegex("europe", "x.*"));
        assertFalse(mgr.addExclusionByRegex("europe", "x.*"));
        assertTrue(mgr.addExclusionBySurt("europe", "fr,"));
        assertFalse(mgr.addExclusionBySurt("europe", "fr,"));
        assertEquals(1, group.getExcludeGroupMembersByHost().size());
        assertEquals(1, group.getExcludeGroupMembersByRegex().size());
        assertEquals(1, group.getExcludeGroupMembersBySurt().size());

        assertFalse(mgr.addExclusionByHost("unknown", "a.fr"));
        assertFalse(mgr.addExclusionByHost("europe", null));
        assertFalse(mgr.addExclusionByHost("europe", ""));
        assertFalse(mgr.addExclusionByRegex(null, "a"));
        assertFalse(mgr.removeExclusionByHost("unknown", "a.fr"));
        assertFalse(mgr.removeExclusionByHost("europe", null));
    }

    @Test
    public void settersDropDuplicatesFromConfiguration() {
        group.setExcludeGroupMembersByHost(Arrays.asList("a.fr", "b.fr", "a.fr"));
        assertEquals(Arrays.asList("a.fr", "b.fr"), group.getExcludeGroupMembersByHost());
        group.setExcludeGroupMembersBySurt(Arrays.asList("fr,a,", "fr,a,"));
        assertEquals(1, group.getExcludeGroupMembersBySurt().size());
        group.setExcludeGroupMembersByRegex(Arrays.asList(
                Pattern.compile("a.*"), Pattern.compile("a.*")));
        assertEquals(1, group.getExcludeGroupMembersByRegex().size());
        group.setExcludeGroupMembersByHost(null);
        assertTrue(group.getExcludeGroupMembersByHost().isEmpty());
    }

    @Test
    public void exclusionsFromConfigurationApplyAtOnce() {
        QueueGroup configured = new QueueGroup("configured");
        configured.setGroupMembersByRegex(Arrays.asList(Pattern.compile(INCLUDE_REGEX)));
        configured.setExcludeGroupMembersByHost(Arrays.asList("france.europe.org"));
        assertTrue(configured.matches("spain.europe.org#443"));
        assertFalse(configured.matches("france.europe.org#443"));
        assertTrue(configured.isExcluded("france.europe.org"));
    }

    @Test
    public void exclusionDoesNotAffectMemberAddition() {
        mgr.addExclusionByHost("europe", "france.europe.org");
        // adding a member leaves the exclusion in place
        assertTrue(mgr.addMemberByHost("europe", "extra.org"));
        assertSame(group, mgr.groupFor("extra.org#443"));
        assertNull(mgr.groupFor("france.europe.org#443"));
        assertEquals(Arrays.asList("france.europe.org"), group.getExcludeGroupMembersByHost());
    }

    private static MatchesRegexDecideRule rule(String regex) {
        MatchesRegexDecideRule r = new MatchesRegexDecideRule();
        r.setRegex(Pattern.compile(regex));
        return r;
    }
}
