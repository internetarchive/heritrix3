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

import java.io.Serializable;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;

import org.archive.modules.CrawlURI;
import org.archive.modules.net.CrawlHost;
import org.archive.modules.net.ServerCache;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Applies its decision to URIs whose host resolves to an IP address within one of the configured
 * ranges. Ranges are written in CIDR notation, such as {@code 10.0.0.0/8} or {@code fd00::/8}. A
 * bare address matches only itself.
 * <p>
 * The host's IP address isn't known until its DNS lookup has been done, so the rule never matches
 * a URI when it's first discovered. Set {@code recheckScope} to true on the {@code preselector}
 * bean so that scope is evaluated again just before each URI is fetched.
 *
 * <pre>
 * &lt;bean class="org.archive.modules.deciderules.IpAddressRangeDecideRule"&gt;
 *  &lt;property name="decision" value="REJECT" /&gt;
 *  &lt;property name="ipRanges"&gt;
 *   &lt;list&gt;
 *    &lt;value&gt;10.0.0.0/8&lt;/value&gt;
 *    &lt;value&gt;fd00::/8&lt;/value&gt;
 *    &lt;value&gt;192.0.2.7&lt;/value&gt;
 *   &lt;/list&gt;
 *  &lt;/property&gt;
 * &lt;/bean&gt;
 * </pre>
 */
public class IpAddressRangeDecideRule extends PredicatedDecideRule {
    private static final long serialVersionUID = 1L;

    private record Range(byte[] network, int prefixLength) implements Serializable {
        boolean contains(byte[] address) {
            if (address.length != network.length) return false;
            int fullBytes = prefixLength / 8;
            for (int i = 0; i < fullBytes; i++) {
                if (address[i] != network[i]) return false;
            }
            int remainingBits = prefixLength % 8;
            if (remainingBits == 0) return true;
            int mask = (0xff << (8 - remainingBits)) & 0xff;
            return (address[fullBytes] & mask) == (network[fullBytes] & mask);
        }
    }

    private List<String> ipRanges = List.of();
    private List<Range> ranges = List.of();

    transient protected ServerCache serverCache;

    public List<String> getIpRanges() {
        return ipRanges;
    }

    /**
     * IP address ranges to match, in CIDR notation (e.g. {@code 10.0.0.0/8}). Both IPv4 and IPv6
     * are supported.
     */
    public void setIpRanges(List<String> ipRanges) {
        List<Range> parsed = new ArrayList<>();
        for (String ipRange : ipRanges) {
            parsed.add(parseRange(ipRange));
        }
        this.ipRanges = List.copyOf(ipRanges);
        this.ranges = parsed;
    }

    public ServerCache getServerCache() {
        return serverCache;
    }

    @Autowired
    public void setServerCache(ServerCache serverCache) {
        this.serverCache = serverCache;
    }

    @Override
    protected boolean evaluate(CrawlURI curi) {
        CrawlHost host = serverCache.getHostFor(curi.getUURI());
        if (host == null || host.getIP() == null) return false;
        byte[] address = host.getIP().getAddress();
        for (Range range : ranges) {
            if (range.contains(address)) return true;
        }
        return false;
    }

    private static Range parseRange(String ipRange) {
        String text = ipRange.trim();
        int slash = text.indexOf('/');
        String addressText = slash < 0 ? text : text.substring(0, slash);
        byte[] network = parseAddress(addressText);
        if (network == null) {
            throw new IllegalArgumentException("Invalid IP address in range: " + ipRange);
        }
        int maxPrefixLength = network.length * 8;
        int prefixLength = maxPrefixLength;
        if (slash >= 0) {
            try {
                prefixLength = Integer.parseInt(text.substring(slash + 1));
            } catch (NumberFormatException e) {
                prefixLength = -1;
            }
            if (prefixLength < 0 || prefixLength > maxPrefixLength) {
                throw new IllegalArgumentException("Invalid prefix length in range: " + ipRange);
            }
        }
        return new Range(network, prefixLength);
    }

    /**
     * Parses an IP address literal without ever falling back to a DNS lookup.
     *
     * @return the address bytes, or null if it isn't a valid literal
     */
    private static byte[] parseAddress(String text) {
        if (text.contains(":")) {
            // getByName() only treats text as a literal if it starts with a hex digit or colon
            if (text.charAt(0) == '.') return null;
            for (int i = 0; i < text.length(); i++) {
                char c = text.charAt(i);
                boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f')
                        || (c >= 'A' && c <= 'F');
                if (!hex && c != ':' && c != '.') return null;
            }
            try {
                // getByName() parses hex-and-colon text as a literal without a DNS lookup
                return InetAddress.getByName(text).getAddress();
            } catch (UnknownHostException e) {
                return null;
            }
        }
        String[] parts = text.split("\\.", -1);
        if (parts.length != 4) return null;
        byte[] address = new byte[4];
        for (int i = 0; i < 4; i++) {
            String part = parts[i];
            if (part.isEmpty() || part.length() > 3) return null;
            // some parsers read a leading zero as octal, so reject it as ambiguous
            if (part.length() > 1 && part.charAt(0) == '0') return null;
            for (int j = 0; j < part.length(); j++) {
                if (part.charAt(j) < '0' || part.charAt(j) > '9') return null;
            }
            int value = Integer.parseInt(part);
            if (value > 255) return null;
            address[i] = (byte) value;
        }
        return address;
    }
}
