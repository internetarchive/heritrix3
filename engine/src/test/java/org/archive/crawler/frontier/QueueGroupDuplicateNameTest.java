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
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Arrays;
import java.util.Collections;

import org.junit.jupiter.api.Test;

public class QueueGroupDuplicateNameTest {

    @Test
    public void setGroupsRejectsDuplicateNames() {
        QueueGroupManager manager = new QueueGroupManager();

        IllegalArgumentException exception = assertThrows(
                IllegalArgumentException.class,
                () -> manager.setGroups(Arrays.asList(
                        new QueueGroup("a"), new QueueGroup("a"))));

        assertEquals("Duplicate QueueGroup name: a", exception.getMessage());
    }

    @Test
    public void setGroupsAcceptsDistinctNamesAndIgnoresNullNames() {
        QueueGroupManager manager = new QueueGroupManager();

        manager.setGroups(Arrays.asList(new QueueGroup("a"),
                new QueueGroup("b"), new QueueGroup(null),
                new QueueGroup(null)));
        manager.addGroup(new QueueGroup(null));

        assertEquals(5, manager.getGroups().size());
    }

    @Test
    public void addGroupRejectsDuplicateNames() {
        QueueGroupManager manager = new QueueGroupManager();
        manager.setGroups(Collections.singletonList(new QueueGroup("a")));

        IllegalArgumentException exception = assertThrows(
                IllegalArgumentException.class,
                () -> manager.addGroup(new QueueGroup("a")));

        assertEquals("Duplicate QueueGroup name: a", exception.getMessage());
        assertEquals(1, manager.getGroups().size());
    }
}