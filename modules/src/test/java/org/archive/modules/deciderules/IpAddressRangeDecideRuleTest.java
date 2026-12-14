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
package org.archive.modules.deciderules;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetAddress;
import java.util.List;

import org.archive.modules.CrawlURI;
import org.archive.modules.fetcher.DefaultServerCache;
import org.archive.net.UURIFactory;
import org.junit.jupiter.api.Test;

public class IpAddressRangeDecideRuleTest {

    private final DefaultServerCache serverCache = new DefaultServerCache();

    private IpAddressRangeDecideRule rule(String... ranges) {
        IpAddressRangeDecideRule rule = new IpAddressRangeDecideRule();
        rule.setServerCache(serverCache);
        rule.setIpRanges(List.of(ranges));
        return rule;
    }

    private CrawlURI uriResolvingTo(String ip) throws Exception {
        String host = "host-" + ip.replace(':', '-').replace('.', '-') + ".example";
        serverCache.getHostFor(host).setIP(InetAddress.getByName(ip), 3600);
        return new CrawlURI(UURIFactory.getInstance("http://" + host + "/"));
    }

    @Test
    public void testIpv4() throws Exception {
        IpAddressRangeDecideRule rule = rule("10.0.0.0/8", "172.16.0.0/12");
        assertTrue(rule.evaluate(uriResolvingTo("10.1.2.3")));
        assertTrue(rule.evaluate(uriResolvingTo("172.16.0.1")));
        assertTrue(rule.evaluate(uriResolvingTo("172.31.255.255")));
        assertFalse(rule.evaluate(uriResolvingTo("172.32.0.0")));
        assertFalse(rule.evaluate(uriResolvingTo("11.0.0.1")));
    }

    @Test
    public void testIpv6() throws Exception {
        IpAddressRangeDecideRule rule = rule("fd00::/8", "2001:db8::/33");
        assertTrue(rule.evaluate(uriResolvingTo("fd12:3456::1")));
        assertTrue(rule.evaluate(uriResolvingTo("2001:db8:7fff::1")));
        assertFalse(rule.evaluate(uriResolvingTo("2001:db8:8000::1")));
        assertFalse(rule.evaluate(uriResolvingTo("fe80::1")));
    }

    @Test
    public void testFamiliesDontMix() throws Exception {
        assertFalse(rule("::/0").evaluate(uriResolvingTo("10.0.0.1")));
        assertFalse(rule("0.0.0.0/0").evaluate(uriResolvingTo("fd00::1")));
    }

    @Test
    public void testBareAddressAndZeroPrefix() throws Exception {
        IpAddressRangeDecideRule rule = rule("192.0.2.7", "::1");
        assertTrue(rule.evaluate(uriResolvingTo("192.0.2.7")));
        assertFalse(rule.evaluate(uriResolvingTo("192.0.2.8")));
        assertTrue(rule.evaluate(uriResolvingTo("::1")));
        assertTrue(rule("0.0.0.0/0").evaluate(uriResolvingTo("203.0.113.1")));
    }

    @Test
    public void testHostBitsInNetworkAreIgnored() throws Exception {
        assertTrue(rule("10.9.9.9/8").evaluate(uriResolvingTo("10.1.2.3")));
    }

    @Test
    public void testUnresolvedHostDoesNotMatch() throws Exception {
        CrawlURI curi = new CrawlURI(UURIFactory.getInstance("http://unresolved.example/"));
        assertFalse(rule("0.0.0.0/0").evaluate(curi));
    }

    @Test
    public void testInvalidRanges() {
        for (String bad : List.of("", "10.0.0.0/33", "10.0.0.0/-1", "10.0.0.0/x", "10.0.0/8",
                "10.0.0.256/8", "1.2.3.4.5", "example.com", "fd00::/129", "fe80::1%eth0",
                "zz:1", ".:1", "Ａ::1", "010.0.0.1", "10.0.0.00/8")) {
            assertThrows(IllegalArgumentException.class, () -> rule(bad), bad);
        }
    }
}
