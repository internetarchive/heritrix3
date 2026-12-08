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
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

public class ViteChunkFinderTest {

    private final ViteChunkFinder finder = new ViteChunkFinder();

    @Test
    void dependencyList() {
        String script = "const __vite__mapDeps=(i,m=__vite__mapDeps,d=(m.f||(m.f=["
                + "\"assets/Video-0a1b.js\",\"assets/jsx-runtime-2c3d.js\","
                + "\"assets/Video-4e5f.css\"])))=>i.map(i=>d[i]);\n"
                + "import{t as e}from\"./jsx-runtime-2c3d.js\";var v=n(()=>p(()=>import("
                + "`./Video-0a1b.js`),__vite__mapDeps([0,1,2])));";
        assertEquals(List.of("assets/Video-0a1b.js", "assets/jsx-runtime-2c3d.js",
                "assets/Video-4e5f.css"), List.copyOf(paths(script)));
    }

    @Test
    void scriptRelativePaths() {
        assertEquals(Set.of("../nodes/0.0a1b.js", "./payload.2c3d.js", "../assets/0.4e5f.css"),
                paths("const __vite__mapDeps=(i,m=__vite__mapDeps,d=(m.f||(m.f=["
                        + "\"../nodes/0.0a1b.js\",`./payload.2c3d.js`,\"../assets/0.4e5f.css\""
                        + "])))=>i.map(i=>d[i]);"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "const __vite__mapDeps=(i,m=__vite__mapDeps,d=(m.f||(m.f=[])))=>i.map(i=>d[i]);",
            "const __vite__mapDeps=(i,m=__vite__mapDeps,d=(m.f||(m.f=[`assets/${x}.js`])))"
                    + "=>i.map(i=>d[i]);",
            "const deps=[\"assets/a.js\"];"})
    void findsNothing(String script) {
        assertEquals(List.of(), finder.find(script));
    }

    private Set<String> paths(String script) {
        List<ChunkPaths> chunks = finder.find(script);
        assertEquals(1, chunks.size());
        assertNull(chunks.get(0).publicPath());
        return chunks.get(0).paths();
    }
}
