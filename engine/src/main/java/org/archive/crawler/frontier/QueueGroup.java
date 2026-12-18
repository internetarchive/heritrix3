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
package org.archive.crawler.frontier;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Pattern;

import org.archive.modules.CrawlURI;
import org.archive.modules.deciderules.DecideRule;

/**
 * A "queue group": a set of otherwise-independent per-host work queues
 * that a crawler should treat as sharing a single web server for the
 * purposes of politeness and scheduling.
 *
 * <p>The URLs are <b>not</b> merged into a single queue: each host keeps its
 * own {@link WorkQueue} (its own {@code classKey}). The group only adds, on
 * top of the existing flat scheduler:</p>
 * <ul>
 *   <li>a <b>shared politeness gate</b>: at most {@link #maxParallelInGroup}
 *       member queues may be "in process" simultaneously, and a shared
 *       cool-down of at least {@link #groupMinDelayMs} ms is enforced between
 *       fetches of the group;</li>
 *   <li>a <b>round-robin rotation</b> among the group's member queues, so the
 *       crawler alternates between hosts (european-union.europa.eu, then
 *       commission.europa.eu, ...) instead of draining one host first. Members
 *       that are not currently ready (snoozed, empty) are simply skipped.</li>
 * </ul>
 *
 * <p>With {@code maxParallelInGroup=1} and a shared cool-down, the whole group
 * behaves as a single scheduling unit toward the server (the "17/50" balance
 * described in the ticket): its member hosts share a single fetch slot.</p>
 *
 * <p>All rotation/gate state is transient and simply reset on
 * restart/checkpoint.</p>
 *
 * <p><b>Limitation — precedence:</b> the group logic (shared gate and
 * round-robin rotation) operates only on queues that are already ready and is
 * precedence-agnostic: the rotation cycles over members in discovery order, not
 * in precedence order. Queue precedence is only honored upstream, when inactive
 * queues are promoted to ready. Therefore mixing queues meant to have different
 * precedences in the same group is <b>not supported</b>: within a group the
 * rotation treats all members as equivalent regardless of their precedence.</p>
 *
 * <p>Members are matched against a queue's {@code classKey}. A member can be
 * declared in one of four separate, dedicated properties:</p>
 * <ul>
 *   <li><b>{@link #groupMembersByName}</b>: exact {@code classKey} match,
 *       taking precedence over the other groups and matchers;</li>
 *   <li><b>{@link #groupMembersByHost}</b> (e.g. {@code european-union.europa.eu}):
 *       exact host match;</li>
 *   <li><b>{@link #groupMembersByRegex}</b> (e.g. {@code .*\.europa\.eu}): full
 *       match on the host part of the classKey;</li>
 *   <li><b>{@link #groupMembersBySurt}</b> (SURT syntax, e.g. {@code
 *       (eu,europa,} or {@code http://(eu,europa,commission,)}): see
 *       {@link #matchesSurt}.</li>
 *   <li><b>{@link #groupMembersByDecideRule}</b>: an arbitrary
 *       {@link DecideRule} evaluated against the real {@link CrawlURI} when
 *       one is available (see
 *       {@link QueueGroupManager#groupFor(CrawlURI)}). A URI is a member when
 *       the rule returns {@code ACCEPT}. Because a DecideRule needs a
 *       {@code CrawlURI} (not a bare {@code classKey}), membership is resolved
 *       at enqueue time and then cached per {@code classKey}, so later
 *       classKey-only lookups keep returning the same group.</li>
 * </ul>
 *
 * <p>An exact name match is only vetoed by a runtime exclusion by name;
 * configured host, regex and SURT exclusions do not override it.</p>
 *
 * <p><b>Exclusions:</b> three further lists ({@link #excludeGroupMembersByHost},
 * {@link #excludeGroupMembersByRegex}, {@link #excludeGroupMembersBySurt}) <i>veto</i> a queue. Host
 * and regex use the same matching rules as the member lists; the SURT
 * exclusion is written in real SURT syntax (e.g. {@code (org,europe,france,}),
 * see {@link #matchesSurt}. A classKey that matches any
 * exclusion is never a member of the group, whatever the member matchers (and
 * the DecideRule) say. Exclusions are evaluated first. Like the member
 * matchers, they only see the classKey: they exclude whole queues (hosts),
 * not URL paths.</p>
 */
public class QueueGroup implements Serializable {
    private static final long serialVersionUID = 1L;

    /** Human-readable, unique name of the group (e.g. "europa_eu"). */
    protected String name;

    /** Exact queue classKeys, used for persistent/manual membership. */
    protected List<String> groupMembersByName =
            new CopyOnWriteArrayList<String>();

    /*
     * The matcher lists are modified at runtime (scripting console) while the
     * frontier thread iterates them in matches(): they must be safe for
     * concurrent modification, hence copy-on-write lists.
     */

    /** Exact host member matchers (see class javadoc). */
    protected List<String> groupMembersByHost =
            new CopyOnWriteArrayList<String>();

    /** Regex member matchers, matched against the host part of the classKey. */
    protected List<Pattern> groupMembersByRegex =
            new CopyOnWriteArrayList<Pattern>();

    /**
     * SURT member matchers in SURT syntax, matched against the SURT form of
     * the host of the classKey.
     */
    protected List<String> groupMembersBySurt =
            new CopyOnWriteArrayList<String>();

    /**
     * Optional DecideRule member matcher, evaluated against the real
     * {@link CrawlURI}. A URI is a member of this group when the rule returns
     * {@link org.archive.modules.deciderules.DecideResult#ACCEPT}.
     */
    protected DecideRule groupMembersByDecideRule;

    /**
     * Exact host exclusions (same matching as {@link #groupMembersByHost}:
     * the key itself, {@code host#port} and {@code host+subqueue}). An
     * excluded classKey is never a member, whatever the member matchers say.
     */
    protected List<String> excludeGroupMembersByHost =
            new CopyOnWriteArrayList<String>();

    /** Regex exclusions, matched against the host part of the classKey. */
    protected List<Pattern> excludeGroupMembersByRegex =
            new CopyOnWriteArrayList<Pattern>();

    /**
     * SURT exclusions in SURT syntax (e.g. {@code (org,europe,france,}),
     * matched against the SURT form of the host of the classKey.
     */
    protected List<String> excludeGroupMembersBySurt =
            new CopyOnWriteArrayList<String>();

    /**
     * Queue names excluded at runtime (see
     * {@link QueueGroupManager#excludeGroupMember}). Each value is a
     * name base (see {@link #nameBase}): the classKey without its
     * {@code #port} / {@code +subqueue} suffix, in the form produced by the
     * queue assignment policy (host, or SURT). Every queue whose base is that
     * name, or a sub-domain of it (see {@link #coversName}), is excluded,
     * whatever its port.
     */
    protected List<String> excludeByName =
            new CopyOnWriteArrayList<String>();

    /** Max member queues collected simultaneously (shared concurrency). */
    protected int maxParallelInGroup = 1;

    /** Minimal shared delay (ms) between two fetches of the group. */
    protected long groupMinDelayMs = 0;

    // ---- transient scheduling/politeness state ----

    /** Number of member queues currently "in process". */
    protected transient int activeCount = 0;

    /** Shared cool-down: no fetch before this epoch-ms. */
    protected transient long wakeTime = 0;

    /** Rotation pointer for round-robin over members. */
    protected transient int rotationIndex = 0;

    /**
     * Concrete member queue keys discovered at runtime, in first-seen order.
     * The configured member lists are only <i>matchers</i>; the actual
     * per-host classKeys that fall into this group are collected here to drive
     * the round-robin rotation. Transient: rebuilt as queues are encountered.
     */
    protected transient java.util.LinkedHashSet<String> discoveredMembers =
            new java.util.LinkedHashSet<String>();

    /**
     * Member queue keys currently <i>parked</i> because the shared gate was
     * closed (concurrency ceiling reached and/or cool-down). Parked queues are
     * neither ready nor snoozed nor in-process: they are simply waiting for a
     * slot to be released via {@link #release(long, long)}, at which point the
     * frontier pops one of them (see {@link #pollWaiting()}) and re-readies
     * it. This replaces a polling snooze/ready cycle with an event-driven
     * wake-up. The wait list itself is transient; {@link BdbFrontier} saves
     * these keys in its active-queue checkpoint file and restores them as ready
     * queues on recovery.
     */
    protected transient java.util.LinkedHashSet<String> waitingMembers =
            new java.util.LinkedHashSet<String>();

    /** See {@link #getSuspendedMembers()}. */
    protected transient java.util.Set<String> suspendedMembers =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    public QueueGroup() {
    }

    /**
     * Re-initialize the transient scheduling state, which is left null/zero by
     * Java deserialization (field initializers are not run).
     */
    private void readObject(java.io.ObjectInputStream in)
            throws java.io.IOException, ClassNotFoundException {
        in.defaultReadObject();
        // exclusion lists are absent from objects serialized before they existed
        if (excludeGroupMembersByHost == null) {
            excludeGroupMembersByHost = new CopyOnWriteArrayList<String>();
        }
        if (excludeGroupMembersByRegex == null) {
            excludeGroupMembersByRegex = new CopyOnWriteArrayList<Pattern>();
        }
        if (excludeGroupMembersBySurt == null) {
            excludeGroupMembersBySurt = new CopyOnWriteArrayList<String>();
        }
        if (excludeByName == null) {
            excludeByName = new CopyOnWriteArrayList<String>();
        }
        if (groupMembersByName == null) {
            groupMembersByName = new CopyOnWriteArrayList<String>();
        }
        discoveredMembers = new java.util.LinkedHashSet<String>();
        waitingMembers = new java.util.LinkedHashSet<String>();
        suspendedMembers = java.util.concurrent.ConcurrentHashMap.newKeySet();
    }

    public QueueGroup(String name) {
        this.name = name;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public List<String> getGroupMembersByName() {
        return groupMembersByName;
    }

    public void setGroupMembersByName(List<String> groupMembersByName) {
        java.util.Set<String> unique = new java.util.LinkedHashSet<String>();
        if (groupMembersByName != null) {
            for (String member : groupMembersByName) {
                if (member != null && !member.trim().isEmpty()) {
                    unique.add(member.trim());
                }
            }
        }
        this.groupMembersByName = new CopyOnWriteArrayList<String>(unique);
    }

    public List<String> getGroupMembersByHost() {
        return groupMembersByHost;
    }

    public void setGroupMembersByHost(List<String> groupMembersByHost) {
        this.groupMembersByHost = (groupMembersByHost != null)
                ? new CopyOnWriteArrayList<String>(
                        new java.util.LinkedHashSet<String>(groupMembersByHost))
                : new CopyOnWriteArrayList<String>();
    }

    public List<Pattern> getGroupMembersByRegex() {
        return groupMembersByRegex;
    }

    public void setGroupMembersByRegex(List<Pattern> groupMembersByRegex) {
        List<Pattern> unique = new ArrayList<Pattern>();
        if (groupMembersByRegex != null) {
            java.util.Set<String> seen = new java.util.HashSet<String>();
            for (Pattern p : groupMembersByRegex) {
                if (p == null || seen.add(p.pattern())) {
                    unique.add(p);
                }
            }
        }
        this.groupMembersByRegex = new CopyOnWriteArrayList<Pattern>(unique);
    }

    public List<String> getGroupMembersBySurt() {
        return groupMembersBySurt;
    }

    public void setGroupMembersBySurt(List<String> groupMembersBySurt) {
        this.groupMembersBySurt = (groupMembersBySurt != null)
                ? new CopyOnWriteArrayList<String>(
                        new java.util.LinkedHashSet<String>(groupMembersBySurt))
                : new CopyOnWriteArrayList<String>();
    }

    public List<String> getExcludeGroupMembersByHost() {
        return java.util.Collections.unmodifiableList(excludeGroupMembersByHost);
    }

    public void setExcludeGroupMembersByHost(List<String> excludeGroupMembersByHost) {
        this.excludeGroupMembersByHost = (excludeGroupMembersByHost != null)
                ? new CopyOnWriteArrayList<String>(
                        new java.util.LinkedHashSet<String>(excludeGroupMembersByHost))
                : new CopyOnWriteArrayList<String>();
    }

    public List<Pattern> getExcludeGroupMembersByRegex() {
        return java.util.Collections.unmodifiableList(excludeGroupMembersByRegex);
    }

    public void setExcludeGroupMembersByRegex(List<Pattern> excludeGroupMembersByRegex) {
        List<Pattern> unique = new ArrayList<Pattern>();
        if (excludeGroupMembersByRegex != null) {
            java.util.Set<String> seen = new java.util.HashSet<String>();
            for (Pattern p : excludeGroupMembersByRegex) {
                if (p == null || seen.add(p.pattern())) {
                    unique.add(p);
                }
            }
        }
        this.excludeGroupMembersByRegex = new CopyOnWriteArrayList<Pattern>(unique);
    }

    public List<String> getExcludeGroupMembersBySurt() {
        return java.util.Collections.unmodifiableList(excludeGroupMembersBySurt);
    }

    public void setExcludeGroupMembersBySurt(List<String> excludeGroupMembersBySurt) {
        this.excludeGroupMembersBySurt = (excludeGroupMembersBySurt != null)
                ? new CopyOnWriteArrayList<String>(
                        new java.util.LinkedHashSet<String>(excludeGroupMembersBySurt))
                : new CopyOnWriteArrayList<String>();
    }

    public List<String> getExcludeByName() {
        return java.util.Collections.unmodifiableList(excludeByName);
    }

    public void setExcludeByName(List<String> excludeByName) {
        java.util.Set<String> bases = new java.util.LinkedHashSet<String>();
        if (excludeByName != null) {
            for (String value : excludeByName) {
                String base = nameBase(value);
                if (base != null) {
                    bases.add(base);
                }
            }
        }
        this.excludeByName = new CopyOnWriteArrayList<String>(bases);
    }

    /**
     * Queues that left this group because of an exclusion by name (see
     * {@link QueueGroupManager#excludeGroupMember}). Lifting the
     * exclusion puts them back at once, even when a DecideRule had attached
     * them (a rule cannot be evaluated from a classKey alone). Transient:
     * lost on restart, then the queue rejoins at its next enqueue.
     */
    java.util.Set<String> getSuspendedMembers() {
        return suspendedMembers;
    }

    public DecideRule getGroupMembersByDecideRule() {
        return groupMembersByDecideRule;
    }

    public void setGroupMembersByDecideRule(DecideRule groupMembersByDecideRule) {
        this.groupMembersByDecideRule = groupMembersByDecideRule;
    }

    public int getMaxParallelInGroup() {
        return maxParallelInGroup;
    }

    public void setMaxParallelInGroup(int maxParallelInGroup) {
        this.maxParallelInGroup = maxParallelInGroup;
    }

    public long getGroupMinDelayMs() {
        return groupMinDelayMs;
    }

    public void setGroupMinDelayMs(long groupMinDelayMs) {
        this.groupMinDelayMs = groupMinDelayMs;
    }

    public long getWakeTime() {
        return wakeTime;
    }

    public int getActiveCount() {
        return activeCount;
    }

    public synchronized int resetActiveCount(int count) {
        int previous = activeCount;
        activeCount = Math.max(0, count);
        return previous;
    }

    /**
     * @return the number of member queues currently parked on this group's
     *         waiting list (see {@link #park(String)}).
     */
    public synchronized int getWaitingCount() {
        return waitingMembers == null ? 0 : waitingMembers.size();
    }

    // ---- membership matching ----

    /**
     * @return the host part of a classKey, i.e. the substring before any
     *         {@code '#'} (host/port separator) or {@code '+'} (subqueue
     *         separator).
     */
    protected static String hostPart(String classKey) {
        if (classKey == null) {
            return null;
        }
        int hash = classKey.indexOf('#');
        int plus = classKey.indexOf('+');
        int cut = -1;
        if (hash >= 0 && plus >= 0) {
            cut = Math.min(hash, plus);
        } else if (hash >= 0) {
            cut = hash;
        } else if (plus >= 0) {
            cut = plus;
        }
        return (cut >= 0) ? classKey.substring(0, cut) : classKey;
    }

    /**
     * Name base of a classKey: the key without its {@code #port} or
     * {@code +subqueue} suffix, in lower case, as the queue assignment policy
     * wrote it (a host such as {@code www.x.fr}, or a SURT such as
     * {@code fr,x,www,} which always ends with a comma). No conversion between
     * host and SURT forms is made.
     *
     * @return the base, or null if the key is null or empty
     */
    static String nameBase(String classKey) {
        if (classKey == null) {
            return null;
        }
        String base = hostPart(classKey.trim());
        if (base == null || base.isEmpty()) {
            return null;
        }
        base = base.toLowerCase(java.util.Locale.ROOT);
        if (base.indexOf(',') >= 0 && !base.endsWith(",")) {
            base = base + ",";
        }
        return base;
    }

    /**
     * @return true if the queue {@code classKey} is the excluded name
     *         {@code base} (see {@link #nameBase}) or one of its sub-domains,
     *         whatever its port. For a host base ({@code x.fr}) the sub-domains
     *         are {@code *.x.fr}; for a SURT base ({@code fr,x,}) they are the
     *         keys that start with it ({@code fr,x,api,}).
     */
    static boolean coversName(String base, String classKey) {
        String key = nameBase(classKey);
        if (base == null || key == null) {
            return false;
        }
        if (key.equals(base)) {
            return true;
        }
        return base.indexOf(',') >= 0
                ? key.startsWith(base)
                : key.endsWith("." + base);
    }

    /**
     * @return true if the given exact-host value matches the given classKey.
     */
    protected boolean matchesHost(String value, String classKey) {
        if (value == null || value.isEmpty() || classKey == null) {
            return false;
        }
        if (classKey.equals(value)) {
            return true;
        }
        // hostname policy suffixes: host#port and host+subqueue
        if (classKey.startsWith(value + "#")
                || classKey.startsWith(value + "+")) {
            return true;
        }
        
        return false;
    }

    /**
     * @return true if the given regex pattern matches the host part of classKey.
     */
    protected boolean matchesRegex(Pattern pattern, String classKey) {
        if (pattern == null || classKey == null) {
            return false;
        }
        String host = hostPart(classKey);
        return host != null && pattern.matcher(host).matches();
    }

    /**
     * Converts the host part of a classKey to its SURT form: labels reversed,
     * comma separated, with a trailing comma ({@code france.europe.org#443}
     * gives {@code org,europe,france,}). IP addresses are kept as is. A
     * classKey that is already in SURT form (queue assignment policy
     * {@code SurtAuthorityQueueAssignmentPolicy}, e.g. {@code
     * org,europe,france,#8080}) is only normalized.
     */
    static String surtOfClassKey(String classKey) {
        String host = hostPart(classKey);
        if (host == null || host.isEmpty()) {
            return null;
        }
        host = host.toLowerCase(java.util.Locale.ROOT);
        if (host.indexOf(',') >= 0) {
            return host.endsWith(",") ? host : host + ",";
        }
        if (host.matches("\\d{1,3}(\\.\\d{1,3}){3}")) {
            return host + ",";
        }
        String[] labels = host.split("\\.");
        StringBuilder surt = new StringBuilder();
        for (int i = labels.length - 1; i >= 0; i--) {
            surt.append(labels[i]).append(',');
        }
        return surt.toString();
    }

    /**
     * Reads a SURT as typed by a user: an optional scheme
     * ({@code http://}), an optional opening parenthesis and an optional
     * closing one. {@code (org,europe,france,} and
     * {@code http://(org,europe,france,)} are both accepted.
     *
     * @return the SURT without scheme and parentheses (lower case), or null if
     *         nothing is left
     */
    static String normalizeSurt(String value) {
        if (value == null) {
            return null;
        }
        String s = value.trim().toLowerCase(java.util.Locale.ROOT);
        s = s.replaceFirst("^[a-z][a-z0-9+.-]*://", "");
        if (s.startsWith("(")) {
            s = s.substring(1);
        }
        if (s.endsWith(")")) {
            s = s.substring(0, s.length() - 1);
        }
        return s.isEmpty() ? null : s;
    }

    /**
     * @return true if this group explicitly contains the exact classKey and
     *         that name is not excluded at runtime
     */
    boolean matchesName(String classKey) {
        if (classKey == null || groupMembersByName == null
                || !groupMembersByName.contains(classKey)) {
            return false;
        }
        if (excludeByName != null) {
            for (String base : excludeByName) {
                if (coversName(base, classKey)) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * SURT matching, shared by {@link #groupMembersBySurt} and {@link
     * #excludeGroupMembersBySurt}. {@code value} is written in SURT syntax ({@code
     * (org,europe,france,}, {@code http://(org,europe,france,)} or {@code
     * org,europe,}); it is compared with the SURT form of the host of the
     * classKey, whether the classKey is a plain host ({@code
     * france.europe.org#443}) or already a SURT ({@code
     * org,europe,france,#8080}). Without closing parenthesis the value is a
     * prefix, so it covers the host and its sub-domains ({@code (org,europe,}
     * reaches {@code europe.org} and {@code france.europe.org}); a closing
     * parenthesis ({@code (org,europe,france,)}) restricts it to that exact
     * host. The scheme is ignored: queues are not scheme specific.
     */
    protected boolean matchesSurt(String value, String classKey) {
        String wanted = normalizeSurt(value);
        String actual = surtOfClassKey(classKey);
        if (wanted == null || actual == null) {
            return false;
        }
        if (value.trim().endsWith(")")) {
            String exact = wanted.endsWith(",") ? wanted : wanted + ",";
            return actual.equals(exact);
        }
        return actual.startsWith(wanted);
    }

    /**
     * @return true if any member of this group matches the given
     *         {@link CrawlURI}. In addition to the classKey-based matchers
     *         (see {@link #matches(String)}), the optional
     *         {@link #groupMembersByDecideRule} is evaluated against the real
     *         URI: the URI is a member when the rule returns {@code ACCEPT}.
     */
    public boolean matches(CrawlURI curi) {
        if (curi == null) {
            return false;
        }
        if (matchesName(curi.getClassKey())) {
            return true;
        }
        if (isExcluded(curi.getClassKey())) {
            return false;
        }
        if (groupMembersByDecideRule != null
                && groupMembersByDecideRule.accepts(curi)) {
            return true;
        }
        return matches(curi.getClassKey());
    }

    /**
     * @return true if any classKey-based member of this group matches the
     *         given classKey.
     */
    public boolean matches(String classKey) {
        if (classKey == null) {
            return false;
        }
        if (matchesName(classKey)) {
            return true;
        }
        if (isExcluded(classKey)) {
            return false;
        }
        if (groupMembersByHost != null) {
            for (String value : groupMembersByHost) {
                if (matchesHost(value, classKey)) {
                    return true;
                }
            }
        }
        if (groupMembersByRegex != null) {
            for (Pattern pattern : groupMembersByRegex) {
                if (matchesRegex(pattern, classKey)) {
                    return true;
                }
            }
        }
        if (groupMembersBySurt != null) {
            for (String value : groupMembersBySurt) {
                if (matchesSurt(value, classKey)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * @return true if the given classKey matches any exclusion of this group
     *         (host, regex or SURT prefix); such a queue is never a member.
     */
    public boolean isExcluded(String classKey) {
        if (classKey == null) {
            return false;
        }
        if (excludeByName != null) {
            for (String base : excludeByName) {
                if (coversName(base, classKey)) {
                    return true;
                }
            }
        }
        if (excludeGroupMembersByHost != null) {
            for (String value : excludeGroupMembersByHost) {
                if (matchesHost(value, classKey)) {
                    return true;
                }
            }
        }
        if (excludeGroupMembersByRegex != null) {
            for (Pattern pattern : excludeGroupMembersByRegex) {
                if (matchesRegex(pattern, classKey)) {
                    return true;
                }
            }
        }
        if (excludeGroupMembersBySurt != null) {
            for (String value : excludeGroupMembersBySurt) {
                if (matchesSurt(value, classKey)) {
                    return true;
                }
            }
        }
        return false;
    }

    // ---- shared politeness gate ----

    /**
     * @return true if the group can currently emit a URI: neither at its
     *         concurrency ceiling nor in a shared cool-down.
     */
    public synchronized boolean canProceed(long now) {
        return activeCount < maxParallelInGroup && now >= wakeTime;
    }

    /**
     * Reserve a shared fetch slot (call only when {@link #canProceed(long)} is
     * true, under the same lock).
     */
    public synchronized void acquire() {
        activeCount++;
    }

    /**
     * Release a previously-acquired slot and arm the shared cool-down. The
     * cool-down is the greater of the URI's own politeness delay and the
     * group's configured minimum, so all members are spaced like a single
     * visitor.
     *
     * @param now      current epoch-ms
     * @param delay_ms the per-URI politeness delay just computed
     */
    public synchronized void release(long now, long delay_ms) {
        if (activeCount > 0) {
            activeCount--;
        }
        long candidate = now + Math.max(delay_ms, groupMinDelayMs);
        if (candidate > wakeTime) {
            wakeTime = candidate;
        }
    }

    // ---- waiting list for members blocked by the shared gate ----

    /**
     * Park a member queue key on this group's waiting list because the shared
     * gate is currently closed. Idempotent. The queue will be handed back to
     * the frontier by {@link #pollWaiting()} once a slot is released.
     *
     * @param classKey the member key to park
     */
    public synchronized void park(String classKey) {
        if (classKey != null) {
            if (waitingMembers == null) {
                waitingMembers = new java.util.LinkedHashSet<String>();
            }
            waitingMembers.add(classKey);
        }
    }

    /**
     * Remove a member key from the waiting list without serving it (e.g. the
     * queue was retired or relocated while parked).
     *
     * @return true if the key was parked
     */
    public synchronized boolean unpark(String classKey) {
        return classKey != null && waitingMembers != null
                && waitingMembers.remove(classKey);
    }

    /**
     * @return true if the given member key is currently parked
     */
    public synchronized boolean isWaiting(String classKey) {
        return classKey != null && waitingMembers != null
                && waitingMembers.contains(classKey);
    }

    /**
     * @return a snapshot of the member keys currently waiting, in insertion
     *         order. The returned list is independent of the wait list.
     */
    public synchronized List<String> waitingKeys() {
        if (waitingMembers == null) {
            return new ArrayList<String>();
        }
        return new ArrayList<String>(waitingMembers);
    }

    /**
     * Pop the next parked member queue, honoring the round-robin rotation:
     * scanning from the rotation pointer over the discovered members, the
     * first one that is parked wins. Parked keys unknown to the rotation (should
     * not happen) are served last, in parking order.
     *
     * @return the popped member key, or {@code null} if nothing is parked
     */
    public synchronized String pollWaiting() {
        if (waitingMembers == null || waitingMembers.isEmpty()) {
            return null;
        }
        if (discoveredMembers != null && !discoveredMembers.isEmpty()) {
            List<String> ordered = new ArrayList<String>(discoveredMembers);
            int n = ordered.size();
            if (rotationIndex >= n) {
                rotationIndex = 0;
            }
            for (int i = 0; i < n; i++) {
                String candidate = ordered.get((rotationIndex + i) % n);
                if (waitingMembers.remove(candidate)) {
                    return candidate;
                }
            }
        }
        java.util.Iterator<String> iter = waitingMembers.iterator();
        String first = iter.next();
        iter.remove();
        return first;
    }

    /**
     * Drain the whole waiting list (e.g. operator-forced wake of all queues).
     *
     * @return the parked member keys, in parking order (possibly empty)
     */
    public synchronized List<String> drainWaiting() {
        if (waitingMembers == null || waitingMembers.isEmpty()) {
            return new ArrayList<String>();
        }
        List<String> drained = new ArrayList<String>(waitingMembers);
        waitingMembers.clear();
        return drained;
    }

    // ---- round-robin rotation over members ----

    /**
     * Register a concrete member queue key as belonging to this group, so it
     * participates in the round-robin rotation. Idempotent.
     */
    public synchronized void noteMember(String classKey) {
        if (classKey != null) {
            if (discoveredMembers == null) {
                discoveredMembers = new java.util.LinkedHashSet<String>();
            }
            discoveredMembers.add(classKey);
        }
    }

    /**
     * Forget a concrete member queue key (e.g. after an exclusion was added at
     * runtime), so it no longer takes part in the round-robin rotation.
     * Idempotent. A key parked on the waiting list is left there: the
     * frontier hands it back to circulation on the next slot release.
     *
     * <p>Package-private on purpose: it is not part of the public API and
     * does not appear in the public methods listed by the scripting console
     * (reflection on {@code getMethods()}). Groovy ignores Java visibility,
     * so it can still be called by name from the console. The key must be the
     * exact classKey (e.g. {@code host#443}): no prefix comparison is made.</p>
     *
     * @return true if the key was known
     */
    synchronized boolean forgetMember(String classKey) {
        if (classKey == null || discoveredMembers == null) {
            return false;
        }
        boolean removed = discoveredMembers.remove(classKey);
        if (removed && rotationIndex >= discoveredMembers.size()) {
            rotationIndex = 0;
        }
        return removed;
    }

    /** Clear all concrete members from the round-robin rotation. */
    synchronized void forgetAllMembers() {
        if (discoveredMembers != null) {
            discoveredMembers.clear();
        }
        rotationIndex = 0;
    }

    /**
     * @return a stable snapshot of the concrete member keys seen so far.
     */
    public synchronized List<String> memberKeys() {
        if (discoveredMembers == null) {
            return new ArrayList<String>();
        }
        return new ArrayList<String>(discoveredMembers);
    }

    /**
     * Round-robin turn test over the concrete member keys discovered so far.
     * Starting from the rotation pointer, the first member reported ready by
     * {@code readyChecker} wins the current turn; members that are not ready
     * are skipped, so a silent/snoozed/empty host never blocks the group.
     *
     * @param readyChecker tells whether a member key is currently ready
     * @param classKey     the candidate member key being considered
     * @return true if {@code classKey} is the next ready member in rotation
     */
    public synchronized boolean isTurn(
            java.util.function.Predicate<String> readyChecker, String classKey) {
        if (discoveredMembers == null || discoveredMembers.isEmpty()) {
            return true;
        }
        List<String> ordered = new ArrayList<String>(discoveredMembers);
        int n = ordered.size();
        if (rotationIndex >= n) {
            rotationIndex = 0;
        }
        // scan from rotationIndex for the first ready member
        for (int i = 0; i < n; i++) {
            String candidate = ordered.get((rotationIndex + i) % n);
            if (candidate.equals(classKey)) {
                // reached the candidate before finding any other ready member
                return true;
            }
            if (readyChecker.test(candidate)) {
                // another member is ahead of classKey in rotation and ready
                return false;
            }
        }
        // classKey not among discovered members (shouldn't happen): allow it
        return true;
    }

    /**
     * Advance the rotation pointer past the member that was just served.
     *
     * @param servedKey the member key that has just been emitted
     */
    public synchronized void advanceRotation(String servedKey) {
        if (discoveredMembers == null || discoveredMembers.isEmpty()) {
            return;
        }
        List<String> ordered = new ArrayList<String>(discoveredMembers);
        int idx = ordered.indexOf(servedKey);
        if (idx >= 0) {
            rotationIndex = (idx + 1) % ordered.size();
        }
    }
}
