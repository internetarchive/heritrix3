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
 * Saves the page's DOM as HTML, including any changes scripts have made to it. It's written to the
 * WARC file as a resource record with a URI like {@code urn:dom:https://example.org/}.
 * <p>
 * To include content that loads as the page is scrolled, put this after a
 * {@link ScrollDownBehavior} and a {@link ScrollToTopBehavior}.
 */
public class SaveDomBehavior extends AbstractBehavior {
    {
        setUriPrefix("urn:dom:");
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

    @Override
    public void run(Page page) {
        String html = page.eval(/* language=JavaScript */ """
                () => {
                    const shadowRoots = [];

                    function findShadowRoots(root) {
                        for (const element of root.querySelectorAll('*')) {
                            if (!element.shadowRoot) continue;
                            shadowRoots.push(element.shadowRoot);
                            findShadowRoots(element.shadowRoot);
                        }
                    }

                    findShadowRoots(document);
                    const doctype = document.doctype
                        ? new XMLSerializer().serializeToString(document.doctype) + '\\n' : '';
                    // getHTML() leaves out the element it's called on
                    const root = document.documentElement;
                    const [startTag] = root.cloneNode(false).outerHTML.split('</html>');
                    const content = root.getHTML({shadowRoots, serializableShadowRoots: true});
                    return doctype + startTag + content + '</html>';
                }""");
        page.curi().getAttachedResources().add(new AttachedResource(getUriPrefix(),
                "text/html; charset=utf-8", html.getBytes(StandardCharsets.UTF_8)));
    }
}
