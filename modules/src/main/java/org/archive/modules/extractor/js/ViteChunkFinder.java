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
 * Finds the chunk files that a Vite build preloads along with its dynamic
 * imports. Vite lists them at the top of the importing script, like
 * {@code const __vite__mapDeps=(i,m=__vite__mapDeps,d=(m.f||(m.f=["assets/a.js",
 * "assets/a.css"])))=>i.map(i=>d[i]);}. The paths are relative to the
 * build's base URL, or to the script if they start with ./ or ../.
 */
public final class ViteChunkFinder implements ChunkFinder {

    private static final Pattern DEPENDENCY_LIST = Pattern.compile(
            "__vite__mapDeps=\\(i,m=__vite__mapDeps,d=\\(m\\.f\\|\\|\\(m\\.f=\\["
            + "(" + TurbopackChunkFinder.STRING + "(?:," + TurbopackChunkFinder.STRING + ")*+)\\]");

    @Override
    public List<ChunkPaths> find(CharSequence script) {
        Set<String> paths = new LinkedHashSet<>();
        Matcher list = DEPENDENCY_LIST.matcher(script);
        while (list.find()) {
            paths.addAll(TurbopackChunkFinder.stringValues(list.group(1)));
        }
        return paths.isEmpty() ? List.of() : List.of(new ChunkPaths(null, paths));
    }
}
