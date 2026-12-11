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
package org.archive.modules.seeds;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.archive.modules.CrawlURI;
import org.archive.net.UURIFactory;
import org.archive.spring.ConfigFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests for {@link TextSeedModule}.
 */
public class TextSeedModuleTest {

    private static final String ORIGINAL_SEED = "http://example.org/original";

    @TempDir
    Path tempDir;

    @Test
    public void disabledPersistencePublishesRedirectSeedWithoutChangingFile() throws Exception {
        Path seedFile = writeSeedFile("seeds.txt");
        byte[] before = Files.readAllBytes(seedFile);

        TextSeedModule seeds = moduleFor(seedFile);
        seeds.setPersistAddedSeeds(false);
        RecordingSeedListener listener = new RecordingSeedListener();
        seeds.addSeedListener(listener);

        CrawlURI redirect = redirectSeed();
        seeds.addSeed(redirect);

        assertEquals(1, listener.added.size());
        assertSame(redirect, listener.added.get(0));
        assertArrayEquals(before, Files.readAllBytes(seedFile));

        TextSeedModule fresh = moduleFor(seedFile);
        RecordingSeedListener announced = new RecordingSeedListener();
        fresh.addSeedListener(announced);
        fresh.announceSeeds();

        assertEquals(List.of(ORIGINAL_SEED), announced.seedUris());
    }

    @Test
    public void defaultConfigurationAppendsRedirectAnnotationAndUri() throws Exception {
        Path seedFile = writeSeedFile("seeds-default.txt");
        String original = Files.readString(seedFile);

        TextSeedModule seeds = moduleFor(seedFile);
        assertTrue(seeds.getPersistAddedSeeds());

        CrawlURI redirect = redirectSeed();
        seeds.addSeed(redirect);

        String expected = original
                + "\n# Heritrix added seed redirect from " + redirect.getVia() + ".\n"
                + redirect.toString();
        assertEquals(expected, Files.readString(seedFile));
    }

    private Path writeSeedFile(String name) throws Exception {
        Path seedFile = tempDir.resolve(name);
        Files.writeString(seedFile, ORIGINAL_SEED + "\n");
        return seedFile;
    }

    private static TextSeedModule moduleFor(Path seedFile) {
        TextSeedModule seeds = new TextSeedModule();
        seeds.setTextSource(new ConfigFile("seeds", seedFile.toAbsolutePath().toString()));
        return seeds;
    }

    private static CrawlURI redirectSeed() throws Exception {
        return new CrawlURI(
                UURIFactory.getInstance("http://example.org/redirected"),
                "R",
                UURIFactory.getInstance(ORIGINAL_SEED),
                null);
    }

    private static final class RecordingSeedListener implements SeedListener {
        final List<CrawlURI> added = new ArrayList<CrawlURI>();

        @Override
        public void addedSeed(CrawlURI curi) {
            added.add(curi);
        }

        @Override
        public boolean nonseedLine(String line) {
            return false;
        }

        @Override
        public void concludedSeedBatch() {
        }

        List<String> seedUris() {
            List<String> uris = new ArrayList<String>();
            for (CrawlURI curi : added) {
                uris.add(curi.toString());
            }
            return uris;
        }
    }
}
