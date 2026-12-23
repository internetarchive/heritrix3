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

import org.archive.modules.AttachedResource;
import org.archive.util.UriUtils;

import java.nio.charset.StandardCharsets;

/**
 * Saves the page's visible text, to a text/plain resource record with a URI like
 * {@code urn:text:https://example.org/}. Text in closed {@code <details>} elements is included.
 * Navigation menus are left out by default, if the page marks them as navigation.
 * <p>
 * To include text that loads as the page is scrolled, put this after a {@link ScrollDownBehavior}
 * and a {@link ScrollToTopBehavior}.
 */
public class SaveTextBehavior extends AbstractBehavior {
    {
        setUriPrefix("urn:text:");
    }
    /**
     * Put before the page's URL to make the resource record's URI. It must end with a colon.
     */
    public void setUriPrefix(String uriPrefix) {
        kp.put("uriPrefix", UriUtils.checkUriPrefix(uriPrefix));
    }

    public String getUriPrefix() {
        return (String) kp.get("uriPrefix");
    }

    {
        setExcludeSelector("nav, [role=navigation]");
    }
    /**
     * CSS selector for elements to leave out of the text, along with everything inside them.
     */
    public void setExcludeSelector(String excludeSelector) {
        kp.put("excludeSelector", excludeSelector);
    }

    public String getExcludeSelector() {
        return (String) kp.get("excludeSelector");
    }

    @Override
    public void run(Page page) {
        String text = page.eval(/* language=JavaScript */ """
                (excludeSelector) => {
                    // these only show their contents in browsers that don't support them
                    const unsupported = 'audio, canvas, iframe, video';
                    let text = '';

                    // visits nodes in the order they're displayed, including shadow DOM
                    function visit(node, visible) {
                        if (node.nodeType === Node.TEXT_NODE) {
                            if (visible) text += node.nodeValue.replace(/\\s+/g, ' ');
                        } else if (node.nodeType === Node.ELEMENT_NODE) {
                            const style = getComputedStyle(node);
                            if (style.display === 'none') return;
                            if (node.matches(unsupported)) return;
                            if (excludeSelector && node.matches(excludeSelector)) return;
                            const inline = /^(inline|contents|ruby)/.test(style.display);
                            if (!inline || node.localName === 'br') text += '\\n';
                            const slotted = node.assignedNodes?.() ?? [];
                            const children = slotted.length ? slotted
                                : (node.shadowRoot ?? node).childNodes;
                            for (const child of children) {
                                visit(child, style.visibility === 'visible');
                            }
                            if (!inline) text += '\\n';
                        }
                    }

                    visit(document.documentElement, true);
                    return text.replace(/ +/g, ' ').replace(/ ?\\n\\s*/g, '\\n').trim();
                }""", getExcludeSelector());
        if (text.isEmpty()) return;
        page.curi().getAttachedResources().add(new AttachedResource(getUriPrefix(),
                "text/plain; charset=utf-8", text.getBytes(StandardCharsets.UTF_8)));
    }
}
