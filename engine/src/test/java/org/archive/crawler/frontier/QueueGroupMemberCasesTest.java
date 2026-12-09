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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Concrete cases around the membership of a queue group (duplicate matchers,
 * parked queues, non-positive concurrency limit, removed group,
 * {@code forgetMember}); see {@code analyse/ANALYSE_RETOURS_SUPPRESSION_MEMBRES.md},
 * section "Cas concrets".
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
public class QueueGroupMemberCasesTest {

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

    // ------------------------------------------------------------------
    // B. duplicate matchers
    // ------------------------------------------------------------------

    @Test
    public void case7_duplicateMatcherIsRejected() {
        assertTrue(mgr.addMemberByHost("groupe1", "x.fr"));
        // second addition is refused: no duplicate in the list
        assertFalse(mgr.addMemberByHost("groupe1", "x.fr"));
        assertEquals(1, group.getGroupMembersByHost().stream()
                .filter("x.fr"::equals).count());
        assertSame(group, mgr.groupFor("x.fr#443"));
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

    // ------------------------------------------------------------------
    // C. the queue leaves the group but does not progress
    // ------------------------------------------------------------------

    private StubQueue queue(String key) {
        StubQueue q = frontier.addQueue(key);
        frontier.groupFor(q);
        return q;
    }

    @Test
    public void case10_parkedQueueWaitsForTheSlotHolderEvenAfterExclusion() {
        mgr.addMemberByHost("groupe1", "a.fr");
        StubQueue holder = queue("a.fr#443");
        queue(KEY);
        long now = 1_000_000L;
        group.acquire();
        holder.setAcquiredGroup(group);
        group.park(KEY);

        assertTrue(mgr.addExclusionByHost("groupe1", HOST));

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

        assertTrue(mgr.addExclusionByHost("groupe1", HOST));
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
