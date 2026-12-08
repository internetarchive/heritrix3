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

import org.archive.crawler.frontier.QueueGroupHotSwapTest.StubQueue;
import org.archive.crawler.frontier.QueueGroupHotSwapTest.TestFrontier;
import org.archive.modules.CrawlURI;
import org.archive.modules.deciderules.MatchesRegexDecideRule;
import org.archive.net.UURIFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Concrete cases where {@code removeMemberBy*} does not have the effect an
 * operator may expect (see {@code analyse/ANALYSE_RETOURS_SUPPRESSION_MEMBRES.md},
 * section "Cas concrets").
 *
 * <p>These are characterization tests: each one pins the behaviour of the
 * current code so the case is reproducible. When a test asserts a behaviour
 * that is arguably a defect, the comment says so; fixing the code means
 * changing that assertion deliberately.</p>
 *
 * <p>Common scenario: group {@code groupe1} is configured with the host
 * {@code www.oreadiffusion.fr}; the discovered queue key is
 * {@code www.oreadiffusion.fr#443}.</p>
 */
public class QueueGroupRemoveMemberCasesTest {

    private static final String HOST = "www.oreadiffusion.fr";
    private static final String KEY = "www.oreadiffusion.fr#443";

    private QueueGroupManager mgr;
    private QueueGroup group;
    private TestFrontier frontier;

    @BeforeEach
    public void setUp() {
        mgr = new QueueGroupManager();
        group = new QueueGroup("groupe1");
        group.setMaxParallelInGroup(1);
        group.setGroupMinDelayMs(0);
        group.setGroupMembersByHost(Arrays.asList(HOST));
        mgr.addGroup(group);
        frontier = new TestFrontier();
        frontier.setQueueGroupManager(mgr);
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

    // ------------------------------------------------------------------
    // A. the method returns false: nothing is removed
    // ------------------------------------------------------------------

    @Test
    public void case1_removeByHostWithQueueNameInsteadOfConfiguredHost() {
        assertSame(group, mgr.groupFor(KEY));

        // the argument is the queue key, not the configured criterion
        assertFalse(mgr.removeMemberByHost("groupe1", KEY));

        assertSame(group, mgr.groupFor(KEY));
        assertTrue(group.memberKeys().contains(KEY));
        // whereas the configured criterion is accepted
        assertTrue(mgr.removeMemberByHost("groupe1", HOST));
        assertNull(mgr.groupFor(KEY));
    }

    @Test
    public void case2_removeBySurtRequiresTheExactConfiguredPrefix() {
        assertTrue(mgr.addMemberBySurt("groupe1", "fr,oreadiffusion,"));
        assertSame(group, mgr.groupFor("fr,oreadiffusion,www,"));

        // longer prefix (the queue key): comparison is exact, not prefix-based
        assertFalse(mgr.removeMemberBySurt("groupe1", "fr,oreadiffusion,www,"));
        // shorter prefix: same
        assertFalse(mgr.removeMemberBySurt("groupe1", "fr,oreadiffusion"));

        assertSame(group, mgr.groupFor("fr,oreadiffusion,www,"));
        assertTrue(mgr.removeMemberBySurt("groupe1", "fr,oreadiffusion,"));
    }

    @Test
    public void case3_removeByRegexComparesThePatternTextNotItsMeaning() {
        assertTrue(mgr.addMemberByRegex("groupe1", "www\\.oreadiffusion\\.fr"));
        assertTrue(group.getGroupMembersByRegex().size() == 1);

        // same regex semantically matching, but not the same text
        assertFalse(mgr.removeMemberByRegex("groupe1", "www.oreadiffusion.fr"));
        assertFalse(mgr.removeMemberByRegex("groupe1", KEY));

        assertTrue(group.getGroupMembersByRegex().size() == 1);
        assertTrue(mgr.removeMemberByRegex("groupe1", "www\\.oreadiffusion\\.fr"));
        assertTrue(group.getGroupMembersByRegex().isEmpty());
    }

    @Test
    public void case4_groupNameIsCaseSensitive() {
        assertSame(group, mgr.groupFor(KEY));

        assertFalse(mgr.removeMemberByHost("Groupe1", HOST));
        assertFalse(mgr.removeMemberByHost("groupe1 ", HOST));
        assertFalse(mgr.removeMemberByHost(null, HOST));

        assertSame(group, mgr.groupFor(KEY));
    }

    @Test
    public void case5_hostComparisonIsExactAndCaseSensitive() {
        assertSame(group, mgr.groupFor(KEY));

        assertFalse(mgr.removeMemberByHost("groupe1", "WWW.Oreadiffusion.fr"));
        assertFalse(mgr.removeMemberByHost("groupe1", HOST + " "));
        assertFalse(mgr.removeMemberByHost("groupe1", null));

        assertEquals(Arrays.asList(HOST), group.getGroupMembersByHost());
        assertSame(group, mgr.groupFor(KEY));
    }

    // ------------------------------------------------------------------
    // B. the method returns true but the queue stays in the group
    // ------------------------------------------------------------------

    @Test
    public void case6_overlappingMatchersKeepTheQueueInTheGroup() {
        assertTrue(mgr.addMemberByRegex("groupe1", ".*\\.fr"));
        assertSame(group, mgr.groupFor(KEY));

        assertTrue(mgr.removeMemberByHost("groupe1", HOST));

        // true was returned, but the regex still selects the queue
        assertSame(group, mgr.groupFor(KEY));
        assertTrue(group.memberKeys().contains(KEY));
    }

    @Test
    public void case7_duplicateMatcherIsRejectedSoOneRemovalIsEnough() {
        assertTrue(mgr.addMemberByHost("groupe1", "x.fr"));
        // second addition is refused: no duplicate in the list
        assertFalse(mgr.addMemberByHost("groupe1", "x.fr"));
        assertEquals(1, group.getGroupMembersByHost().stream()
                .filter("x.fr"::equals).count());
        assertSame(group, mgr.groupFor("x.fr#443"));

        assertTrue(mgr.removeMemberByHost("groupe1", "x.fr"));

        // a single removal is enough: the queue leaves the group
        assertNull(mgr.groupFor("x.fr#443"));
        // second call: nothing left
        assertFalse(mgr.removeMemberByHost("groupe1", "x.fr"));
    }

    @Test
    public void case7b_duplicateRegexAndSurtAreRejectedToo() {
        assertTrue(mgr.addMemberByRegex("groupe1", ".*\\.fr"));
        assertFalse(mgr.addMemberByRegex("groupe1", ".*\\.fr"));
        assertEquals(1, group.getGroupMembersByRegex().size());

        assertTrue(mgr.addMemberBySurt("groupe1", "fr,x,"));
        assertFalse(mgr.addMemberBySurt("groupe1", "fr,x,"));
        assertEquals(1, group.getGroupMembersBySurt().size());
    }

    @Test
    public void case7c_settersDropDuplicatesFromConfiguration() {
        group.setGroupMembersByHost(Arrays.asList("x.fr", "y.fr", "x.fr"));
        assertEquals(Arrays.asList("x.fr", "y.fr"), group.getGroupMembersByHost());

        group.setGroupMembersBySurt(Arrays.asList("fr,x,", "fr,x,"));
        assertEquals(1, group.getGroupMembersBySurt().size());

        group.setGroupMembersByRegex(Arrays.asList(
                Pattern.compile(".*\\.fr"), Pattern.compile(".*\\.fr")));
        assertEquals(1, group.getGroupMembersByRegex().size());
    }

    @Test
    public void case8_aDecideRuleCannotBeTargetedByAnyRemoveMember() throws Exception {
        QueueGroup ruleGroup = new QueueGroup("regle");
        String regex = "https?://.*\\.example\\.net/.*";
        ruleGroup.setGroupMembersByDecideRule(rule(regex));
        mgr.addGroup(ruleGroup);
        String key = "news.example.net#443";
        assertSame(ruleGroup, mgr.groupFor(curi("https://news.example.net/a", key)));

        // none of the three methods can name the rule
        assertFalse(mgr.removeMemberByRegex("regle", regex));
        assertFalse(mgr.removeMemberByHost("regle", "news.example.net"));
        assertFalse(mgr.removeMemberBySurt("regle", "net,example,news,"));

        assertSame(ruleGroup, mgr.groupFor(key));
        assertTrue(ruleGroup.memberKeys().contains(key));
    }

    @Test
    public void case9_removingAnyMatcherDropsRuleOnlyMembersOfEveryGroup()
            throws Exception {
        // groupe1 (host matcher) + two rule-only groups
        QueueGroup ruleGroup = new QueueGroup("regle");
        ruleGroup.setGroupMembersByDecideRule(
                rule("https?://.*\\.example\\.net/.*"));
        ruleGroup.setGroupMembersByHost(Arrays.asList("unused.example"));
        QueueGroup otherRuleGroup = new QueueGroup("autre");
        otherRuleGroup.setGroupMembersByDecideRule(
                rule("https?://.*\\.example\\.org/.*"));
        mgr.addGroup(ruleGroup);
        mgr.addGroup(otherRuleGroup);

        String key = "news.example.net#443";
        String otherKey = "news.example.org#443";
        assertSame(ruleGroup, mgr.groupFor(curi("https://news.example.net/a", key)));
        assertSame(otherRuleGroup,
                mgr.groupFor(curi("https://news.example.org/a", otherKey)));
        assertTrue(ruleGroup.memberKeys().contains(key));

        // an unrelated operator action on another matcher of "regle"
        assertTrue(mgr.removeMemberByHost("regle", "unused.example"));

        // the rule-selected queue of the SAME group left the rotation ...
        assertFalse(ruleGroup.memberKeys().contains(key));
        // ... and, by key alone, nobody resolves it any more
        assertNull(mgr.groupFor(key));
        // the cache invalidation also wiped the persisted association of
        // the other, untouched, group
        assertFalse(mgr.persistedMembership().containsKey(otherKey));
        assertNull(mgr.groupFor(otherKey));
        // (the queue is grouped again only when a URI is enqueued)
        assertSame(ruleGroup, mgr.groupFor(curi("https://news.example.net/b", key)));
    }

    // ------------------------------------------------------------------
    // C. the queue leaves the group but does not progress
    // ------------------------------------------------------------------

    private StubQueue queue(String key) {
        StubQueue q = frontier.addQueue(key);
        frontier.groupFor(q);
        return q;
    }

    @Test
    public void case10_parkedQueueWaitsForTheSlotHolderEvenAfterRemoval() {
        mgr.addMemberByHost("groupe1", "a.fr");
        StubQueue holder = queue("a.fr#443");
        queue(KEY);
        long now = 1_000_000L;
        group.acquire();
        holder.setAcquiredGroup(group);
        group.park(KEY);

        assertTrue(mgr.removeMemberByHost("groupe1", HOST));

        // the safety net does nothing while the slot is held
        frontier.wakeParkedGroupQueues(now);
        assertEquals(1, group.getWaitingCount());
        assertFalse(frontier.ready().contains(KEY));

        // only the end of the holder's fetch hands it back
        frontier.releaseGroup(holder, now, 0);
        assertEquals(0, group.getWaitingCount());
        assertTrue(frontier.ready().contains(KEY));
    }

    @Test
    public void case11_nonPositiveMaxParallelNeverOpensTheGateNorTheSafetyNet() {
        queue(KEY);
        group.setMaxParallelInGroup(0);
        long now = 1_000_000L;
        assertFalse(group.canProceed(now));
        group.park(KEY);

        assertTrue(mgr.removeMemberByHost("groupe1", HOST));
        frontier.wakeParkedGroupQueues(now);

        // still parked, never put back in circulation
        assertEquals(1, group.getWaitingCount());
        assertFalse(frontier.ready().contains(KEY));

        group.setMaxParallelInGroup(-1);
        assertFalse(group.canProceed(now));
    }

    @Test
    public void case12_removeGroupStrandsAllButOneParkedQueue() {
        mgr.addMemberByHost("groupe1", "a.fr");
        mgr.addMemberByHost("groupe1", "b.fr");
        mgr.addMemberByHost("groupe1", "c.fr");
        StubQueue holder = queue("a.fr#443");
        queue("b.fr#443");
        queue("c.fr#443");
        long now = 1_000_000L;
        group.acquire();
        holder.setAcquiredGroup(group);
        group.park("b.fr#443");
        group.park("c.fr#443");

        assertTrue(mgr.removeGroup("groupe1"));
        frontier.releaseGroup(holder, now, 0);

        // one parked queue is handed back by the release of the old group
        assertTrue(frontier.ready().contains("b.fr#443"));
        // the other stays in the old group's waiting list...
        assertEquals(1, group.getWaitingCount());
        // ...which the safety net no longer visits (group not configured)
        frontier.wakeParkedGroupQueues(now);
        assertEquals(1, group.getWaitingCount());
        assertFalse(frontier.ready().contains("c.fr#443"));
    }

    // ------------------------------------------------------------------
    // D. QueueGroup.forgetMember (former "forgetMember" operation)
    // ------------------------------------------------------------------

    @Test
    public void case13_forgetMemberDoesNotMatchTheHostWithoutPortSuffix() {
        assertSame(group, mgr.groupFor(KEY));

        assertFalse(group.forgetMember(HOST));

        assertTrue(group.memberKeys().contains(KEY));
    }

    @Test
    public void case14_forgetMemberWithExactKeyHidesTheQueueButNotTheGate() {
        assertSame(group, mgr.groupFor(KEY));

        assertTrue(group.forgetMember(KEY));

        // gone from the report / rotation ...
        assertFalse(group.memberKeys().contains(KEY));
        // ... but the manager cache still binds the queue to the group, so
        // it stays subject to the group's concurrency gate and delay
        assertSame(group, mgr.groupFor(KEY));
        assertFalse(group.memberKeys().contains(KEY));

        // any cache invalidation (e.g. an unrelated add) brings it back
        assertTrue(mgr.addMemberByHost("groupe1", "other.fr"));
        assertSame(group, mgr.groupFor(KEY));
        assertTrue(group.memberKeys().contains(KEY));
    }
}
