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
 * {@code excludeGroupMemberByName} / {@code removeExclusionByName}: take a
 * queue out of a group by name, whatever its port, then put it back.
 */
public class QueueGroupExcludeByNameTest {

    private QueueGroupManager mgr;
    private QueueGroup group;

    @BeforeEach
    public void setUp() {
        mgr = new QueueGroupManager();
        group = new QueueGroup("europe");
        group.setGroupMembersByRegex(
                Arrays.asList(Pattern.compile(".*\\.europe\\.org")));
        mgr.addGroup(group);
    }

    private static CrawlURI curi(String uri, String classKey) throws Exception {
        CrawlURI c = new CrawlURI(UURIFactory.getInstance(uri));
        c.setClassKey(classKey);
        return c;
    }

    private static MatchesRegexDecideRule rule(String regex) {
        MatchesRegexDecideRule r = new MatchesRegexDecideRule();
        r.setRegex(Pattern.compile(regex));
        return r;
    }

    private void discoverFrance() {
        mgr.groupFor("france.europe.org");
        mgr.groupFor("france.europe.org#443");
        mgr.groupFor("france.europe.org#8080");
        mgr.groupFor("france.europe.org+2");
        mgr.groupFor("spain.europe.org#443");
    }

    @Test
    public void namedWithPortExcludesEveryPortVariantThenPutBack() {
        discoverFrance();

        assertTrue(mgr.excludeGroupMemberByName("europe", "france.europe.org#443"));

        assertNull(mgr.groupFor("france.europe.org"));
        assertNull(mgr.groupFor("france.europe.org#443"));
        assertNull(mgr.groupFor("france.europe.org#8080"));
        assertNull(mgr.groupFor("france.europe.org+2"));
        assertSame(group, mgr.groupFor("spain.europe.org#443"));
        assertEquals(Arrays.asList("spain.europe.org#443"), group.memberKeys());
        assertEquals(Arrays.asList("france.europe.org"),
                group.getExcludeByName());

        // lifting with another port variant of the same name works as well
        assertTrue(mgr.removeExclusionByName("europe", "france.europe.org#80"));

        assertSame(group, mgr.groupFor("france.europe.org"));
        assertSame(group, mgr.groupFor("france.europe.org#443"));
        assertSame(group, mgr.groupFor("france.europe.org#8080"));
        assertSame(group, mgr.groupFor("france.europe.org+2"));
        assertTrue(group.getExcludeByName().isEmpty());
    }

    @Test
    public void namedWithoutPortAlsoExcludesTheQueuesWithAPort() {
        discoverFrance();

        assertTrue(mgr.excludeGroupMemberByName("europe", "france.europe.org"));

        assertNull(mgr.groupFor("france.europe.org"));
        assertNull(mgr.groupFor("france.europe.org#443"));
        assertNull(mgr.groupFor("france.europe.org#8080"));
        assertNull(mgr.groupFor("france.europe.org+2"));
        assertSame(group, mgr.groupFor("spain.europe.org#443"));
    }

    @Test
    public void subDomainsAreExcludedToo() {
        mgr.groupFor("france.europe.org#443");
        mgr.groupFor("api.france.europe.org#443");
        mgr.groupFor("v2.api.france.europe.org");
        mgr.groupFor("xfrance.europe.org#443");

        assertTrue(mgr.excludeGroupMemberByName("europe", "france.europe.org#443"));

        assertNull(mgr.groupFor("france.europe.org#443"));
        assertNull(mgr.groupFor("api.france.europe.org#443"));
        assertNull(mgr.groupFor("v2.api.france.europe.org"));
        // a different host that merely ends with the same letters stays in
        assertSame(group, mgr.groupFor("xfrance.europe.org#443"));
        assertEquals(Arrays.asList("xfrance.europe.org#443"), group.memberKeys());

        assertTrue(mgr.removeExclusionByName("europe", "france.europe.org"));

        assertSame(group, mgr.groupFor("france.europe.org#443"));
        assertSame(group, mgr.groupFor("api.france.europe.org#443"));
        assertSame(group, mgr.groupFor("v2.api.france.europe.org"));
    }

    @Test
    public void aSubDomainCanBeExcludedOnItsOwn() {
        mgr.groupFor("france.europe.org#443");
        mgr.groupFor("api.france.europe.org#443");

        assertTrue(mgr.excludeGroupMemberByName("europe", "api.france.europe.org"));

        assertSame(group, mgr.groupFor("france.europe.org#443"));
        assertNull(mgr.groupFor("api.france.europe.org#443"));
    }

    @Test
    public void membershipIsAlsoTrueWhenOnlyASubDomainIsMember() {
        mgr.groupFor("api.france.europe.org#443");

        // france.europe.org itself is not a member, but its sub-domain is
        assertTrue(mgr.excludeGroupMemberByName("europe", "france.europe.org"));
        assertNull(mgr.groupFor("api.france.europe.org#443"));
    }

    @Test
    public void nameIsCaseInsensitive() {
        mgr.groupFor("france.europe.org#443");

        assertTrue(mgr.excludeGroupMemberByName("europe", "France.Europe.org"));

        assertNull(mgr.groupFor("france.europe.org#443"));
    }

    @Test
    public void worksWithSurtKeysOfTheSurtPolicy() {
        QueueGroup surtGroup = new QueueGroup("surt");
        surtGroup.setGroupMembersBySurt(Arrays.asList("(org,europe,"));
        QueueGroupManager surtMgr = new QueueGroupManager();
        surtMgr.addGroup(surtGroup);
        assertSame(surtGroup, surtMgr.groupFor("org,europe,france,"));
        assertSame(surtGroup, surtMgr.groupFor("org,europe,france,#8080"));
        assertSame(surtGroup, surtMgr.groupFor("org,europe,spain,"));

        // port and missing trailing comma are both tolerated
        assertTrue(surtMgr.excludeGroupMemberByName("surt", "org,europe,france,#443"));

        assertNull(surtMgr.groupFor("org,europe,france,"));
        assertNull(surtMgr.groupFor("org,europe,france,#8080"));
        assertSame(surtGroup, surtMgr.groupFor("org,europe,spain,"));
        // sub-domains (SURT keys that start with the name) are excluded too
        assertNull(surtMgr.groupFor("org,europe,france,api,"));
        assertSame(surtGroup, surtMgr.groupFor("org,europe,franceville,"));
        assertEquals(Arrays.asList("org,europe,france,"),
                surtGroup.getExcludeByName());
        assertFalse(surtMgr.excludeGroupMemberByName("surt", "org,europe,france"));

        assertTrue(surtMgr.removeExclusionByName("surt", "org,europe,france"));
        assertSame(surtGroup, surtMgr.groupFor("org,europe,france,#8080"));
    }

    @Test
    public void refusals() {
        mgr.groupFor("france.europe.org#443");

        assertFalse(mgr.excludeGroupMemberByName("nope", "france.europe.org#443"));
        assertFalse(mgr.excludeGroupMemberByName("europe", null));
        assertFalse(mgr.excludeGroupMemberByName("europe", ""));
        assertFalse(mgr.excludeGroupMemberByName("europe", "#443"));
        // not a member of the group
        assertFalse(mgr.excludeGroupMemberByName("europe", "other.example.com#443"));
        assertTrue(group.getExcludeByName().isEmpty());

        assertTrue(mgr.excludeGroupMemberByName("europe", "france.europe.org#443"));
        // already excluded, whatever the port
        assertFalse(mgr.excludeGroupMemberByName("europe", "france.europe.org#443"));
        assertFalse(mgr.excludeGroupMemberByName("europe", "france.europe.org"));

        assertFalse(mgr.removeExclusionByName("nope", "france.europe.org"));
        assertFalse(mgr.removeExclusionByName("europe", null));
        // never excluded
        assertFalse(mgr.removeExclusionByName("europe", "spain.europe.org"));
        assertTrue(mgr.removeExclusionByName("europe", "france.europe.org"));
        // second lift
        assertFalse(mgr.removeExclusionByName("europe", "france.europe.org"));
    }

    @Test
    public void aQueueNotYetDiscoveredButSelectedByAMatcherCanBeExcluded() {
        assertTrue(mgr.excludeGroupMemberByName("europe", "france.europe.org#443"));

        assertNull(mgr.groupFor("france.europe.org#443"));
    }

    @Test
    public void excludedQueueFallsIntoTheNextGroupThatSelectsIt() {
        QueueGroup fallback = new QueueGroup("fallback");
        fallback.setGroupMembersByHost(Arrays.asList("france.europe.org"));
        mgr.addGroup(fallback);
        assertSame(group, mgr.groupFor("france.europe.org#443"));

        assertTrue(mgr.excludeGroupMemberByName("europe", "france.europe.org"));
        assertSame(fallback, mgr.groupFor("france.europe.org#443"));

        assertTrue(mgr.removeExclusionByName("europe", "france.europe.org"));
        assertSame(group, mgr.groupFor("france.europe.org#443"));
        assertFalse(fallback.memberKeys().contains("france.europe.org#443"));
    }

    @Test
    public void decideRuleGroupKeepsTheOtherQueues() throws Exception {
        QueueGroup ruleGroup = new QueueGroup("regle");
        ruleGroup.setGroupMembersByDecideRule(rule("https?://.*\\.example\\.net/.*"));
        mgr.addGroup(ruleGroup);
        CrawlURI a = curi("https://a.example.net/x", "a.example.net#443");
        CrawlURI b = curi("https://b.example.net/x", "b.example.net#443");
        assertSame(ruleGroup, mgr.groupFor(a));
        assertSame(ruleGroup, mgr.groupFor(b));

        assertTrue(mgr.excludeGroupMemberByName("regle", "a.example.net"));

        assertNull(mgr.groupFor(a));
        assertNull(mgr.groupFor("a.example.net#443"));
        assertSame(ruleGroup, mgr.groupFor(b));
        assertEquals(Arrays.asList("b.example.net#443"), ruleGroup.memberKeys());

        assertTrue(mgr.removeExclusionByName("regle", "a.example.net#443"));

        // the rule cannot be evaluated from a classKey alone, yet the queue
        // is attached again at once, without waiting for an enqueue
        assertSame(ruleGroup, mgr.groupFor("a.example.net#443"));
        assertEquals(Arrays.asList("b.example.net#443", "a.example.net#443"),
                ruleGroup.memberKeys());
        assertTrue(ruleGroup.getSuspendedMembers().isEmpty());
    }

    @Test
    public void decideRuleGroupPutsBackEverySuspendedQueueOfTheName()
            throws Exception {
        QueueGroup ruleGroup = new QueueGroup("regle");
        ruleGroup.setGroupMembersByDecideRule(rule("https?://.*\\.example\\.net/.*"));
        mgr.addGroup(ruleGroup);
        CrawlURI a = curi("https://a.example.net/x", "a.example.net#443");
        CrawlURI a2 = curi("http://a.example.net/x", "a.example.net");
        CrawlURI sub = curi("https://v2.a.example.net/x", "v2.a.example.net#443");
        CrawlURI b = curi("https://b.example.net/x", "b.example.net#443");
        for (CrawlURI c : Arrays.asList(a, a2, sub, b)) {
            assertSame(ruleGroup, mgr.groupFor(c));
        }

        assertTrue(mgr.excludeGroupMemberByName("regle", "a.example.net"));
        assertEquals(Arrays.asList("b.example.net#443"), ruleGroup.memberKeys());

        assertTrue(mgr.removeExclusionByName("regle", "a.example.net"));

        assertSame(ruleGroup, mgr.groupFor("a.example.net#443"));
        assertSame(ruleGroup, mgr.groupFor("a.example.net"));
        assertSame(ruleGroup, mgr.groupFor("v2.a.example.net#443"));
        assertSame(ruleGroup, mgr.groupFor("b.example.net#443"));
        assertEquals(4, ruleGroup.memberKeys().size());
    }

    @Test
    public void decideRuleQueueStaysOutWhileAnotherExclusionHidesIt()
            throws Exception {
        QueueGroup ruleGroup = new QueueGroup("regle");
        ruleGroup.setGroupMembersByDecideRule(rule("https?://.*\\.example\\.net/.*"));
        mgr.addGroup(ruleGroup);
        CrawlURI a = curi("https://a.example.net/x", "a.example.net#443");
        assertSame(ruleGroup, mgr.groupFor(a));
        assertTrue(mgr.excludeGroupMemberByName("regle", "a.example.net"));
        assertTrue(mgr.addExclusionByHost("regle", "a.example.net"));

        assertTrue(mgr.removeExclusionByName("regle", "a.example.net"));

        assertNull(mgr.groupFor("a.example.net#443"));
        assertTrue(ruleGroup.memberKeys().isEmpty());

        // lifting the host exclusion does not bring it back (only
        // removeExclusionByName does): it rejoins at its next enqueue
        assertTrue(mgr.removeExclusionByHost("regle", "a.example.net"));
        assertNull(mgr.groupFor("a.example.net#443"));
        assertSame(ruleGroup, mgr.groupFor(a));
    }

    @Test
    public void otherGroupsKeepTheirRuleAttachedQueues() throws Exception {
        QueueGroup ruleGroup = new QueueGroup("regle");
        ruleGroup.setGroupMembersByDecideRule(rule("https?://.*\\.example\\.net/.*"));
        mgr.addGroup(ruleGroup);
        CrawlURI b = curi("https://b.example.net/x", "b.example.net#443");
        assertSame(ruleGroup, mgr.groupFor(b));
        mgr.groupFor("france.europe.org#443");

        assertTrue(mgr.excludeGroupMemberByName("europe", "france.europe.org#443"));

        assertSame(ruleGroup, mgr.groupFor("b.example.net#443"));
    }

    @Test
    public void exclusionByNameIsListedInTheSummary() {
        TestFrontier frontier = new TestFrontier();
        frontier.setQueueGroupManager(mgr);
        frontier.allQueues = new ObjectIdentityMemCache<WorkQueue>(701, .9f, 100);
        mgr.groupFor("france.europe.org#443");
        mgr.excludeGroupMemberByName("europe", "france.europe.org#443");

        StringWriter sw = new StringWriter();
        PrintWriter pw = new PrintWriter(sw);
        frontier.appendQueueGroupReport(pw);
        pw.flush();

        assertTrue(sw.toString().contains(
                "excluded by name (1):\n     - france.europe.org\n"),
                sw.toString());
    }

    @Test
    public void setterNormalizesAndRemovesDuplicates() {
        group.setExcludeByName(Arrays.asList("A.fr#443", "a.fr", "", null,
                "b.fr+2", "fr,c,"));
        assertEquals(Arrays.asList("a.fr", "b.fr", "fr,c,"),
                group.getExcludeByName());
        assertTrue(group.isExcluded("a.fr#8080"));
        assertTrue(group.isExcluded("fr,c,#443"));
        assertTrue(group.isExcluded("www.a.fr#443"));
        assertFalse(group.isExcluded("aa.fr#443"));
        group.setExcludeByName(null);
        assertTrue(group.getExcludeByName().isEmpty());
    }
}
