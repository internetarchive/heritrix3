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

import org.archive.bdb.BdbModule;
import org.archive.checkpointing.Checkpoint;
import org.archive.spring.ConfigPath;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BdbFrontierCheckpointTest {
    private static final String BEAN_NAME = "frontier";

    @TempDir
    Path tempDir;

    @Test
    void restoresParkedGroupQueuesAsReadyAfterCheckpoint() throws Exception {
        ConfigPath basePath = new ConfigPath("testBase", tempDir.toAbsolutePath().toString());
        ConfigPath bdbDir = new ConfigPath("bdb", "bdb");
        bdbDir.setBase(basePath);

        BdbModule bdb = new BdbModule();
        bdb.setDir(bdbDir);
        bdb.start();

        Checkpoint checkpoint;
        try {
            BdbFrontier frontier = newFrontier(bdb, null);
            QueueGroup group = new QueueGroup("test-group");
            group.park("b.fr#443");
            group.park("c.fr#443");
            QueueGroupManager manager = new QueueGroupManager();
            manager.setGroups(Collections.singletonList(group));
            frontier.setQueueGroupManager(manager);
            frontier.getReadyClassQueues().add("a.fr#443");

            checkpoint = writeCheckpoint(frontier, bdb, basePath);
        } finally {
            bdb.stop();
            bdb.destroy();
        }

        BdbModule recoveredBdb = new BdbModule();
        recoveredBdb.setDir(bdbDir);
        recoveredBdb.setRecoveryCheckpoint(checkpoint);
        recoveredBdb.start();
        try {
            BdbFrontier recoveredFrontier = newFrontier(recoveredBdb, checkpoint);
            Set<String> ready = new HashSet<String>(recoveredFrontier.getReadyClassQueues());
            assertTrue(ready.containsAll(Arrays.asList("a.fr#443", "b.fr#443", "c.fr#443")),
                    "all ready and parked queues should be restored");
        } finally {
            recoveredBdb.stop();
            recoveredBdb.destroy();
        }
    }

    @Test
    void checkpointWithoutQueueGroupsKeepsExistingActiveQueueList() throws Exception {
        ConfigPath basePath = new ConfigPath("testBase", tempDir.toAbsolutePath().toString());
        ConfigPath bdbDir = new ConfigPath("bdb", "bdb");
        bdbDir.setBase(basePath);

        BdbModule bdb = new BdbModule();
        bdb.setDir(bdbDir);
        bdb.start();
        try {
            BdbFrontier frontier = newFrontier(bdb, null);
            frontier.getReadyClassQueues().add("a.fr#443");
            Checkpoint checkpoint = writeCheckpoint(frontier, bdb, basePath);

            byte[] activeQueues = Files.readAllBytes(
                    checkpoint.getCheckpointDir().getFile().toPath().resolve(BEAN_NAME + "-active"));
            assertArrayEquals(("a.fr#443" + System.lineSeparator()).getBytes(Charset.defaultCharset()),
                    activeQueues);
        } finally {
            bdb.stop();
            bdb.destroy();
        }
    }

    private BdbFrontier newFrontier(BdbModule bdb, Checkpoint recoveryCheckpoint) {
        BdbFrontier frontier = new BdbFrontier();
        frontier.setBdbModule(bdb);
        frontier.setBeanName(BEAN_NAME);
        if (recoveryCheckpoint != null) {
            frontier.setRecoveryCheckpoint(recoveryCheckpoint);
        }
        frontier.initOtherQueues();
        frontier.initAllQueues();
        return frontier;
    }

    private Checkpoint writeCheckpoint(BdbFrontier frontier, BdbModule bdb, ConfigPath basePath)
            throws Exception {
        ConfigPath checkpointsPath = new ConfigPath("checkpoints", "checkpoints");
        checkpointsPath.setBase(basePath);
        Checkpoint checkpoint = new Checkpoint();
        checkpoint.generateFrom(checkpointsPath, 1);

        frontier.startCheckpoint(checkpoint);
        try {
            frontier.doCheckpoint(checkpoint);
            bdb.doCheckpoint(checkpoint);
        } finally {
            frontier.finishCheckpoint(checkpoint);
        }
        return checkpoint;
    }
}
