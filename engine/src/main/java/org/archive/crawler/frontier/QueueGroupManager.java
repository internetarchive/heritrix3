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

import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

import org.archive.modules.CrawlURI;

/**
 * Optional bean holding the configured {@link QueueGroup}s and resolving a
 * queue's {@code classKey} to the group (if any) it belongs to.
 *
 * <p>This bean is entirely opt-in: if it is not declared in the crawl beans,
 * {@link WorkQueueFrontier} injects {@code null} and the frontier behaves
 * exactly as before. If it is declared but has no groups, every lookup returns
 * {@code null} as well.</p>
 *
 * <p>Lookups are cached per classKey. A small CRUD API is provided so groups
 * can also be adjusted at runtime from the Heritrix scripting console; any
 * mutation clears the cache. The {@code addMemberBy*}, {@code addExclusionBy*}
 * and {@code removeExclusionBy*} methods are deliberately package-private: they
 * are not useful for hot changes, so they stay out of the public API and are
 * hidden from the scripting console's introspection ({@code obj.class.methods}).</p>
 */
public class QueueGroupManager implements Serializable {
    private static final long serialVersionUID = 1L;

    /** Sentinel cached for classKeys that belong to no group. */
    private static final QueueGroup NONE = new QueueGroup("\u0000none");

    protected List<QueueGroup> groups = new CopyOnWriteArrayList<QueueGroup>();

    /** classKey -> group (or {@link #NONE}); rebuilt lazily, transient. */
    protected transient ConcurrentHashMap<String, QueueGroup> cache =
            new ConcurrentHashMap<String, QueueGroup>();

    /**
     * Durable classKey -&gt; group <i>name</i> mapping. Unlike {@link #cache}
     * (which holds live {@link QueueGroup} references and is transient), this
     * map is serialized with the checkpoint so that DecideRule-based
     * membership (resolved only from a real {@link CrawlURI} at enqueue time)
     * survives a restore: on deserialization it is re-bound to the
     * Spring-reconstructed {@link QueueGroup} instances by name, repopulating
     * both {@link #cache} and each group's discovered members. The {@link #NONE}
     * sentinel is never stored here (only positive matches are persisted).
     */
    protected ConcurrentHashMap<String, String> persistedMembership =
            new ConcurrentHashMap<String, String>();

    /**
     * Incremented on every invalidation (see {@link #clearCache()}). A lookup
     * only publishes its answer in the cache if this did not change while it
     * was computing it; otherwise the answer may predate a membership change
     * made at runtime and is recomputed.
     */
    private final AtomicLong version = new AtomicLong();

    /** Max recomputations of a lookup racing with membership changes. */
    private static final int MAX_RESOLVE_ATTEMPTS = 5;

    public QueueGroupManager() {
    }

    public List<QueueGroup> getGroups() {
        return groups;
    }

    public void setGroups(List<QueueGroup> groups) {
        this.groups = new CopyOnWriteArrayList<QueueGroup>(
                groups != null ? groups : new ArrayList<QueueGroup>());
        clearCache();
    }

    protected ConcurrentHashMap<String, QueueGroup> cache() {
        if (cache == null) {
            cache = new ConcurrentHashMap<String, QueueGroup>();
        }
        return cache;
    }

    public void clearCache() {
        version.incrementAndGet();
        cache().clear();
        if (persistedMembership != null) {
            persistedMembership.clear();
        }
    }

    /**
     * Publish a resolution (a group, or {@code null} for "no group") in the
     * cache. Must be called holding this manager's lock.
     */
    private void commit(String classKey, QueueGroup found) {
        cache().put(classKey, found == null ? NONE : found);
        if (found != null) {
            found.noteMember(classKey);
            persistedMembership().put(classKey, found.getName());
        }
    }

    protected ConcurrentHashMap<String, String> persistedMembership() {
        if (persistedMembership == null) {
            persistedMembership = new ConcurrentHashMap<String, String>();
        }
        return persistedMembership;
    }

    /** @return the group with the given name among {@link #groups}, or null. */
    protected QueueGroup findGroupByName(String name) {
        if (name == null || groups == null) {
            return null;
        }
        for (QueueGroup g : groups) {
            if (name.equals(g.getName())) {
                return g;
            }
        }
        return null;
    }

    /**
     * Re-bind the persisted {@code classKey -> group name} mapping to the live
     * {@link QueueGroup} instances after deserialization, rebuilding the
     * in-memory {@link #cache} and restoring each group's discovered members so
     * the round-robin rotation starts complete. Entries whose group name no
     * longer exists (group renamed/removed in the config since the checkpoint)
     * are dropped defensively.
     */
    protected void rebindPersistedMembership() {
        if (persistedMembership == null || persistedMembership.isEmpty()) {
            return;
        }
        for (Map.Entry<String, String> e : persistedMembership.entrySet()) {
            String classKey = e.getKey();
            QueueGroup g = findGroupByName(e.getValue());
            if (g != null) {
                cache().put(classKey, g);
                g.noteMember(classKey);
            } else {
                // stale entry: group no longer configured, drop it
                persistedMembership.remove(classKey);
            }
        }
    }

    private void readObject(ObjectInputStream in)
            throws IOException, ClassNotFoundException {
        in.defaultReadObject();
        cache = new ConcurrentHashMap<String, QueueGroup>();
        if (persistedMembership == null) {
            persistedMembership = new ConcurrentHashMap<String, String>();
        }
        rebindPersistedMembership();
    }

    /**
     * @return the group that the given classKey belongs to, or {@code null} if
     *         none. The classKey is registered as a concrete member of its
     *         group so it takes part in the round-robin rotation.
     */
    public QueueGroup groupFor(String classKey) {
        if (classKey == null || groups == null || groups.isEmpty()) {
            return null;
        }
        QueueGroup cached = cache().get(classKey);
        if (cached != null) {
            return cached == NONE ? null : cached;
        }
        for (int attempt = 1; ; attempt++) {
            long seen = version.get();
            QueueGroup found = null;
            for (QueueGroup g : groups) {
                if (g.matches(classKey)) {
                    found = g;
                    break;
                }
            }
            // The mutators hold this lock for the whole change, so checking
            // the version under it guarantees no change slipped in between
            // the matching above and the publication below.
            synchronized (this) {
                if (seen == version.get()) {
                    if (found == null) {
                        // a queue attached by hand (see addGroupMember) or by
                        // a DecideRule since the cache check above wins
                        QueueGroup attached = cache().get(classKey);
                        if (attached != null && attached != NONE) {
                            return attached;
                        }
                    }
                    commit(classKey, found);
                    return found;
                }
                if (attempt >= MAX_RESOLVE_ATTEMPTS) {
                    // keep racing with changes: answer, but do not cache
                    return found;
                }
            }
        }
    }

    /**
     * Resolve the group of a URI using the real {@link CrawlURI}, so that
     * {@link QueueGroup#groupMembersByDecideRule DecideRule-based} membership
     * (which needs a {@code CrawlURI}, not a bare classKey) can be evaluated.
     *
     * <p>The resolution is cached per {@code classKey} (just like
     * {@link #groupFor(String)}), so subsequent classKey-only lookups keep
     * returning the same group. This method is meant to be called once, when a
     * URI is first enqueued and its classKey is known. A positive match
     * overrides a previously-cached {@link #NONE} (e.g. if a classKey-only
     * lookup happened first and found nothing).</p>
     *
     * @return the group the URI belongs to, or {@code null} if none.
     */
    public QueueGroup groupFor(CrawlURI curi) {
        if (curi == null || groups == null || groups.isEmpty()) {
            return null;
        }
        String classKey = curi.getClassKey();
        if (classKey == null) {
            return null;
        }
        QueueGroup cached = cache().get(classKey);
        if (cached != null && cached != NONE) {
            return cached;
        }
        for (int attempt = 1; ; attempt++) {
            long seen = version.get();
            QueueGroup found = null;
            for (QueueGroup g : groups) {
                if (g.matches(curi)) {
                    found = g;
                    break;
                }
            }
            if (found == null) {
                // no URI-based match: fall back to the classKey-only
                // resolution, which also populates the cache (with the
                // group or NONE).
                return groupFor(classKey);
            }
            synchronized (this) {
                if (seen == version.get()) {
                    // override any previously-cached NONE with the
                    // URI-based match
                    commit(classKey, found);
                    return found;
                }
                if (attempt >= MAX_RESOLVE_ATTEMPTS) {
                    return found;
                }
            }
        }
    }

    // ---- runtime CRUD (scripting console) ----

    public synchronized QueueGroup addGroup(QueueGroup group) {
        if (group != null) {
            groups.add(group);
            clearCache();
        }
        return group;
    }

    public synchronized boolean removeGroup(String name) {
        boolean removed = false;
        for (QueueGroup g : new ArrayList<QueueGroup>(groups)) {
            if (g.getName() != null && g.getName().equals(name)) {
                groups.remove(g);
                removed = true;
            }
        }
        if (removed) {
            clearCache();
        }
        return removed;
    }
    
    /**
     * Add an exact-host matcher to the named group, at runtime. A matcher
     * already present in the group is not added a second time.
     *
     * @return true if the matcher was added; false if the group does not exist
     *         or the matcher was already a member of it
     */
    synchronized boolean addMemberByHost(String groupName, String member) {
        QueueGroup g = findGroupByName(groupName);
        if (g == null || g.getGroupMembersByHost().contains(member)) {
            return false;
        }
        g.getGroupMembersByHost().add(member);
        clearCache();
        return true;
    }

    /**
     * Add a regex matcher to the named group, at runtime. A matcher with the
     * same pattern string is not added a second time.
     *
     * @return true if the matcher was added; false if the group does not exist
     *         or the matcher was already a member of it
     */
    synchronized boolean addMemberByRegex(String groupName, String member) {
        QueueGroup g = findGroupByName(groupName);
        if (g == null) {
            return false;
        }
        Pattern pattern = Pattern.compile(member);
        for (Pattern existing : g.getGroupMembersByRegex()) {
            if (existing.pattern().equals(pattern.pattern())) {
                return false;
            }
        }
        g.getGroupMembersByRegex().add(pattern);
        clearCache();
        return true;
    }

    /**
     * Add a SURT matcher to the named group, at runtime. The value uses SURT
     * syntax, like the SURT exclusions: {@code (org,europe,france,} selects
     * {@code france.europe.org} and its sub-domains, {@code
     * http://(org,europe,france,)} only that exact host. Both plain-host
     * classKeys ({@code france.europe.org#443}) and SURT classKeys ({@code
     * org,europe,france,#8080}) are matched. A matcher already present in the
     * group is not added a second time.
     *
     * @return true if the matcher was added; false if the group does not
     *         exist, the value is null or empty once the scheme and the
     *         parentheses are removed, or the matcher was already a member
     */
    synchronized boolean addMemberBySurt(String groupName, String member) {
        QueueGroup g = findGroupByName(groupName);
        if (g == null || QueueGroup.normalizeSurt(member) == null
                || g.getGroupMembersBySurt().contains(member)) {
            return false;
        }
        g.getGroupMembersBySurt().add(member);
        clearCache();
        return true;
    }

    /**
     * Attach an existing, still ungrouped queue to the named group, at
     * runtime, by name. The queue name is the classKey as produced by the
     * job's queue assignment policy (e.g. {@code www.x.fr#443}); it is taken
     * as is, with no prefix matching. The queue must already be known to this
     * manager as belonging to no group (it was resolved at least once and
     * found in none). It joins the rotation of the group at once.
     *
     * <p>The attachment lives in the resolution cache and in the persisted
     * membership: like any other resolution, it is forgotten when the groups
     * or matchers are changed with a method that clears the cache.</p>
     *
     * @return true if the queue was attached; false if the group does not
     *         exist, the queue name is null/empty, the queue is unknown, the
     *         queue already belongs to a group (this one or another), or the
     *         group excludes this queue
     */
    public synchronized boolean addGroupMember(String groupName,
            String queueName) {
        QueueGroup g = findGroupByName(groupName);
        if (g == null || queueName == null || queueName.isEmpty()) {
            return false;
        }
        if (cache().get(queueName) != NONE) {
            // unknown to the manager, or already attached to a group
            return false;
        }
        if (persistedMembership().containsKey(queueName)) {
            return false;
        }
        for (QueueGroup other : groups) {
            if (other.memberKeys().contains(queueName)) {
                return false;
            }
        }
        if (g.isExcluded(queueName)) {
            return false;
        }
        commit(queueName, g);
        return true;
    }

    // ---- runtime exclusion of a single queue by name (scripting console) ----

    /**
     * Exclude one queue from the named group, at runtime, by name. The
     * classKey is given in the form produced by the job's queue assignment
     * policy (e.g. {@code www.x.fr#443} for a host policy, or
     * {@code fr,x,www,} for the SURT policy). Its {@code #port} and
     * {@code +subqueue} suffix are ignored: {@code www.x.fr#443},
     * {@code www.x.fr#8080} and {@code www.x.fr} all exclude every queue of
     * that host ({@code www.x.fr}, {@code www.x.fr#443},
     * {@code www.x.fr#8080}, {@code www.x.fr+2}...) and of its sub-domains
     * ({@code api.www.x.fr#443}...).
     * The queue must currently be a member of the group. It leaves the
     * rotation at once and is resolved again: it may fall into a later group,
     * or none. It stays out of this group, whatever the matchers and the
     * DecideRule say, until {@link #removeExclusionByName} lifts the
     * exclusion. The queue is still crawled.
     *
     * @return true if the exclusion was added; false if the group does not
     *         exist, the classKey is null/empty, no queue of that name is a
     *         member of the group, or the name is already excluded
     */
    public synchronized boolean excludeGroupMemberByName(String groupName,
            String classKey) {
        QueueGroup g = findGroupByName(groupName);
        String base = QueueGroup.nameBase(classKey);
        if (g == null || base == null || g.getExcludeByName().contains(base)) {
            return false;
        }
        boolean member = g.matches(classKey);
        for (String key : g.memberKeys()) {
            member |= QueueGroup.coversName(base, key);
        }
        for (Map.Entry<String, QueueGroup> e : cache().entrySet()) {
            member |= e.getValue() == g
                    && QueueGroup.coversName(base, e.getKey());
        }
        if (!member) {
            return false;
        }
        g.getExcludeByName().add(base);
        g.getSuspendedMembers().addAll(afterExclusionAdded(g));
        return true;
    }

    /**
     * Lift an exclusion made with {@link #excludeGroupMemberByName}. As for
     * the exclusion, the {@code #port} / {@code +subqueue} suffix of the
     * classKey is ignored. The queues it was hiding are resolved again and
     * rejoin the group. A queue that the group had attached by a DecideRule
     * (which cannot be evaluated from a classKey alone) rejoins at once too,
     * unless another exclusion of the group still excludes it or an earlier
     * group selects it by classKey.
     *
     * @return true if the name was excluded and the exclusion was lifted
     */
    public synchronized boolean removeExclusionByName(String groupName,
            String classKey) {
        QueueGroup g = findGroupByName(groupName);
        String base = QueueGroup.nameBase(classKey);
        if (g == null || base == null || !g.getExcludeByName().remove(base)) {
            return false;
        }
        evict(key -> QueueGroup.coversName(base, key));
        java.util.Set<String> suspended = g.getSuspendedMembers();
        for (String key : new ArrayList<String>(suspended)) {
            if (!QueueGroup.coversName(base, key)) {
                continue;
            }
            if (g.isExcluded(key)) {
                // another exclusion still hides it: it stays out of the group
                continue;
            }
            suspended.remove(key);
            if (g.getGroupMembersByDecideRule() == null
                    || cache().containsKey(key)) {
                // resolved by its classKey alone (or already resolved)
                continue;
            }
            QueueGroup target = null;
            for (QueueGroup other : groups) {
                if (other == g) {
                    target = g;
                    break;
                }
                if (other.matches(key)) {
                    break;
                }
            }
            if (target != null) {
                commit(key, target);
            }
        }
        return true;
    }

    // ---- runtime exclusions (scripting console) ----

    /**
     * Exclude a host from the named group, at runtime. Same matching as the
     * host members: {@code www.x.fr} excludes the queue {@code www.x.fr} and
     * its {@code #443}/{@code #80}... and {@code +subqueue} variants, but
     * not {@code sub.www.x.fr}. An excluded queue leaves the group at once,
     * whatever the member matchers (or the DecideRule) say.
     *
     * @return true if the exclusion was added; false if the group does not
     *         exist, the value is null/empty or the exclusion already exists
     */
    synchronized boolean addExclusionByHost(String groupName, String value) {
        QueueGroup g = findGroupByName(groupName);
        if (g == null || value == null || value.isEmpty()
                || g.getExcludeGroupMembersByHost().contains(value)) {
            return false;
        }
        g.getExcludeGroupMembersByHost().add(value);
        afterExclusionAdded(g);
        return true;
    }

    /**
     * Exclude from the named group every queue whose host part fully matches
     * the regex, at runtime.
     *
     * @return true if the exclusion was added; false if the group does not
     *         exist, the value is null/empty or the same pattern already exists
     */
    synchronized boolean addExclusionByRegex(String groupName, String value) {
        QueueGroup g = findGroupByName(groupName);
        if (g == null || value == null || value.isEmpty()) {
            return false;
        }
        for (Pattern existing : g.getExcludeGroupMembersByRegex()) {
            if (existing.pattern().equals(value)) {
                return false;
            }
        }
        g.getExcludeGroupMembersByRegex().add(Pattern.compile(value));
        afterExclusionAdded(g);
        return true;
    }

    /**
     * Exclude from the named group the queues selected by a SURT, at runtime.
     * The value uses SURT syntax: {@code (org,europe,france,} excludes
     * {@code france.europe.org} and its sub-domains, {@code
     * http://(org,europe,france,)} (closing parenthesis) only that exact host.
     * The scheme is ignored; port and sub-queue variants of a host are
     * covered.
     *
     * @return true if the exclusion was added; false if the group does not
     *         exist, the value is null or empty once the scheme and the
     *         parentheses are removed, or the exclusion already exists
     */
    synchronized boolean addExclusionBySurt(String groupName, String value) {
        QueueGroup g = findGroupByName(groupName);
        if (g == null || QueueGroup.normalizeSurt(value) == null
                || g.getExcludeGroupMembersBySurt().contains(value)) {
            return false;
        }
        g.getExcludeGroupMembersBySurt().add(value);
        afterExclusionAdded(g);
        return true;
    }

    /**
     * Lift a host exclusion (exact text, as given to
     * {@link #addExclusionByHost}). Queues it was hiding are resolved again
     * and may rejoin the group.
     *
     * @return true if the exclusion was present and removed
     */
    synchronized boolean removeExclusionByHost(String groupName, String value) {
        QueueGroup g = findGroupByName(groupName);
        if (g == null || value == null || !g.getExcludeGroupMembersByHost().remove(value)) {
            return false;
        }
        evict(key -> g.matchesHost(value, key));
        return true;
    }

    /**
     * Lift a regex exclusion (identified by its pattern string).
     *
     * @return true if the exclusion was present and removed
     */
    synchronized boolean removeExclusionByRegex(String groupName, String value) {
        QueueGroup g = findGroupByName(groupName);
        if (g == null || value == null) {
            return false;
        }
        List<Pattern> lifted = new ArrayList<Pattern>();
        for (Pattern p : g.getExcludeGroupMembersByRegex()) {
            if (value.equals(p.pattern())) {
                lifted.add(p);
            }
        }
        if (lifted.isEmpty()) {
            return false;
        }
        g.getExcludeGroupMembersByRegex().removeAll(lifted);
        evict(key -> {
            for (Pattern p : lifted) {
                if (g.matchesRegex(p, key)) {
                    return true;
                }
            }
            return false;
        });
        return true;
    }

    /**
     * Lift a SURT exclusion (exact text, as given to
     * {@link #addExclusionBySurt}).
     *
     * @return true if the exclusion was present and removed
     */
    synchronized boolean removeExclusionBySurt(String groupName, String value) {
        QueueGroup g = findGroupByName(groupName);
        if (g == null || value == null || !g.getExcludeGroupMembersBySurt().remove(value)) {
            return false;
        }
        evict(key -> g.matchesSurt(value, key));
        return true;
    }

    /**
     * After an exclusion was added: the queues of this group that are now
     * excluded leave its rotation and are resolved again (they may fall into a
     * later group, or none). Only those queues are touched: unlike
     * {@link #clearCache()}, other queues, including those attached to a
     * group by a DecideRule, keep their group.
     *
     * @return the keys of the queues that left the group
     */
    protected List<String> afterExclusionAdded(QueueGroup group) {
        List<String> excluded = new ArrayList<String>();
        for (String key : group.memberKeys()) {
            if (group.isExcluded(key)) {
                excluded.add(key);
            }
        }
        for (Map.Entry<String, QueueGroup> e : cache().entrySet()) {
            if (e.getValue() == group && group.isExcluded(e.getKey())
                    && !excluded.contains(e.getKey())) {
                excluded.add(e.getKey());
            }
        }
        java.util.Set<String> set = new java.util.HashSet<String>(excluded);
        evict(set::contains);
        return excluded;
    }

    /**
     * Forget the resolution of every cached classKey satisfying the
     * predicate (cache, persisted membership and the rotation of the group it
     * was attached to), so that it is resolved again on next lookup. Bumps the
     * version so that lookups racing with this change recompute.
     */
    private void evict(java.util.function.Predicate<String> selector) {
        version.incrementAndGet();
        java.util.Set<String> keys = new java.util.HashSet<String>(cache().keySet());
        for (QueueGroup g : groups) {
            keys.addAll(g.memberKeys());
        }
        for (String key : keys) {
            if (!selector.test(key)) {
                continue;
            }
            QueueGroup previous = cache().remove(key);
            persistedMembership().remove(key);
            if (previous != null && previous != NONE) {
                previous.forgetMember(key);
            }
            for (QueueGroup g : groups) {
                g.forgetMember(key);
            }
        }
    }
}
