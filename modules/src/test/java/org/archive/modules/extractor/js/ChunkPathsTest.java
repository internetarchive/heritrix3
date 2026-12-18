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
package org.archive.modules.extractor.js;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

public class ChunkPathsTest {

    @Test
    void relativeToChunkDirectory() {
        ChunkPaths chunks = new ChunkPaths(null,
                Set.of("static/chunks/1-aa.js", "static/css/bb.css"));
        assertEquals(Set.of("https://cdn.example.net/site/_next/static/chunks/1-aa.js",
                        "https://cdn.example.net/site/_next/static/css/bb.css"),
                Set.copyOf(chunks.relativeToScript(
                        "https://cdn.example.net/site/_next/static/chunks/webpack-cc.js?v=1")));
    }

    @Test
    void longestMatchingChunkDirectory() {
        ChunkPaths chunks = new ChunkPaths(null, Set.of("chunks/1-aa.js", "static/chunks/2-bb.js"));
        assertEquals(Set.of("https://cdn.example.net/site/_next/chunks/1-aa.js",
                        "https://cdn.example.net/site/_next/static/chunks/2-bb.js"),
                Set.copyOf(chunks.relativeToScript(
                        "https://cdn.example.net/site/_next/static/chunks/webpack-cc.js")));
    }

    @Test
    void relativeToScript() {
        ChunkPaths chunks = new ChunkPaths(null, Set.of("./1.aa.js", "../css/2.bb.css"));
        assertEquals(Set.of("./1.aa.js", "../css/2.bb.css"),
                Set.copyOf(chunks.relativeToScript("https://example.net/js/app.js")));
    }

    @Test
    void noMatchingChunkDirectory() {
        assertEquals(List.of(), new ChunkPaths(null, Set.of("static/chunks/1-aa.js"))
                .relativeToScript("https://cdn.example.net/site/js/webpack-cc.js"));
        assertEquals(List.of(), new ChunkPaths(null, Set.of("1.aa.js"))
                .relativeToScript("https://cdn.example.net/site/v1/bundle.js"));
    }
}
