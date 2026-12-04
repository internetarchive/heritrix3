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

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import org.apache.commons.io.IOUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

public class WebpackChunkFinderTest {

    private final WebpackChunkFinder finder = new WebpackChunkFinder();

    static Stream<Arguments> fixtures() {
        return Stream.of(
                Arguments.of("next-pages-runtime.js", List.of(new ChunkPaths("/_next/", Set.of(
                        "static/chunks/1822.9935a8fe9ccb841d.js",
                        "static/chunks/3f24a6f4.403f627a2264762e.js",
                        "static/chunks/3467.3870ff2afd676af0.js",
                        "static/chunks/5921.a160220eb1c74a8b.js",
                        "static/chunks/8188.13b74b70f2b96203.js",
                        "static/chunks/7355237ed82b91ae.css",
                        "static/chunks/33ad37affb23e526.css",
                        "static/chunks/459d189cd8233f77.css")))),
                Arguments.of("next-app-runtime.js", List.of(new ChunkPaths("/_next/", Set.of(
                        "static/chunks/2351-c23548127c00097a.js",
                        "static/chunks/f91744fa-9e3183fdf0c14451.js",
                        "static/chunks/9090-03ca6e638055d282.js",
                        "static/chunks/59bec797.200daf6ed35c42d0.js",
                        "static/chunks/7741.9813e80e3a59d1d6.js",
                        "static/chunks/8468.692a7d4a07636790.js",
                        "static/chunks/9634.dad0582ffe72c5ce.js")))),
                Arguments.of("cdn-runtime.js", List.of(new ChunkPaths(
                        "https://static.example.net/web/_next/", Set.of(
                        "static/chunks/cfb42096.8aa9c17bc88ce35f.js",
                        "static/chunks/56ae8f48.1ba6a7171cce3990.js",
                        "static/chunks/4569.51ad988cfd34da07.js",
                        "static/chunks/6239.b3f755afcf0bf4ce.js",
                        "static/chunks/6679.7d3f72b75b7a3b5e.js",
                        "static/css/2e98fbb49b118e4c.css")))),
                Arguments.of("auto-public-path-runtime.js", List.of(new ChunkPaths(null, Set.of(
                        "./1235.c025f58ec100dd91f44b.chunk.js",
                        "./1567.bf2bf64fecdf15de0f5a.chunk.js",
                        "./1950.15da6c97e33b332cce54.chunk.js",
                        "./3688.208d23e7d76c64bca421.chunk.js")))),
                Arguments.of("overridden-public-path-runtime.js", List.of()));
    }

    @ParameterizedTest
    @MethodSource("fixtures")
    void findsChunksInRuntimes(String fixture, List<ChunkPaths> expected) throws IOException {
        String script = IOUtils.resourceToString(
                "/org/archive/modules/extractor/js/webpack/" + fixture, StandardCharsets.UTF_8);
        assertEquals(expected, finder.find(script));
    }

    @Test
    void namesWithFallbackToId() {
        assertEquals(List.of(new ChunkPaths("https://cdn.example.com/", Set.of(
                        "assets/home-0a1b.js", "assets/17-2c3d.js"))),
                finder.find("p.u=e=>\"assets/\"+({5:\"home\",9:\"admin\"}[e]||e)+\"-\""
                        + "+{5:\"0a1b\",17:\"2c3d\"}[e]+\".js\",p.p=\"https://cdn.example.com/\""));
    }

    @Test
    void namesWithoutHashes() {
        assertEquals(List.of(new ChunkPaths("",
                        Set.of("lib-a-1.2.3.min.js", "lib-b-1.2.3.min.js"))),
                finder.find("r.u=e=>({12:\"lib-a\",34:\"lib-b\"}[e]+\"-1.2.3.min.js\"),"
                        + "r.p=\"\""));
    }

    @Test
    void functionExpression() {
        assertEquals(List.of(new ChunkPaths("/js/", Set.of("1.aa.js", "2.bb.js"))),
                finder.find("r.u=function(e){return e+\".\"+{1:\"aa\",2:\"bb\"}[e]"
                        + "+\".js\"};r.p=\"/js/\";"));
    }

    @Test
    void ifStatements() {
        assertEquals(List.of(new ChunkPaths("/", Set.of("1-aa.js", "2.bb.js", "3.cc.js"))),
                finder.find("r.u=e=>{if(1===e)return e+\"-aa.js\";if(2===e)return"
                        + "\"2.bb.js\";return e+\".\"+{3:\"cc\"}[e]+\".js\"},r.p=\"/\""));
        assertEquals(List.of(new ChunkPaths("/", Set.of("css/1.aa.css"))),
                finder.find("r.miniCssF=e=>{if(1===e)return\"css/1.aa.css\"},"
                        + "r.p=\"/\""));
    }

    @Test
    void nativeCss() {
        assertEquals(List.of(new ChunkPaths("/", Set.of("app.aa.module.css", "2.bb.module.css"))),
                finder.find("if(r.k=e=>1===e?\"app.aa.module.css\":e+\".\"+({2:\"bb\"})[e]"
                        + "+\".module.css\",r.p=\"/\")"));
    }

    @Test
    void stringIds() {
        assertEquals(List.of(new ChunkPaths("/", Set.of("first.js", "c_second.js"))),
                finder.find("r.u=e=>\"first_ts\"===e?\"first.js\":"
                        + "\"c_\"+{\"second_ts\":\"second\"}[e]+\".js\",r.p=\"/\""));
    }

    @Test
    void minifiedNumbers() {
        assertEquals(List.of(new ChunkPaths("/", Set.of("a-0a.js", "15000-0b.js", "1020-0c.js"))),
                finder.find("r.u=e=>(1e4===e?\"a\":e)+\"-\"+{1e4:\"0a\",15e3:\"0b\","
                        + "1020:\"0c\"}[e]+\".js\",r.p=\"/\""));
    }

    @Test
    void automaticPublicPathWithUndoPath() {
        assertEquals(List.of(new ChunkPaths(null, Set.of("./../js/1.aa.js"))),
                finder.find("r.u=e=>\"js/\"+e+\".\"+{1:\"aa\"}[e]+\".js\",(()=>{"
                        + "if(!e)throw Error(\"Automatic publicPath is not supported in this "
                        + "browser\");e=e.replace(/\\/[^\\/]+$/,\"/\"),r.p=e+\"../\"})()"));
    }

    @Test
    void rspackAutomaticPublicPath() {
        assertEquals(List.of(new ChunkPaths(null, Set.of("./1.aa.js"))),
                finder.find("p.u=e=>e+\".\"+{1:\"aa\"}[e]+\".js\";if(!c)throw Error("
                        + "\"Automatic publicPath is not supported in this browser\");p.p=c=c"
                        + ".replace(/^blob:|[?#].*$/g,\"\").replace(/\\/[^/]+$/,\"/\"),f={}"));
    }

    @Test
    void filenamesWithQueries() {
        assertEquals(List.of(new ChunkPaths("/", Set.of("1.js?v=aa"))),
                finder.find("r.u=e=>e+\".js?v=\"+{1:\"aa\"}[e],r.p=\"/\""));
    }

    @Test
    void severalRuntimes() {
        assertEquals(List.of(new ChunkPaths("/a/", Set.of("1.aa.js")),
                        new ChunkPaths("/b/", Set.of("2.bb.js"))),
                finder.find("r.u=e=>e+\".\"+{1:\"aa\"}[e]+\".js\",r.p=\"/a/\";"
                        + "t.u=e=>e+\".\"+{2:\"bb\"}[e]+\".js\",t.p=\"/b/\""));
    }

    @Test
    void longChains() {
        String script = "r.u=e=>e" + "+\"\"".repeat(100_000) + "+{1:\"aa\"}[e]+("
                + "\"\"||".repeat(100_000) + "\".js\"),r.p=\"/\"";
        assertEquals(List.of(new ChunkPaths("/", Set.of("1aa.js"))),
                finder.find(script));
    }

    @Test
    void longTernaryChain() {
        StringBuilder script = new StringBuilder("r.u=e=>");
        for (int i = 0; i < 2000; i++) {
            script.append(i).append("===e?\"").append(i).append(".js\":");
        }
        script.append("void 0,r.p=\"/\"");
        assertEquals(2000, finder.find(script).get(0).paths().size());
    }

    @Test
    void stopsEvaluatingAfterTooManySteps() {
        StringBuilder script = new StringBuilder("r.u=e=>");
        for (int i = 0; i < 1000; i++) {
            script.append(999_999 - i).append("===e?\"x.js\":");
        }
        script.append("e+\".\"+{");
        for (int i = 0; i < 20_000; i++) {
            script.append(i).append(":\"aa\",");
        }
        script.append("}[e]+\".js\",r.p=\"/\"");
        assertEquals(List.of(), finder.find(script));
    }

    @Test
    void ignoresWrappersOfFilenameFunction() {
        assertEquals(List.of(new ChunkPaths("/", Set.of("1.aa.js"))),
                finder.find("r.u=e=>e+\".\"+{1:\"aa\"}[e]+\".js\",r.p=\"/\",i=r.u,"
                        + "r.u=function(e){var a=i(e),c=l[e];return c?a+\"?r=\"+c:a}"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            // no chunk ids
            "r.u=e=>e+\".js\",r.p=\"/\"",
            "r.miniCssF=e=>{},r.p=\"/\"",
            // public path changed at run time
            "r.u=e=>e+\".\"+{1:\"aa\"}[e]+\".js\",r.p=\"/\";r.p=window.cdn",
            // public path not set, or not a literal
            "r.u=e=>e+\".\"+{1:\"aa\"}[e]+\".js\"",
            "r.u=e=>e+\".\"+{1:\"aa\"}[e]+\".js\",r.p=window.cdn+\"/\"",
            // unsupported expressions
            "r.u=e=>t+\".\"+{1:\"aa\"}[e]+\".js\",r.p=\"/\"",
            "r.u=e=>`${e}.${{1:\"aa\"}[e]}.js`,r.p=\"/\"",
            "r.u=e=>e+\".\"+{1:\"a\\u0061\"}[e]+\".js\",r.p=\"/\"",
            "r.u=e=>e+\".\"+{1:\"aa\"}[e]+\".js\"??x,r.p=\"/\"",
            "r.u=e=>{var t={1:\"aa\"}[e];return e+\".\"+t+\".js\"},r.p=\"/\"",
            // not a plain variable
            "a.r.u=e=>e+\".\"+{1:\"aa\"}[e]+\".js\",a.r.p=\"/\"",
            "1r.u=e=>e+\".\"+{1:\"aa\"}[e]+\".js\",1r.p=\"/\"",
            // not a function
            "x.u=\"1.aa.js\",x.p=\"/\"",
            // automatic public path with more than a suffix
            "r.u=e=>e+\".\"+{1:\"aa\"}[e]+\".js\",(()=>{throw Error(\"Automatic publicPath "
                    + "is not supported in this browser\")}),r.p=e+\"/\"+x",
            "r.u=e=>e+\".\"+{1:\"aa\"}[e]+\".js\",(()=>{throw Error(\"Automatic publicPath "
                    + "is not supported in this browser\")}),r.p=e.replace(/a/,x)"})
    void findsNothing(String script) {
        assertEquals(List.of(), finder.find(script));
    }

    @ParameterizedTest
    @ValueSource(strings = {"(", "{a:", "void ", "1?"})
    void deeplyNestedExpressions(String nesting) {
        String script = "r.u=e=>" + nesting.repeat(100_000) + "e" + ",r.p=\"/\"";
        assertEquals(List.of(), finder.find(script));
    }
}
