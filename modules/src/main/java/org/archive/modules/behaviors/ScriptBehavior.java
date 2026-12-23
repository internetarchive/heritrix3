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

package org.archive.modules.behaviors;

import org.apache.commons.io.IOUtils;
import org.archive.io.ReadSource;

import java.io.IOException;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Runs a custom script on the page. For example, this clicks a button and waits for a second:
 * <pre>
 * document.querySelector('button.show-all')?.click();
 * await new Promise(resolve =&gt; setTimeout(resolve, 1000));
 * </pre>
 */
public class ScriptBehavior extends AbstractBehavior {
    private final Map<ReadSource, String> functions = new ConcurrentHashMap<>();

    /**
     * The script to run. It can be given directly, or use a
     * {@link org.archive.spring.ConfigFile} to read it from a file. The file is only read once, so
     * changes to it during a crawl have no effect.
     */
    public void setScript(ReadSource script) {
        kp.put("script", script);
    }

    public ReadSource getScript() {
        return (ReadSource) kp.get("script");
    }

    {
        setSandbox(true);
    }
    /**
     * Whether to keep the script separate from the page's own scripts, so that it isn't affected
     * if they replace built-in functions. A sandboxed script can use and change the page's
     * content, but not the variables and functions its scripts define. Turn this off if the
     * script needs those.
     */
    public void setSandbox(boolean sandbox) {
        kp.put("sandbox", sandbox);
    }

    public boolean getSandbox() {
        return (Boolean) kp.get("sandbox");
    }

    {
        setTimeout(30000);
    }
    /**
     * Maximum time to wait for the script to finish, in milliseconds. The script isn't stopped,
     * but the behaviors after it start.
     */
    public void setTimeout(long timeout) {
        kp.put("timeout", timeout);
    }

    public long getTimeout() {
        return (Long) kp.get("timeout");
    }

    @Override
    public void run(Page page) {
        Duration timeout = Duration.ofMillis(getTimeout());
        if (getSandbox()) {
            page.eval(timeout, function());
        } else {
            page.evalUnsandboxed(timeout, function());
        }
    }

    private String function() {
        ReadSource source = getScript();
        if (source == null) throw new IllegalStateException("script isn't set");
        return functions.computeIfAbsent(source, ScriptBehavior::readFunction);
    }

    private static String readFunction(ReadSource source) {
        try (Reader reader = source.obtainReader()) {
            String script = IOUtils.toString(reader);
            // Ensure a mistyped path is noticed, as ConfigFile creates missing files
            if (script.isBlank()) {
                throw new IllegalStateException("The script is empty or its file is missing");
            }
            return "async () => {\n" + script + "\n}";
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
