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

import org.archive.modules.CrawlURI;
import org.archive.net.UURIFactory;
import org.junit.jupiter.api.Test;

import static org.archive.modules.fetcher.FetchStatusCodes.S_DEFERRED;
import static org.junit.jupiter.api.Assertions.*;

class QueueGroupSlotReleaseTest {

    @Test
    void processFinishFailureReleasesHeldSlotAndUnparksMember() throws Exception {
        QueueGroupHotSwapTest.TestFrontier frontier = new QueueGroupHotSwapTest.TestFrontier();
        QueueGroup group = configuredGroup();
        QueueGroupManager manager = new QueueGroupManager();
        manager.addGroup(group);
        frontier.setQueueGroupManager(manager);
        QueueGroupHotSwapTest.StubQueue finishing = frontier.addQueue("a.fr#443");
        QueueGroupHotSwapTest.StubQueue parked = frontier.addQueue("b.fr#443");

        group.acquire();
        finishing.setAcquiredGroup(group);
        frontier.getInProcessQueues().add(finishing);
        group.park(parked.getClassKey());
        CrawlURI curi = new CrawlURI(UURIFactory.getInstance("http://a.fr/"));
        curi.setHolder(finishing);

        assertThrows(AssertionError.class, () -> frontier.processFinish(curi));

        assertEquals(0, group.getActiveCount());
        assertNull(finishing.getAcquiredGroup());
        assertTrue(frontier.ready().contains(parked.getClassKey()));
        assertEquals(0, group.getWaitingCount());

        frontier.releaseGroup(finishing, System.currentTimeMillis(), 0);
        assertEquals(0, group.getActiveCount());
        assertTrue(frontier.ready().contains(parked.getClassKey()));
    }

    @Test
    void processFinishFailureDoesNotReleaseSlotReacquiredBySameQueue() throws Exception {
        QueueGroup group = configuredGroup();
        group.setMaxParallelInGroup(2);
        ReacquiringFrontier frontier = new ReacquiringFrontier(group);
        QueueGroupManager manager = new QueueGroupManager();
        manager.addGroup(group);
        frontier.setQueueGroupManager(manager);
        ReacquiringQueue finishing = new ReacquiringQueue("a.fr#443");
        frontier.queues.put(finishing.getClassKey(), finishing);

        group.acquire();
        finishing.setAcquiredGroup(group);
        frontier.getInProcessQueues().add(finishing);
        CrawlURI curi = new CrawlURI(UURIFactory.getInstance("http://a.fr/"));
        curi.setFetchStatus(S_DEFERRED);
        curi.setHolder(finishing);
        finishing.peeked = curi;

        assertThrows(IllegalStateException.class, () -> frontier.processFinish(curi));

        assertEquals(1, group.getActiveCount());
        assertEquals(group, finishing.getAcquiredGroup());
    }

    @Test
    void resetQueueGroupGateRepairsLeakedSlotAndUnparksMember() {
        QueueGroupHotSwapTest.TestFrontier frontier = new QueueGroupHotSwapTest.TestFrontier();
        QueueGroup group = configuredGroup();
        QueueGroupManager manager = new QueueGroupManager();
        manager.addGroup(group);
        frontier.setQueueGroupManager(manager);
        QueueGroupHotSwapTest.StubQueue parked = frontier.addQueue("b.fr#443");

        group.acquire();
        group.park(parked.getClassKey());

        assertEquals(0, frontier.resetQueueGroupGate(group.getName()));

        assertEquals(0, group.getActiveCount());
        assertEquals(0, group.getWaitingCount());
        assertTrue(frontier.ready().contains(parked.getClassKey()));
    }

    @Test
    void resetQueueGroupGateKeepsSlotHeldByInProcessQueue() {
        QueueGroupHotSwapTest.TestFrontier frontier = new QueueGroupHotSwapTest.TestFrontier();
        QueueGroup group = configuredGroup();
        QueueGroupManager manager = new QueueGroupManager();
        manager.addGroup(group);
        frontier.setQueueGroupManager(manager);
        QueueGroupHotSwapTest.StubQueue processing = frontier.addQueue("a.fr#443");
        QueueGroupHotSwapTest.StubQueue parked = frontier.addQueue("b.fr#443");

        group.acquire();
        group.release(System.currentTimeMillis(), 0);
        processing.setAcquiredGroup(group);
        frontier.getInProcessQueues().add(processing);
        group.park(parked.getClassKey());

        assertEquals(1, frontier.resetQueueGroupGate(group.getName()));

        assertEquals(1, group.getActiveCount());
        assertEquals(1, group.getWaitingCount());
        assertFalse(frontier.ready().contains(parked.getClassKey()));
    }

    @Test
    void resetQueueGroupGateReturnsMinusOneWithoutManagerOrForUnknownGroup() {
        QueueGroupHotSwapTest.TestFrontier frontier = new QueueGroupHotSwapTest.TestFrontier();

        assertEquals(-1, frontier.resetQueueGroupGate("missing"));

        QueueGroupManager manager = new QueueGroupManager();
        manager.addGroup(configuredGroup());
        frontier.setQueueGroupManager(manager);

        assertEquals(-1, frontier.resetQueueGroupGate("missing"));
    }

    @Test
    void resetActiveCountClampsNegativeCountsToZeroAndReturnsPreviousCount() {
        QueueGroup group = configuredGroup();
        group.acquire();

        assertEquals(1, group.resetActiveCount(-1));
        assertEquals(0, group.getActiveCount());
    }

    private QueueGroup configuredGroup() {
        QueueGroup group = new QueueGroup("test-group");
        group.setMaxParallelInGroup(1);
        group.setGroupMinDelayMs(0);
        return group;
    }

    private static class ReacquiringQueue extends QueueGroupHotSwapTest.StubQueue {
        CrawlURI peeked;

        ReacquiringQueue(String classKey) {
            super(classKey);
        }

        @Override
        public synchronized CrawlURI peek(WorkQueueFrontier frontier) {
            return peeked;
        }

        @Override
        public synchronized void unpeek(CrawlURI expected) {
        }
    }

    private static class ReacquiringFrontier extends QueueGroupHotSwapTest.TestFrontier {
        private final QueueGroup group;

        ReacquiringFrontier(QueueGroup group) {
            this.group = group;
        }

        @Override
        protected void handleQueue(WorkQueue queue, boolean forceRetire, long now, long delay_ms) {
            getInProcessQueues().remove(queue);
            group.acquire();
            queue.setAcquiredGroup(group);
            throw new IllegalStateException("simulated failure after re-emission");
        }
    }
}
