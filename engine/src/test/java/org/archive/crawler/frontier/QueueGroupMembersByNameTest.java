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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.util.Arrays;

import org.junit.jupiter.api.Test;

public class QueueGroupMembersByNameTest {

    @Test
    public void manualAttachmentSurvivesCacheInvalidation() {
        QueueGroupManager manager = new QueueGroupManager();
        QueueGroup group = new QueueGroup("manual");
        manager.addGroup(group);
        String classKey = "manual.example#443";
        assertNull(manager.groupFor(classKey));
        assertTrue(manager.addGroupMember("manual", classKey));

        manager.addGroup(new QueueGroup("another"));
        assertSame(group, manager.groupFor(classKey));

        assertTrue(manager.removeGroup("another"));
        assertSame(group, manager.groupFor(classKey));

        assertTrue(manager.addMemberByHost("manual", "other.example"));

        assertSame(group, manager.groupFor(classKey));
        assertTrue(group.memberKeys().contains(classKey));
        assertEquals(Arrays.asList(classKey), group.getGroupMembersByName());
    }

    @Test
    public void cacheInvalidationClearsTheRoundRobinRotation() {
        QueueGroupManager manager = new QueueGroupManager();
        QueueGroup group = new QueueGroup("host");
        group.setGroupMembersByHost(Arrays.asList("host.example"));
        manager.addGroup(group);
        String classKey = "host.example#443";
        assertSame(group, manager.groupFor(classKey));
        assertTrue(group.memberKeys().contains(classKey));

        manager.clearCache();

        assertFalse(group.memberKeys().contains(classKey));
        assertSame(group, manager.groupFor(classKey));
        assertTrue(group.memberKeys().contains(classKey));
    }

    @Test
    public void configuredExactNamePrecedesMatchersAndConfiguredExclusions() {
        QueueGroup matcher = new QueueGroup("matcher");
        matcher.setGroupMembersByHost(Arrays.asList("host.example"));
        QueueGroup named = new QueueGroup("named");
        named.setGroupMembersByName(Arrays.asList("host.example#443"));
        named.setExcludeGroupMembersByHost(Arrays.asList("host.example"));
        QueueGroupManager manager = new QueueGroupManager();
        manager.setGroups(Arrays.asList(matcher, named));

        assertSame(named, manager.groupFor("host.example#443"));
    }

    @Test
    public void exactNamesAreNormalizedAndDeduplicatedBySetter() {
        QueueGroup group = new QueueGroup("named");
        group.setGroupMembersByName(
                Arrays.asList(" exact.example#443 ", "exact.example#443", "", "  ", null));

        assertEquals(Arrays.asList("exact.example#443"),
                group.getGroupMembersByName());
    }

    @Test
    public void exactNameMembershipSurvivesSerialization() throws Exception {
        QueueGroupManager manager = new QueueGroupManager();
        QueueGroup group = new QueueGroup("manual");
        manager.addGroup(group);
        String classKey = "manual.example#443";
        assertNull(manager.groupFor(classKey));
        assertTrue(manager.addGroupMember("manual", classKey));

        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
            out.writeObject(manager);
        }
        QueueGroupManager restored;
        try (ObjectInputStream in = new ObjectInputStream(
                new ByteArrayInputStream(bytes.toByteArray()))) {
            restored = (QueueGroupManager) in.readObject();
        }

        QueueGroup restoredGroup = restored.getGroups().get(0);
        assertEquals(Arrays.asList(classKey), restoredGroup.getGroupMembersByName());
        assertSame(restoredGroup, restored.groupFor(classKey));
        assertTrue(restoredGroup.memberKeys().contains(classKey));
    }

    @Test
    public void excludingByNameRemovesCoveredExactNames() {
        QueueGroup group = new QueueGroup("named");
        group.setGroupMembersByName(Arrays.asList(
                "api.example#443", "www.other.example#8080"));
        QueueGroupManager manager = new QueueGroupManager();
        manager.addGroup(group);
        assertTrue(manager.excludeGroupMember("named", "api.example#443"));

        assertEquals(Arrays.asList("www.other.example#8080"),
                group.getGroupMembersByName());
        assertNull(manager.groupFor("api.example#443"));
        assertSame(group, manager.groupFor("www.other.example#8080"));
    }

    @Test
    public void excludingExactNameDetachesAndAllowsReattachment() {
        QueueGroup group = new QueueGroup("manual");
        QueueGroupManager manager = new QueueGroupManager();
        manager.addGroup(group);
        String classKey = "manual.example#443";
        assertNull(manager.groupFor(classKey));
        assertTrue(manager.addGroupMember("manual", classKey));
        assertSame(group, manager.groupFor(classKey));

        assertTrue(manager.excludeGroupMember("manual", classKey));
        assertFalse(group.getGroupMembersByName().contains(classKey));
        assertNull(manager.groupFor(classKey));
        assertTrue(manager.addGroupMember("manual", classKey));
        assertSame(group, manager.groupFor(classKey));
    }
}
