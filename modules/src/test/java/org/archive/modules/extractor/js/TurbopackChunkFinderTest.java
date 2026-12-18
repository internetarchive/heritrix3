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

public class TurbopackChunkFinderTest {

    private final TurbopackChunkFinder finder = new TurbopackChunkFinder();

    @Test
    void dynamicImports() {
        String script = "(globalThis.TURBOPACK||(globalThis.TURBOPACK=[])).push(["
                + "document.currentScript,218971,e=>{e.v(t=>Promise.all([\"static/chunks/0a1b.js\","
                + "\"static/chunks/2c3d.js\"].map(t=>e.l(t))).then(()=>t(576120)))},"
                + "524619,e=>{e.v(t=>Promise.all("
                + "[\"static/chunks/4e5f.css\"].map(t=>e.l(t))).then(()=>t(332060)))}]);";
        assertEquals(List.of("static/chunks/0a1b.js", "static/chunks/2c3d.js",
                "static/chunks/4e5f.css"), List.copyOf(paths(script)));
    }

    @Test
    void moduleChunks() {
        assertEquals(Set.of("static/immutable/chunks/0a.js", "static/immutable/chunks/1b.js",
                        "static/immutable/chunks/2c.js", "static/immutable/chunks/3d.css"),
                paths("a.v(b=>Promise.all([{path:\"static/immutable/chunks/"
                        + "0a.js\",moduleChunks:[\"static/immutable/chunks/1b.js\",\"static/"
                        + "immutable/chunks/2c.js\"]},\"static/immutable/chunks/3d.css\"]"
                        + ".map(b=>a.l(b))).then(()=>b(92144)))"));
    }

    @Test
    void runtimeChunks() {
        assertEquals(Set.of("static/chunks/0a.js", "static/chunks/1b.css"),
                paths("push([document.currentScript,{otherChunks:["
                        + "\"static/chunks/0a.js\",`static/chunks/1b.css`],"
                        + "runtimeModuleIds:[724634,329163]}])"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "Promise.all([\"static/chunks/0a.js\"])",
            "Promise.all([\"static/chunks/0a.js\"].map(t=>e.x(t)))",
            "Promise.all([\"static/chunks/0a.js\"].map(t=>e.l(u)))",
            "Promise.all([\"static/chunks/0a.js\"+x].map(t=>e.l(t)))",
            "Promise.all([`static/chunks/${x}.js`].map(t=>e.l(t)))",
            "{otherChunks:[]}"})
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
