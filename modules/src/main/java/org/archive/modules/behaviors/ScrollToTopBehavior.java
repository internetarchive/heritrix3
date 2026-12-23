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

/**
 * Waits for the page's network requests to stop, such as those for lazy-loaded images, and then
 * scrolls back to the top. Use this before a {@link ScreenshotBehavior} that comes after
 * behaviors which scroll the page.
 */
public class ScrollToTopBehavior extends AbstractBehavior {
    @Override
    public void run(Page page) {
        page.awaitNetworkIdle();
        // Scroll without animation, even if the page asks for smooth scrolling, and give the page
        // a moment to react, such as by restoring a header it hides while scrolled.
        page.evalPromise(/* language=JavaScript */ """
                () => new Promise(resolve => {
                    window.scrollTo({top: 0, left: 0, behavior: "instant"});
                    setTimeout(resolve, 100);
                })""");
    }
}
