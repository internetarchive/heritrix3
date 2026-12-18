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

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Chunk files that a bundler's code can load, at paths relative to
 * publicPath, or if it's null, relative to the script that lists them, as
 * described by {@link #relativeToScript}.
 */
public record ChunkPaths(String publicPath, Set<String> paths) {

    /**
     * Returns the chunks' URLs relative to scriptUrl, the URL of the script
     * that lists them, ignoring publicPath. Paths that start with ./ or ../
     * are relative to the script itself. The others are relative to the
     * directory the bundler puts its chunks under, which is taken to be the
     * script's directory minus the chunk directory it ends with, like
     * static/chunks/ in Next.js builds. They're left out if the script's
     * directory doesn't end with any of their directories.
     */
    public List<String> relativeToScript(String scriptUrl) {
        String url = scriptUrl.replaceFirst("[?#].*", "");
        String directory = url.substring(0, url.lastIndexOf('/') + 1);
        String chunkDirectory = "";
        for (String path : paths) {
            String d = path.substring(0, path.lastIndexOf('/') + 1);
            if (!isScriptRelative(path) && d.length() > chunkDirectory.length()
                    && directory.endsWith("/" + d)) {
                chunkDirectory = d;
            }
        }
        String base = chunkDirectory.isEmpty() ? null
                : directory.substring(0, directory.length() - chunkDirectory.length());
        List<String> urls = new ArrayList<>();
        for (String path : paths) {
            if (isScriptRelative(path)) {
                urls.add(path);
            } else if (base != null) {
                urls.add(base + path);
            }
        }
        return urls;
    }

    private static boolean isScriptRelative(String path) {
        return path.startsWith("./") || path.startsWith("../");
    }
}
