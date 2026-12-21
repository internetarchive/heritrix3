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
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

public class QueueGroupCreateGroupTest {

    @Test
    public void createsAnEmptyGroupAndAttachesAKnownQueue() {
        QueueGroupManager manager = new QueueGroupManager();
        manager.addGroup(new QueueGroup("existing"));
        String queueName = "new.example.org#443";
        assertNull(manager.groupFor(queueName));

        QueueGroup created = manager.createQueueGroup("runtime");

        assertSame(created, manager.getGroups().get(1));
        assertTrue(created.memberKeys().isEmpty());
        assertFalse(created.matches(queueName));
        assertTrue(manager.addGroupMember("runtime", queueName));
        assertSame(created, manager.groupFor(queueName));
    }

    @Test
    public void preservesMembershipInExistingGroups() {
        QueueGroupManager manager = new QueueGroupManager();
        QueueGroup existing = new QueueGroup("existing");
        existing.getGroupMembersByHost().add("member.example.org");
        manager.addGroup(existing);
        String queueName = "member.example.org#443";
        assertSame(existing, manager.groupFor(queueName));

        assertNotNull(manager.createQueueGroup("runtime"));

        assertSame(existing, manager.groupFor(queueName));
        assertTrue(existing.memberKeys().contains(queueName));
    }

    @Test
    public void createsAGroupWhenManagerInitiallyHasNoGroups() {
        QueueGroupManager manager = new QueueGroupManager();
        assertTrue(manager.getGroups().isEmpty());
        assertNull(manager.groupFor("new.example.org#443"));

        QueueGroup created = manager.createQueueGroup("runtime");

        assertSame(created, manager.getGroups().get(0));
        assertNull(manager.groupFor("new.example.org#443"));
        assertTrue(manager.addGroupMember("runtime", "new.example.org#443"));
        assertSame(created, manager.groupFor("new.example.org#443"));
    }

    @Test
    public void refusesInvalidAndDuplicateNames() {
        QueueGroupManager manager = new QueueGroupManager();
        manager.addGroup(new QueueGroup("existing"));

        assertNull(manager.createQueueGroup(null));
        assertNull(manager.createQueueGroup(""));
        assertNull(manager.createQueueGroup("  \t"));
        assertNull(manager.createQueueGroup("existing"));

        assertEquals(1, manager.getGroups().size());
    }
}
