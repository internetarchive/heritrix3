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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedList;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.SortedMap;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.DelayQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.regex.PatternSyntaxException;

import javax.management.openmbean.CompositeData;

import org.archive.modules.CrawlURI;
import org.archive.util.ObjectIdentityCache;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.sleepycat.je.DatabaseException;

/**
 * Tests of hot (runtime) addition and removal of queue-group members, at two
 * levels: the {@link QueueGroupManager} (matchers, caches, rotation) and the
 * {@link WorkQueueFrontier} hooks that react to a membership change
 * ({@code releaseGroup}, {@code unparkOne}, {@code wakeParkedGroupQueues}).
 */
public class QueueGroupHotSwapTest {

    // ------------------------------------------------------------------
    // test doubles
    // ------------------------------------------------------------------

    /** A WorkQueue with no storage, whose makeDirty() needs no cache. */
    static class StubQueue extends WorkQueue {
        private static final long serialVersionUID = 1L;

        StubQueue(String classKey) {
            super(classKey);
        }

        @Override
        protected void insertItem(WorkQueueFrontier frontier, CrawlURI curi,
                boolean overwriteIfPresent) {
        }

        @Override
        protected long deleteMatchingFromQueue(WorkQueueFrontier frontier,
                String match) {
            return 0;
        }

        @Override
        protected void deleteItem(WorkQueueFrontier frontier, CrawlURI item) {
        }

        @Override
        protected CrawlURI peekItem(WorkQueueFrontier frontier) {
            return null;
        }

        @Override
        public void makeDirty() {
        }
    }

    /** A minimal in-memory frontier exposing the queue-group hooks. */
    static class TestFrontier extends WorkQueueFrontier {
        final Map<String, WorkQueue> queues = new HashMap<String, WorkQueue>();
        final Queue<String> retiredQueues = new LinkedList<String>();

        TestFrontier() {
            readyClassQueues = new LinkedBlockingQueue<String>();
            snoozedClassQueues = new DelayQueue<DelayedWorkQueue>();
        }

        StubQueue addQueue(String classKey) {
            StubQueue q = new StubQueue(classKey);
            queues.put(classKey, q);
            return q;
        }

        Set<String> ready() {
            return new java.util.LinkedHashSet<String>(readyClassQueues);
        }

        @Override
        protected WorkQueue getQueueFor(String classKey) {
            return queues.get(classKey);
        }

        @Override
        public CompositeData getURIsList(String marker, int numberOfMatches,
                String regex, boolean verbose) {
            return null;
        }

        @Override
        public FrontierGroup getGroup(CrawlURI curi) {
            return null;
        }

        @Override
        public long exportPendingUris(PrintWriter writer) {
            return 0;
        }

        @Override
        public ObjectIdentityCache<WorkQueue> getAllQueues() {
            return null;
        }

        @Override
        public BlockingQueue<String> getReadyClassQueues() {
            return readyClassQueues;
        }

        @Override
        public Set<WorkQueue> getInProcessQueues() {
            return inProcessQueues;
        }

        @Override
        protected boolean workQueueDataOnDisk() {
            return false;
        }

        @Override
        public void initAllQueues() {
        }

        @Override
        protected void initOtherQueues() throws DatabaseException {
        }

        @Override
        protected SortedMap<Integer, Queue<String>> getInactiveQueuesByPrecedence() {
            return null;
        }

        @Override
        protected Queue<String> createInactiveQueueForPrecedence(int precedence) {
            return null;
        }

        @Override
        protected Queue<String> getRetiredQueues() {
            return retiredQueues;
        }

        @Override
        protected void initInternalQueues() {
        }
    }

    private QueueGroupManager mgr;
    private QueueGroup group;
    private TestFrontier frontier;

    @BeforeEach
    public void setUp() {
        mgr = new QueueGroupManager();
        group = new QueueGroup("g1");
        group.setMaxParallelInGroup(1);
        group.setGroupMinDelayMs(0);
        group.setGroupMembersBySurt(
                Arrays.asList("eu,europa,commission,", "eu,europa,data,"));
        mgr.addGroup(group);
        frontier = new TestFrontier();
        frontier.setQueueGroupManager(mgr);
    }

    // ------------------------------------------------------------------
    // manager level: hot ADD
    // ------------------------------------------------------------------

    @Test
    public void testAddSurtMemberGroupsAPreviouslyUngroupedQueue() {
        // cached as "no group" first
        assertNull(mgr.groupFor("eu,europa,op,"));

        assertTrue(mgr.addMemberBySurt("g1", "eu,europa,op,"));

        assertSame(group, mgr.groupFor("eu,europa,op,"));
        assertTrue(group.memberKeys().contains("eu,europa,op,"));
        // pre-existing members are unaffected
        assertSame(group, mgr.groupFor("eu,europa,data,"));
    }

    @Test
    public void testAddHostMemberGroupsAPreviouslyUngroupedQueue() {
        QueueGroup hostGroup = new QueueGroup("hosts");
        mgr.addGroup(hostGroup);
        assertNull(mgr.groupFor("new.example.com"));

        assertTrue(mgr.addMemberByHost("hosts", "new.example.com"));

        assertSame(hostGroup, mgr.groupFor("new.example.com"));
        // host#port and host+subqueue variants follow
        assertSame(hostGroup, mgr.groupFor("new.example.com#8080"));
        assertSame(hostGroup, mgr.groupFor("new.example.com+sub"));
        assertTrue(hostGroup.memberKeys().contains("new.example.com"));
    }

    @Test
    public void testAddRegexMemberGroupsAPreviouslyUngroupedQueue() {
        QueueGroup rxGroup = new QueueGroup("rx");
        mgr.addGroup(rxGroup);
        assertNull(mgr.groupFor("a.example.org"));

        assertTrue(mgr.addMemberByRegex("rx", ".*\\.example\\.org"));

        assertSame(rxGroup, mgr.groupFor("a.example.org"));
        assertNull(mgr.groupFor("a.example.net"));
    }

    private String queueGroupReport() {
        StringWriter stringWriter = new StringWriter();
        PrintWriter writer = new PrintWriter(stringWriter);
        frontier.appendQueueGroupReport(writer);
        writer.flush();
        return stringWriter.toString();
    }

    @Test
    public void testQueueGroupReportShowsItemCountOfEachDiscoveredQueue()
            throws Exception {
        org.archive.util.ObjectIdentityMemCache<WorkQueue> cache =
                new org.archive.util.ObjectIdentityMemCache<WorkQueue>();
        frontier.allQueues = cache;
        StubQueue commission = frontier.addQueue("eu,europa,commission,");
        StubQueue data = frontier.addQueue("eu,europa,data,");
        cache.getMap().put("eu,europa,commission,", commission);
        cache.getMap().put("eu,europa,data,", data);
        for (int i = 0; i < 3; i++) {
            commission.enqueue(frontier, new CrawlURI(
                    org.archive.net.UURIFactory.getInstance(
                            "http://commission.europa.eu/" + i)));
        }
        data.enqueue(frontier, new CrawlURI(
                org.archive.net.UURIFactory.getInstance(
                        "http://data.europa.eu/")));
        mgr.groupFor("eu,europa,commission,");
        mgr.groupFor("eu,europa,data,");

        String report = queueGroupReport();

        assertTrue(report.contains("   4 items\n"), report);
        assertTrue(report.contains("discovered queues (2):\n"), report);
        assertTrue(report.contains("     - eu,europa,commission, (3 items)\n"),
                report);
        assertTrue(report.contains("     - eu,europa,data, (1 items)\n"),
                report);
    }

    @Test
    public void testAddMemberReturnValues() {
        assertFalse(mgr.addMemberByHost("nope", "a.example.com"));
        assertFalse(mgr.addMemberBySurt("nope", "com,example,"));
        assertFalse(mgr.addMemberByRegex("nope", ".*"));
        assertFalse(mgr.addMemberBySurt(null, "com,example,"));
    }

    @Test
    public void testAddMemberDoesNotChangeOtherGroups() {
        QueueGroup other = new QueueGroup("other");
        other.setGroupMembersBySurt(Arrays.asList("com,example,"));
        mgr.addGroup(other);
        assertSame(other, mgr.groupFor("com,example,www,"));

        assertTrue(mgr.addMemberBySurt("g1", "eu,europa,op,"));

        assertSame(other, mgr.groupFor("com,example,www,"));
        assertSame(group, mgr.groupFor("eu,europa,op,"));
    }

    @Test
    public void testAddInvalidRegexThrowsAndChangesNothing() {
        assertThrows(PatternSyntaxException.class,
                () -> mgr.addMemberByRegex("g1", "(unclosed"));
        assertTrue(group.getGroupMembersByRegex().isEmpty());
        // group still resolves normally
        assertSame(group, mgr.groupFor("eu,europa,data,"));
    }

    @Test
    public void testAddSameMemberTwiceIsRejected() {
        // a duplicate matcher is refused: no duplicate is stored
        assertTrue(mgr.addMemberBySurt("g1", "eu,europa,op,"));
        assertFalse(mgr.addMemberBySurt("g1", "eu,europa,op,"));
        assertEquals(1, group.getGroupMembersBySurt().stream()
                .filter("eu,europa,op,"::equals).count());
    }

    @Test
    public void testAddThenExcludeThenLiftRoundTrip() {
        assertTrue(mgr.addMemberBySurt("g1", "eu,europa,op,"));
        assertSame(group, mgr.groupFor("eu,europa,op,"));
        assertTrue(mgr.addExclusionBySurt("g1", "eu,europa,op,"));
        assertNull(mgr.groupFor("eu,europa,op,"));
        assertFalse(group.memberKeys().contains("eu,europa,op,"));
        assertTrue(mgr.removeExclusionBySurt("g1", "eu,europa,op,"));
        assertSame(group, mgr.groupFor("eu,europa,op,"));
    }

    // ------------------------------------------------------------------
    // manager level: hot EXCLUSION
    // ------------------------------------------------------------------

    @Test
    public void testExclusionDropsQueueFromGroupAndRotation() {
        assertSame(group, mgr.groupFor("eu,europa,commission,"));
        assertSame(group, mgr.groupFor("eu,europa,data,"));
        assertEquals(2, group.memberKeys().size());

        assertTrue(mgr.addExclusionBySurt("g1", "eu,europa,data,"));

        assertNull(mgr.groupFor("eu,europa,data,"));
        assertEquals(Arrays.asList("eu,europa,commission,"),
                group.memberKeys());
    }

    @Test
    public void testExclusionDoesNotResurrectStaleCachedGroup() {
        // warm the cache for both queues, then remove: the cached positive
        // answer must not survive.
        mgr.groupFor("eu,europa,commission,");
        mgr.groupFor("eu,europa,data,");
        mgr.addExclusionBySurt("g1", "eu,europa,commission,");
        mgr.addExclusionBySurt("g1", "eu,europa,data,");
        assertNull(mgr.groupFor("eu,europa,commission,"));
        assertNull(mgr.groupFor("eu,europa,data,"));
        assertTrue(group.memberKeys().isEmpty());
    }

    @Test
    public void testExclusionClearsPersistedMembership() {
        mgr.groupFor("eu,europa,commission,");
        mgr.groupFor("eu,europa,data,");
        assertEquals(2, mgr.persistedMembership().size());

        mgr.addExclusionBySurt("g1", "eu,europa,data,");

        // only entries re-resolved after the removal may be persisted
        assertFalse(mgr.persistedMembership().containsKey("eu,europa,data,"));
    }

    @Test
    public void testExclusionRotationPointerStaysInBounds() {
        mgr.groupFor("eu,europa,commission,");
        mgr.groupFor("eu,europa,data,");
        group.advanceRotation("eu,europa,commission,"); // pointer on data
        assertTrue(mgr.addExclusionBySurt("g1", "eu,europa,data,"));
        assertTrue(group.isTurn(k -> true, "eu,europa,commission,"));
    }

    // ------------------------------------------------------------------
    // frontier level: in-process queue (point 3 of the doc)
    // ------------------------------------------------------------------

    @Test
    public void testInProcessQueueReleasesAcquiredGroupAfterRemoval() {
        StubQueue wq = frontier.addQueue("eu,europa,data,");
        assertSame(group, frontier.groupFor(wq));

        // what findEligibleURI does when emitting a URI of this queue
        long now = 1_000_000L;
        assertTrue(group.canProceed(now));
        group.acquire();
        wq.setAcquiredGroup(group);
        assertEquals(1, group.getActiveCount());

        // hot removal while the URI is being processed
        assertTrue(mgr.addExclusionBySurt("g1", "eu,europa,data,"));
        assertNull(frontier.groupFor(wq));

        group.setGroupMinDelayMs(4000);
        frontier.releaseGroup(wq, now, 0);

        // the slot acquired on g1 is returned: no leak, no desync
        assertEquals(0, group.getActiveCount());
        assertNull(wq.getAcquiredGroup());
        // and the shared cool-down is armed for that last fetch
        assertEquals(now + 4000, group.getWakeTime());
    }

    @Test
    public void testReleaseGroupDoesNotTouchTheGroupQueueNowResolvesTo() {
        // queue was ungrouped when emitted (no acquired group); an add
        // happens during processing. releaseGroup must not release (and
        // thus corrupt) the counter of the group it now resolves to.
        StubQueue busy = frontier.addQueue("eu,europa,commission,");
        StubQueue late = frontier.addQueue("eu,europa,op,");
        long now = 1_000_000L;
        group.acquire(); // slot held by "busy"
        busy.setAcquiredGroup(group);
        assertNull(frontier.groupFor(late));

        assertTrue(mgr.addMemberBySurt("g1", "eu,europa,op,"));
        assertSame(group, frontier.groupFor(late));

        // "late" finishes a URI it never acquired a slot for
        frontier.releaseGroup(late, now, 0);

        assertEquals(1, group.getActiveCount(),
                "busy's slot must still be held");
        assertEquals(0, group.getWakeTime(),
                "no cool-down must be armed by an unacquired queue");
    }

    @Test
    public void testHotAddedQueueTakesPartInGateAfterAdd() {
        StubQueue late = frontier.addQueue("eu,europa,op,");
        long now = 1_000_000L;
        assertNull(frontier.groupFor(late));

        assertTrue(mgr.addMemberBySurt("g1", "eu,europa,op,"));

        // now subject to the shared gate: fill the single slot
        QueueGroup resolved = frontier.groupFor(late);
        assertSame(group, resolved);
        assertTrue(resolved.canProceed(now));
        resolved.acquire();
        late.setAcquiredGroup(resolved);
        assertFalse(group.canProceed(now), "gate must now be closed");

        frontier.releaseGroup(late, now, 0);
        assertEquals(0, group.getActiveCount());
    }

    // ------------------------------------------------------------------
    // frontier level: parked queue (point 4 of the doc)
    // ------------------------------------------------------------------

    @Test
    public void testParkedQueueRemovedFromGroupIsHandedBackOnRelease() {
        StubQueue holder = frontier.addQueue("eu,europa,commission,");
        StubQueue parked = frontier.addQueue("eu,europa,data,");
        frontier.groupFor(holder);
        frontier.groupFor(parked);
        long now = 1_000_000L;

        group.acquire();
        holder.setAcquiredGroup(group);
        group.park("eu,europa,data,");
        assertEquals(1, group.getWaitingCount());

        // hot removal of the parked queue's member
        assertTrue(mgr.addExclusionBySurt("g1", "eu,europa,data,"));
        // still parked: removal must not lose it
        assertEquals(1, group.getWaitingCount());

        frontier.releaseGroup(holder, now, 0);

        assertEquals(0, group.getWaitingCount());
        assertTrue(frontier.ready().contains("eu,europa,data,"),
                "parked queue must be back in circulation");
        // and it is now ungrouped: emitted without any group gate
        assertNull(frontier.groupFor(parked));
    }

    @Test
    public void testParkedQueueRemovedFromGroupIsSnoozedWhenCoolDownArmed() {
        StubQueue holder = frontier.addQueue("eu,europa,commission,");
        StubQueue parked = frontier.addQueue("eu,europa,data,");
        frontier.groupFor(holder);
        frontier.groupFor(parked);
        group.setGroupMinDelayMs(60_000);
        long now = System.currentTimeMillis();

        group.acquire();
        holder.setAcquiredGroup(group);
        group.park("eu,europa,data,");
        assertTrue(mgr.addExclusionBySurt("g1", "eu,europa,data,"));

        frontier.releaseGroup(holder, now, 0);

        assertEquals(0, group.getWaitingCount());
        assertFalse(frontier.ready().contains("eu,europa,data,"));
        assertEquals(1, frontier.getSnoozedCount());
        assertTrue(parked.getWakeTime() >= now + 60_000 - 1);
    }

    @Test
    public void testParkedQueueRecoveredBySafetyNetWithoutAnyRelease() {
        // no queue is in process: only wakeParkedGroupQueues() can save it
        StubQueue parked = frontier.addQueue("eu,europa,data,");
        frontier.groupFor(parked);
        group.park("eu,europa,data,");
        assertTrue(mgr.addExclusionBySurt("g1", "eu,europa,data,"));

        frontier.wakeParkedGroupQueues(System.currentTimeMillis());

        assertEquals(0, group.getWaitingCount());
        assertTrue(frontier.ready().contains("eu,europa,data,"));
    }

    @Test
    public void testRetiredParkedQueueRemovedFromGroupLeavesNoGhostEntry() {
        StubQueue holder = frontier.addQueue("eu,europa,commission,");
        StubQueue parked = frontier.addQueue("eu,europa,data,");
        frontier.groupFor(holder);
        frontier.groupFor(parked);
        group.acquire();
        holder.setAcquiredGroup(group);
        group.park("eu,europa,data,");

        assertTrue(mgr.addExclusionBySurt("g1", "eu,europa,data,"));
        frontier.retireQueue(parked);

        assertEquals(0, group.getWaitingCount());
        frontier.releaseGroup(holder, 1_000_000L, 0);
        frontier.wakeParkedGroupQueues(System.currentTimeMillis());
        assertFalse(frontier.ready().contains("eu,europa,data,"));
    }

    @Test
    public void testRetiredParkedQueueStillInGroupLeavesNoWaitingEntry() {
        StubQueue holder = frontier.addQueue("eu,europa,commission,");
        StubQueue parked = frontier.addQueue("eu,europa,data,");
        frontier.groupFor(holder);
        frontier.groupFor(parked);
        group.acquire();
        holder.setAcquiredGroup(group);
        group.park("eu,europa,data,");

        frontier.retireQueue(parked);

        assertEquals(0, group.getWaitingCount());
        frontier.releaseGroup(holder, 1_000_000L, 0);
        assertFalse(frontier.ready().contains("eu,europa,data,"));
    }

    @Test
    public void testHotAddedGroupQueueCanBeParkedAndUnparked() {
        StubQueue holder = frontier.addQueue("eu,europa,commission,");
        StubQueue late = frontier.addQueue("eu,europa,op,");
        frontier.groupFor(holder);
        long now = 1_000_000L;
        assertNull(frontier.groupFor(late));
        assertTrue(mgr.addMemberBySurt("g1", "eu,europa,op,"));
        assertNotNull(frontier.groupFor(late));

        group.acquire();
        holder.setAcquiredGroup(group);
        assertFalse(group.canProceed(now));
        group.park("eu,europa,op,");

        frontier.releaseGroup(holder, now, 0);

        assertTrue(frontier.ready().contains("eu,europa,op,"));
    }

    // ------------------------------------------------------------------
    // frontier level: other queues (point 5 of the doc)
    // ------------------------------------------------------------------

    @Test
    public void testRemovalLeavesReadyQueuesInPlace() throws Exception {
        StubQueue ready = frontier.addQueue("eu,europa,data,");
        frontier.groupFor(ready);
        frontier.readyClassQueues.put("eu,europa,data,");

        assertTrue(mgr.addExclusionBySurt("g1", "eu,europa,data,"));

        assertTrue(frontier.ready().contains("eu,europa,data,"));
        assertNull(frontier.groupFor(ready));
        assertEquals(0, group.getActiveCount());
        assertEquals(0, group.getWaitingCount());
    }

    // ------------------------------------------------------------------
    // concurrency: the console mutates while the frontier thread resolves
    // ------------------------------------------------------------------

    /** A group that lets a test run an action right after a match decision. */
    static class HookGroup extends QueueGroup {
        private static final long serialVersionUID = 1L;
        transient volatile Runnable afterMatch;

        HookGroup(String name) {
            super(name);
        }

        @Override
        public boolean matches(String classKey) {
            boolean result = super.matches(classKey);
            Runnable hook = afterMatch;
            if (hook != null) {
                afterMatch = null;
                hook.run();
            }
            return result;
        }
    }

    @Test
    public void testRemovalDuringResolutionDoesNotLeaveStaleGroupInCache() {
        QueueGroupManager m = new QueueGroupManager();
        HookGroup g = new HookGroup("g1");
        g.setGroupMembersBySurt(Arrays.asList("eu,europa,data,"));
        m.addGroup(g);
        // the "script console" removes the member right after the frontier
        // thread decided the queue matched, but before it cached the answer
        g.afterMatch = () -> m.addExclusionBySurt("g1", "eu,europa,data,");

        m.groupFor("eu,europa,data,");

        assertNull(m.groupFor("eu,europa,data,"),
                "a stale positive answer must not survive the removal");
        assertTrue(g.memberKeys().isEmpty(),
                "a stale member must not stay in the rotation");
        assertFalse(m.persistedMembership().containsKey("eu,europa,data,"));
    }

    @Test
    public void testAddDuringResolutionDoesNotLeaveStaleNoGroupInCache() {
        QueueGroupManager m = new QueueGroupManager();
        HookGroup g = new HookGroup("g1");
        m.addGroup(g);
        g.afterMatch = () -> m.addMemberBySurt("g1", "eu,europa,op,");

        m.groupFor("eu,europa,op,");

        assertSame(g, m.groupFor("eu,europa,op,"),
                "a stale 'no group' answer must not survive the addition");
    }

    @Test
    public void testConcurrentMutationAndResolutionNeverThrows()
            throws Exception {
        QueueGroupManager m = new QueueGroupManager();
        QueueGroup g = new QueueGroup("g1");
        m.addGroup(g);
        for (int i = 0; i < 300; i++) {
            m.addMemberBySurt("g1", "org,seed" + i + ",");
            m.addMemberByHost("g1", "seed" + i + ".example.com");
            m.addMemberByRegex("g1", "seed" + i + "\\.example\\.net");
        }
        java.util.concurrent.atomic.AtomicReference<Throwable> failure =
                new java.util.concurrent.atomic.AtomicReference<Throwable>();
        java.util.concurrent.atomic.AtomicBoolean stop =
                new java.util.concurrent.atomic.AtomicBoolean(false);

        Thread reader = new Thread(() -> {
            int i = 0;
            try {
                while (!stop.get()) {
                    m.groupFor("zzz,unmatched" + (i++ % 5000) + ",");
                }
            } catch (Throwable t) {
                failure.compareAndSet(null, t);
            }
        });
        reader.start();
        long end = System.currentTimeMillis() + 2000;
        try {
            while (System.currentTimeMillis() < end && failure.get() == null) {
                m.addMemberBySurt("g1", "eu,europa,op,");
                m.addMemberByHost("g1", "op.example.com");
                m.addExclusionBySurt("g1", "eu,europa,op,");
                m.addExclusionByHost("g1", "op.example.com");
                m.removeExclusionBySurt("g1", "eu,europa,op,");
                m.removeExclusionByHost("g1", "op.example.com");
            }
        } finally {
            stop.set(true);
            reader.join();
        }
        assertNull(failure.get(), "resolution must not fail while the "
                + "membership is modified: " + failure.get());
    }

    @Test
    public void testRemovalLeavesUnrelatedGroupMembersGrouped() {
        StubQueue kept = frontier.addQueue("eu,europa,commission,");
        StubQueue removed = frontier.addQueue("eu,europa,data,");
        frontier.groupFor(kept);
        frontier.groupFor(removed);

        assertTrue(mgr.addExclusionBySurt("g1", "eu,europa,data,"));

        assertSame(group, frontier.groupFor(kept));
        assertNull(frontier.groupFor(removed));
    }

    @Test
    public void testSnapshotParkedQueueKeysAcrossGroupsDeduplicates() {
        QueueGroup second = new QueueGroup("g2");
        group.park("a");
        group.park("shared");
        second.park("shared");
        second.park("c");
        mgr.addGroup(second);

        assertEquals(Arrays.asList("a", "shared", "c"),
                new java.util.ArrayList<String>(frontier.snapshotParkedQueueKeys()));
    }

    @Test
    public void testSnapshotParkedQueueKeysWithoutManagerIsEmpty() {
        frontier.setQueueGroupManager(null);

        assertTrue(frontier.snapshotParkedQueueKeys().isEmpty());
    }
}
