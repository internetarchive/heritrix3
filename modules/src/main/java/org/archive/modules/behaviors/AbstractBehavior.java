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

import org.archive.spring.HasKeyedProperties;
import org.archive.spring.KeyedProperties;

/**
 * Base class for behaviors with settings that can be overridden by sheets.
 */
public abstract class AbstractBehavior implements Behavior, HasKeyedProperties {
    protected final KeyedProperties kp = new KeyedProperties();

    @Override
    public KeyedProperties getKeyedProperties() {
        return kp;
    }

    {
        setEnabled(true);
    }

    @Override
    public boolean getEnabled() {
        return (Boolean) kp.get("enabled");
    }

    /**
     * Whether to run this behavior. To run it only on some sites, set this to false and override
     * it in a sheet.
     */
    public void setEnabled(boolean enabled) {
        kp.put("enabled", enabled);
    }
}
