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

import java.util.Arrays;
import java.util.regex.Pattern;

import org.archive.modules.CrawlURI;
import org.archive.modules.deciderules.MatchesRegexDecideRule;
import org.archive.net.UURIFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * {@code excludeGroupMemberByName} takes a queue out of a group by name;
 * {@code addGroupMember} explicitly attaches it again.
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

        assertTrue(mgr.excludeGroupMember("europe", "france.europe.org#443"));

        assertNull(mgr.groupFor("france.europe.org"));
        assertNull(mgr.groupFor("france.europe.org#443"));
        assertNull(mgr.groupFor("france.europe.org#8080"));
        assertNull(mgr.groupFor("france.europe.org+2"));
        assertSame(group, mgr.groupFor("spain.europe.org#443"));
        assertEquals(Arrays.asList("spain.europe.org#443"), group.memberKeys());
        assertEquals(Arrays.asList("france.europe.org"),
                group.getExcludeByName());

        // lifting with another port variant of the same name works as well
        assertTrue(mgr.addGroupMember("europe", "france.europe.org#443"));

        assertSame(group, mgr.groupFor("france.europe.org"));
        assertSame(group, mgr.groupFor("france.europe.org#443"));
        assertSame(group, mgr.groupFor("france.europe.org#8080"));
        assertSame(group, mgr.groupFor("france.europe.org+2"));
        assertTrue(group.getExcludeByName().isEmpty());
    }

    @Test
    public void namedWithoutPortAlsoExcludesTheQueuesWithAPort() {
        discoverFrance();

        assertTrue(mgr.excludeGroupMember("europe", "france.europe.org"));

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

        assertTrue(mgr.excludeGroupMember("europe", "france.europe.org#443"));

        assertNull(mgr.groupFor("france.europe.org#443"));
        assertNull(mgr.groupFor("api.france.europe.org#443"));
        assertNull(mgr.groupFor("v2.api.france.europe.org"));
        // a different host that merely ends with the same letters stays in
        assertSame(group, mgr.groupFor("xfrance.europe.org#443"));
        assertEquals(Arrays.asList("xfrance.europe.org#443"), group.memberKeys());

        assertTrue(mgr.addGroupMember("europe", "france.europe.org#443"));

        assertSame(group, mgr.groupFor("france.europe.org#443"));
        assertSame(group, mgr.groupFor("api.france.europe.org#443"));
        assertSame(group, mgr.groupFor("v2.api.france.europe.org"));
    }

    @Test
    public void aSubDomainCanBeExcludedOnItsOwn() {
        mgr.groupFor("france.europe.org#443");
        mgr.groupFor("api.france.europe.org#443");

        assertTrue(mgr.excludeGroupMember("europe", "api.france.europe.org"));

        assertSame(group, mgr.groupFor("france.europe.org#443"));
        assertNull(mgr.groupFor("api.france.europe.org#443"));
    }

    @Test
    public void membershipIsAlsoTrueWhenOnlyASubDomainIsMember() {
        mgr.groupFor("api.france.europe.org#443");

        // france.europe.org itself is not a member, but its sub-domain is
        assertTrue(mgr.excludeGroupMember("europe", "france.europe.org"));
        assertNull(mgr.groupFor("api.france.europe.org#443"));
    }

    @Test
    public void nameIsCaseInsensitive() {
        mgr.groupFor("france.europe.org#443");

        assertTrue(mgr.excludeGroupMember("europe", "France.Europe.org"));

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
        assertTrue(surtMgr.excludeGroupMember("surt", "org,europe,france,#443"));

        assertNull(surtMgr.groupFor("org,europe,france,"));
        assertNull(surtMgr.groupFor("org,europe,france,#8080"));
        assertSame(surtGroup, surtMgr.groupFor("org,europe,spain,"));
        // sub-domains (SURT keys that start with the name) are excluded too
        assertNull(surtMgr.groupFor("org,europe,france,api,"));
        assertSame(surtGroup, surtMgr.groupFor("org,europe,franceville,"));
        assertEquals(Arrays.asList("org,europe,france,"),
                surtGroup.getExcludeByName());
        assertFalse(surtMgr.excludeGroupMember("surt", "org,europe,france"));

        assertTrue(surtMgr.addGroupMember("surt", "org,europe,france,#8080"));
        assertSame(surtGroup, surtMgr.groupFor("org,europe,france,#8080"));
    }

    @Test
    public void refusals() {
        mgr.groupFor("france.europe.org#443");

        assertFalse(mgr.excludeGroupMember("nope", "france.europe.org#443"));
        assertFalse(mgr.excludeGroupMember("europe", null));
        assertFalse(mgr.excludeGroupMember("europe", ""));
        assertFalse(mgr.excludeGroupMember("europe", "#443"));
        // not a member of the group
        assertFalse(mgr.excludeGroupMember("europe", "other.example.com#443"));
        assertTrue(group.getExcludeByName().isEmpty());

        assertTrue(mgr.excludeGroupMember("europe", "france.europe.org#443"));
        // already excluded, whatever the port
        assertFalse(mgr.excludeGroupMember("europe", "france.europe.org#443"));
        assertFalse(mgr.excludeGroupMember("europe", "france.europe.org"));

        assertTrue(mgr.addGroupMember("europe", "france.europe.org#443"));
        assertTrue(group.getExcludeByName().isEmpty());
    }

    @Test
    public void cannotExcludeAQueueResolvedToAnEarlierGroup() {
        QueueGroup first = new QueueGroup("first");
        first.setGroupMembersByRegex(
                Arrays.asList(Pattern.compile(".*\\.europe\\.org")));
        QueueGroup second = new QueueGroup("second");
        second.setGroupMembersByRegex(
                Arrays.asList(Pattern.compile(".*\\.europe\\.org")));
        QueueGroupManager manager = new QueueGroupManager();
        manager.addGroup(first);
        manager.addGroup(second);

        assertSame(first, manager.groupFor("france.europe.org#443"));

        assertFalse(manager.excludeGroupMember("second", "france.europe.org#443"));
        assertTrue(second.getExcludeByName().isEmpty());
    }

    @Test
    public void cannotExcludeASubDomainAlreadyCoveredByAnExclusion() {
        mgr.groupFor("france.europe.org#443");
        mgr.groupFor("api.france.europe.org#443");
        assertTrue(mgr.excludeGroupMember("europe", "france.europe.org#443"));
        java.util.List<String> exclusions = new java.util.ArrayList<String>(
                group.getExcludeByName());

        assertFalse(mgr.excludeGroupMember("europe", "api.france.europe.org#443"));
        assertEquals(exclusions, group.getExcludeByName());
    }

    @Test
    public void excludingFromAGroupThatDoesNotExistReturnsFalse() {
        mgr.groupFor("france.europe.org#443");

        assertFalse(mgr.excludeGroupMember("nope", "france.europe.org#443"));
        assertFalse(mgr.excludeGroupMember(null, "france.europe.org#443"));
        assertFalse(mgr.excludeGroupMember("", "france.europe.org#443"));
        // group names are case-sensitive
        assertFalse(mgr.excludeGroupMember("Europe", "france.europe.org#443"));
        // nothing changed
        assertTrue(group.getExcludeByName().isEmpty());
        assertSame(group, mgr.groupFor("france.europe.org#443"));

        // a group removed at runtime no longer exists
        assertTrue(mgr.removeGroup("europe"));
        assertFalse(mgr.excludeGroupMember("europe", "france.europe.org#443"));
        assertTrue(group.getExcludeByName().isEmpty());
        assertFalse(mgr.removeGroup("europe"));

        // a manager without any group
        QueueGroupManager empty = new QueueGroupManager();
        assertFalse(empty.excludeGroupMember("europe", "france.europe.org#443"));
        empty.setGroups(null);
        assertFalse(empty.excludeGroupMember("europe", "france.europe.org#443"));
    }

    @Test
    public void aQueueNotYetDiscoveredButSelectedByAMatcherCannotBeExcluded() {
        String classKey = "france.europe.org#443";

        assertFalse(mgr.excludeGroupMember("europe", classKey));
        assertTrue(group.getExcludeByName().isEmpty());

        assertSame(group, mgr.groupFor(classKey));
        assertTrue(mgr.excludeGroupMember("europe", classKey));
        assertNull(mgr.groupFor(classKey));
    }

    @Test
    public void excludedQueueFallsIntoTheNextGroupThatSelectsIt() {
        QueueGroup fallback = new QueueGroup("fallback");
        fallback.setGroupMembersByHost(Arrays.asList("france.europe.org"));
        mgr.addGroup(fallback);
        assertSame(group, mgr.groupFor("france.europe.org#443"));

        assertTrue(mgr.excludeGroupMember("europe", "france.europe.org"));
        assertSame(fallback, mgr.groupFor("france.europe.org#443"));

        assertTrue(mgr.addGroupMember("europe", "france.europe.org#443"));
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

        assertTrue(mgr.excludeGroupMember("regle", "a.example.net"));

        assertNull(mgr.groupFor(a));
        assertNull(mgr.groupFor("a.example.net#443"));
        assertSame(ruleGroup, mgr.groupFor(b));
        assertEquals(Arrays.asList("b.example.net#443"), ruleGroup.memberKeys());

        assertTrue(mgr.addGroupMember("regle", "a.example.net#443"));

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

        assertTrue(mgr.excludeGroupMember("regle", "a.example.net"));
        assertEquals(Arrays.asList("b.example.net#443"), ruleGroup.memberKeys());

        assertTrue(mgr.addGroupMember("regle", "a.example.net#443"));

        assertSame(ruleGroup, mgr.groupFor("a.example.net#443"));
        assertSame(ruleGroup, mgr.groupFor("a.example.net"));
        assertSame(ruleGroup, mgr.groupFor("v2.a.example.net#443"));
        assertSame(ruleGroup, mgr.groupFor("b.example.net#443"));
        assertEquals(4, ruleGroup.memberKeys().size());
    }


    @Test
    public void otherGroupsKeepTheirRuleAttachedQueues() throws Exception {
        QueueGroup ruleGroup = new QueueGroup("regle");
        ruleGroup.setGroupMembersByDecideRule(rule("https?://.*\\.example\\.net/.*"));
        mgr.addGroup(ruleGroup);
        CrawlURI b = curi("https://b.example.net/x", "b.example.net#443");
        assertSame(ruleGroup, mgr.groupFor(b));
        mgr.groupFor("france.europe.org#443");

        assertTrue(mgr.excludeGroupMember("europe", "france.europe.org#443"));

        assertSame(ruleGroup, mgr.groupFor("b.example.net#443"));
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
