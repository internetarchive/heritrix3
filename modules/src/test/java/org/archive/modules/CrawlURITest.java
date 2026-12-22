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
package org.archive.modules;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.archive.bdb.KryoBinding;
import org.archive.modules.extractor.HTMLLinkContext;
import org.archive.modules.extractor.Hop;
import org.archive.modules.extractor.LinkContext;
import org.archive.net.UURIFactory;
import org.junit.jupiter.api.Test;

import com.sleepycat.je.DatabaseEntry;

class CrawlURITest {

    @Test
    void keepsOriginalViaContextAcrossRedirects() throws Exception {
        CrawlURI page = new CrawlURI(UURIFactory.getInstance("https://example.com/"));
        CrawlURI image = page.createCrawlURI("/image.gif", HTMLLinkContext.IMG_SRC, Hop.EMBED);
        CrawlURI redirect = image.createCrawlURI("/moved.gif", HTMLLinkContext.get("location:"),
                Hop.REFER);
        CrawlURI redirect2 = redirect.createCrawlURI("/", HTMLLinkContext.get("location:"),
                Hop.REFER);

        assertNull(page.getOriginalViaContext());
        assertEquals(HTMLLinkContext.IMG_SRC, image.getOriginalViaContext());
        assertEquals(HTMLLinkContext.IMG_SRC, redirect.getOriginalViaContext());
        assertEquals(HTMLLinkContext.IMG_SRC, redirect2.getOriginalViaContext());
    }

    @Test
    void doesNotPassOriginalViaContextToLinksOfRedirectTargets() throws Exception {
        CrawlURI page = new CrawlURI(UURIFactory.getInstance("https://example.com/"));
        CrawlURI image = page.createCrawlURI("/image.gif", HTMLLinkContext.IMG_SRC, Hop.EMBED);
        CrawlURI redirect = image.createCrawlURI("/", HTMLLinkContext.get("location:"),
                Hop.REFER);
        CrawlURI link = redirect.createCrawlURI("/next", HTMLLinkContext.A_HREF, Hop.NAVLINK);

        assertEquals(HTMLLinkContext.A_HREF, link.getOriginalViaContext());
    }

    @Test
    void kryoRoundTripKeepsOriginalViaContext() throws Exception {
        CrawlURI image = new CrawlURI(UURIFactory.getInstance("https://example.com/image.gif"),
                "LE", UURIFactory.getInstance("https://example.com/"), HTMLLinkContext.IMG_SRC);
        CrawlURI redirect = image.createCrawlURI("/", LinkContext.NAVLINK_MISC, Hop.REFER);

        KryoBinding<CrawlURI> binding = new KryoBinding<>(CrawlURI.class);
        DatabaseEntry entry = new DatabaseEntry();
        binding.objectToEntry(redirect, entry);
        CrawlURI restored = binding.entryToObject(entry);

        assertEquals(HTMLLinkContext.IMG_SRC, restored.getOriginalViaContext());
    }

    @Test
    void processingCleanupDropsAttachedResources() throws Exception {
        CrawlURI curi = new CrawlURI(UURIFactory.getInstance("https://example.com/"));
        curi.getAttachedResources().add(new AttachedResource("urn:view:", "image/png", new byte[1]));

        curi.processingCleanup();

        assertEquals(0, curi.getAttachedResources().size());
    }
}
