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

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds the chunk files that Turbopack code loads, which it lists as paths
 * relative to the chunk base path, like
 * {@code Promise.all(["static/chunks/0a1b.js"].map(t=>e.l(t)))} for a dynamic
 * import, or {@code otherChunks:["static/chunks/0a1b.js"]} in the runtime.
 */
public final class TurbopackChunkFinder implements ChunkFinder {

    // a string literal, or a template literal without substitutions, as some minifiers write
    static final String STRING = "(?:\"[^\"\\\\\\n]*+\"|`[^`\\\\$\\n]*+`)";
    private static final Pattern STRING_LITERAL = Pattern.compile(STRING);

    // a path, or a path and the smaller chunks it can be loaded as instead
    private static final String ELEMENT = "(?:" + STRING + "|\\{path:" + STRING
            + ",moduleChunks:\\[" + STRING + "(?:," + STRING + ")*+\\]\\})";

    private static final String ARRAY = "\\[(" + ELEMENT + "(?:," + ELEMENT + ")*+)\\]";

    // searched for one at a time, since a pattern that can start with either is much slower
    private static final List<Pattern> CHUNK_LISTS = List.of(
            Pattern.compile("Promise\\.all\\(" + ARRAY
                    + "\\.map\\(([\\w$]+)=>[\\w$]+\\.l\\(\\2\\)\\)\\)"),
            Pattern.compile("\\{otherChunks:" + ARRAY));

    @Override
    public List<ChunkPaths> find(CharSequence script) {
        Set<String> paths = new LinkedHashSet<>();
        for (Pattern chunkList : CHUNK_LISTS) {
            Matcher list = chunkList.matcher(script);
            while (list.find()) {
                paths.addAll(stringValues(list.group(1)));
            }
        }
        return paths.isEmpty() ? List.of() : List.of(new ChunkPaths(null, paths));
    }

    /** Returns the values of the double-quoted strings in code. */
    static Set<String> stringValues(CharSequence code) {
        Set<String> values = new LinkedHashSet<>();
        Matcher string = STRING_LITERAL.matcher(code);
        while (string.find()) {
            values.add(code.subSequence(string.start() + 1, string.end() - 1).toString());
        }
        return values;
    }
}
