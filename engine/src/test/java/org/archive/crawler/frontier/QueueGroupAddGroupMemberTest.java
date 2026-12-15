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

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * {@code addGroupMember}: attach an existing, still ungrouped queue to a
 * group by name.
 */
public class QueueGroupAddGroupMemberTest {

    private QueueGroupManager mgr;
    private QueueGroup europe;
    private QueueGroup asia;

    @BeforeEach
    public void setUp() {
        mgr = new QueueGroupManager();
        europe = new QueueGroup("europe");
        europe.setGroupMembersByHost(Arrays.asList("france.europe.org"));
        asia = new QueueGroup("asia");
        asia.setGroupMembersByHost(Arrays.asList("japan.asia.org"));
        mgr.addGroup(europe);
        mgr.addGroup(asia);
    }

    @Test
    public void attachesAnUngroupedQueue() {
        assertNull(mgr.groupFor("other.example.com#443"));

        assertTrue(mgr.addGroupMember("europe", "other.example.com#443"));

        assertSame(europe, mgr.groupFor("other.example.com#443"));
        assertEquals(Arrays.asList("other.example.com#443"),
                europe.memberKeys());
    }

    @Test
    public void refusesAQueueAlreadyInAGroup() {
        assertSame(europe, mgr.groupFor("france.europe.org#443"));

        // same group, then another group
        assertFalse(mgr.addGroupMember("europe", "france.europe.org#443"));
        assertFalse(mgr.addGroupMember("asia", "france.europe.org#443"));

        assertSame(europe, mgr.groupFor("france.europe.org#443"));
        assertTrue(asia.memberKeys().isEmpty());
    }

    @Test
    public void refusesAQueueAlreadyAttachedByHand() {
        mgr.groupFor("other.example.com#443");
        assertTrue(mgr.addGroupMember("europe", "other.example.com#443"));

        assertFalse(mgr.addGroupMember("europe", "other.example.com#443"));
        assertFalse(mgr.addGroupMember("asia", "other.example.com#443"));
        assertSame(europe, mgr.groupFor("other.example.com#443"));
    }

    @Test
    public void refusesAnUnknownQueue() {
        assertFalse(mgr.addGroupMember("europe", "never.seen.org#443"));
        assertTrue(europe.memberKeys().isEmpty());
    }

    @Test
    public void refusesAnUnknownGroupOrAnEmptyName() {
        mgr.groupFor("other.example.com#443");

        assertFalse(mgr.addGroupMember("nowhere", "other.example.com#443"));
        assertFalse(mgr.addGroupMember(null, "other.example.com#443"));
        assertFalse(mgr.addGroupMember("europe", null));
        assertFalse(mgr.addGroupMember("europe", ""));
        assertNull(mgr.groupFor("other.example.com#443"));
    }

    @Test
    public void explicitlyAttachesAQueueExcludedByConfiguration() {
        europe.setExcludeGroupMembersByHost(
                Arrays.asList("other.example.com"));
        assertNull(mgr.groupFor("other.example.com#443"));

        assertTrue(mgr.addGroupMember("europe", "other.example.com#443"));

        assertSame(europe, mgr.groupFor("other.example.com#443"));
        assertEquals(Arrays.asList("other.example.com"),
                europe.getExcludeGroupMembersByHost());
    }

    @Test
    public void attachingQueueLiftsItsNameExclusion() {
        assertSame(europe, mgr.groupFor("france.europe.org#443"));
        assertTrue(mgr.excludeGroupMemberByName(
                "europe", "france.europe.org#443"));
        assertNull(mgr.groupFor("france.europe.org#443"));

        assertTrue(mgr.addGroupMember("europe", "france.europe.org#443"));

        assertTrue(europe.getExcludeByName().isEmpty());
        assertSame(europe, mgr.groupFor("france.europe.org#443"));
    }

    @Test
    public void onlyTheExactQueueIsAttached() {
        mgr.groupFor("other.example.com#443");
        mgr.groupFor("other.example.com#8080");

        assertTrue(mgr.addGroupMember("europe", "other.example.com#443"));

        assertSame(europe, mgr.groupFor("other.example.com#443"));
        assertNull(mgr.groupFor("other.example.com#8080"));
    }

    @Test
    public void survivesAClassKeyOnlyLookupRacingWithTheAttachment() {
        mgr.groupFor("other.example.com#443");
        assertTrue(mgr.addGroupMember("europe", "other.example.com#443"));

        // repeated lookups keep the manual attachment
        for (int i = 0; i < 3; i++) {
            assertSame(europe, mgr.groupFor("other.example.com#443"));
        }
    }
}
