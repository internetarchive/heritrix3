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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

/** Exclusions supplied through configuration remain active at initialization. */
public class QueueGroupExclusionTest {

    @Test
    public void configuredHostAndRegexExclusionsApplyToHostClassKeys() {
        QueueGroup group = new QueueGroup("europe");
        group.setGroupMembersByRegex(Arrays.asList(
                Pattern.compile(".*\\.europe\\.org")));
        group.setExcludeGroupMembersByHost(
                Arrays.asList("france.europe.org"));
        group.setExcludeGroupMembersByRegex(
                Arrays.asList(Pattern.compile("api\\.spain\\.europe\\.org")));
        QueueGroupManager mgr = new QueueGroupManager();
        mgr.addGroup(group);

        assertSame(group, mgr.groupFor("spain.europe.org#443"));
        assertSame(group, mgr.groupFor("api.france.europe.org#443"));
        assertNull(mgr.groupFor("france.europe.org#443"));
        assertNull(mgr.groupFor("api.spain.europe.org#443"));
    }

    @Test
    public void configuredSurtExclusionAppliesToSurtClassKeys() {
        QueueGroup group = new QueueGroup("europe");
        group.setGroupMembersBySurt(Arrays.asList("(org,europe,"));
        group.setExcludeGroupMembersBySurt(
                Arrays.asList("(org,europe,france,"));
        QueueGroupManager mgr = new QueueGroupManager();
        mgr.addGroup(group);

        assertSame(group, mgr.groupFor("org,europe,spain,#443"));
        assertNull(mgr.groupFor("org,europe,france,#443"));
    }

    @Test
    public void manualAttachmentOverridesConfiguredExclusion() {
        QueueGroup group = new QueueGroup("europe");
        group.setGroupMembersByHost(Arrays.asList("france.europe.org"));
        group.setExcludeGroupMembersByHost(
                Arrays.asList("france.europe.org"));
        QueueGroupManager mgr = new QueueGroupManager();
        mgr.addGroup(group);
        String queue = "france.europe.org#443";

        assertNull(mgr.groupFor(queue));
        assertTrue(mgr.addGroupMember("europe", queue));

        assertSame(group, mgr.groupFor(queue));
        assertEquals(Arrays.asList("france.europe.org"),
                group.getExcludeGroupMembersByHost());
    }

    @Test
    public void addingNameExclusionOnlyEvictsQueuesItCovers() {
        QueueGroup group = new QueueGroup("europe");
        group.setGroupMembersByHost(Arrays.asList("france.europe.org"));
        QueueGroupManager mgr = new QueueGroupManager();
        mgr.addGroup(group);

        assertSame(group, mgr.groupFor("france.europe.org#443"));
        assertNull(mgr.groupFor("api.france.europe.org#443"));
        assertTrue(mgr.addGroupMember("europe", "api.france.europe.org#443"));
        assertNull(mgr.groupFor("other.example.net#443"));
        assertTrue(mgr.addGroupMember("europe", "other.example.net#443"));

        assertTrue(mgr.excludeGroupMemberByName("europe", "france.europe.org"));

        assertFalse(group.memberKeys().contains("france.europe.org#443"));
        assertFalse(group.memberKeys().contains("api.france.europe.org#443"));
        assertTrue(group.memberKeys().contains("other.example.net#443"));
        assertSame(group, mgr.groupFor("other.example.net#443"));
    }

    @Test
    public void exclusionGettersAreReadOnly() {
        QueueGroup group = new QueueGroup("configured");
        group.setExcludeGroupMembersByHost(Arrays.asList("a.fr"));
        group.setExcludeGroupMembersByRegex(Arrays.asList(Pattern.compile("a.*")));
        group.setExcludeGroupMembersBySurt(Arrays.asList("fr,a,"));
        group.setExcludeByName(Arrays.asList("a.fr"));

        assertThrows(UnsupportedOperationException.class,
                () -> group.getExcludeGroupMembersByHost().add("b.fr"));
        assertThrows(UnsupportedOperationException.class,
                () -> group.getExcludeGroupMembersByRegex().clear());
        assertThrows(UnsupportedOperationException.class,
                () -> group.getExcludeGroupMembersBySurt().remove("fr,a,"));
        assertThrows(UnsupportedOperationException.class,
                () -> group.getExcludeByName().add("b.fr"));
    }
}
