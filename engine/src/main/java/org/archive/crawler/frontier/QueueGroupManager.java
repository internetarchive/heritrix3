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
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
 * <p>Lookups are cached per classKey. Groups can also be adjusted at runtime
 * from the Heritrix scripting console; any mutation clears the cache. A queue
 * can be excluded at runtime only by {@link #excludeGroupMember}; the
 * other exclusion matchers are configured at initialization.</p>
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

    public synchronized void setGroups(List<QueueGroup> groups) {
        List<QueueGroup> newGroups = new CopyOnWriteArrayList<QueueGroup>(
                groups != null ? groups : new ArrayList<QueueGroup>());
        checkUniqueGroupNames(newGroups);
        this.groups = newGroups;
        clearCache();
    }

    private static void checkUniqueGroupNames(Iterable<QueueGroup> groups) {
        Set<String> names = new HashSet<String>();
        for (QueueGroup group : groups) {
            if (group == null || group.getName() == null) {
                continue;
            }
            if (!names.add(group.getName())) {
                throw new IllegalArgumentException("Duplicate QueueGroup name: "
                        + group.getName());
            }
        }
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
        if (groups != null) {
            for (QueueGroup group : groups) {
                group.forgetAllMembers();
            }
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

    /** @return the first group explicitly containing this exact classKey. */
    private QueueGroup findNamedGroup(String classKey) {
        if (classKey == null || groups == null) {
            return null;
        }
        for (QueueGroup group : groups) {
            if (group.matchesName(classKey)) {
                return group;
            }
        }
        return null;
    }

    /** @return the group {@link #groupFor(String)} resolves to, without caching. */
    private QueueGroup resolvedGroup(String classKey) {
        if (classKey == null || groups == null || groups.isEmpty()) {
            return null;
        }
        QueueGroup named = findNamedGroup(classKey);
        if (named != null) {
            return named;
        }
        QueueGroup cached = cache().get(classKey);
        if (cached != null) {
            return cached == NONE ? null : cached;
        }
        for (QueueGroup group : groups) {
            if (group.matches(classKey)) {
                return group;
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
        synchronized (this) {
            QueueGroup named = findNamedGroup(classKey);
            if (named != null) {
                commit(classKey, named);
                return named;
            }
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
        synchronized (this) {
            QueueGroup named = findNamedGroup(classKey);
            if (named != null) {
                commit(classKey, named);
                return named;
            }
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

    /**
     * Create an empty group at runtime. Queues can be attached to it later
     * with {@link #addGroupMember(String, String)}.
     *
     * <p>If this manager previously had no groups, a queue must be resolved
     * after this group is created before it can be attached by name, because
     * lookups made while there are no groups are not cached.</p>
     *
     * @return the new group, or {@code null} if the name is null, blank or
     *         already in use
     */
    public synchronized QueueGroup createQueueGroup(String name) {
        if (name == null || name.trim().isEmpty()
                || findGroupByName(name) != null) {
            return null;
        }
        QueueGroup group = new QueueGroup(name);
        groups.add(group);
        return group;
    }

    public synchronized QueueGroup addGroup(QueueGroup group) {
        if (group != null) {
            List<QueueGroup> newGroups = new ArrayList<QueueGroup>(groups);
            newGroups.add(group);
            checkUniqueGroupNames(newGroups);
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
     * manager. If a name exclusion in this group covers it, that exclusion is
     * lifted; otherwise it must not already belong to a group. It joins the
     * rotation at once.
     *
     * <p>The exact name is also stored in the group, so the attachment survives
     * cache invalidations and serialization. Runtime changes are not written
     * back to the crawler beans configuration.</p>
     *
     * @return true if the queue was attached; false if the group does not
     *         exist, the queue name is null/empty, the queue is unknown, the
     *         queue already belongs to a group (this one or another) without
     *         a covering name exclusion
     */
    public synchronized boolean addGroupMember(String groupName,
            String queueName) {
        QueueGroup g = findGroupByName(groupName);
        if (g == null || queueName == null || queueName.isEmpty()) {
            return false;
        }
        List<String> exclusionsToLift = new ArrayList<String>();
        for (String base : g.excludeByName) {
            if (QueueGroup.coversName(base, queueName)) {
                exclusionsToLift.add(base);
            }
        }
        boolean known = cache().containsKey(queueName)
                || persistedMembership().containsKey(queueName)
                || g.getSuspendedMembers().contains(queueName);
        for (QueueGroup other : groups) {
            known |= other.memberKeys().contains(queueName);
        }
        if (!known) {
            return false;
        }
        if (exclusionsToLift.isEmpty()) {
            QueueGroup cached = cache().get(queueName);
            if ((cached != null && cached != NONE)
                    || persistedMembership().containsKey(queueName)) {
                return false;
            }
            for (QueueGroup other : groups) {
                if (other.memberKeys().contains(queueName)
                        || other.getGroupMembersByName().contains(queueName)) {
                    return false;
                }
            }
        } else {
            for (String base : exclusionsToLift) {
                liftNameExclusion(g, base);
            }
        }
        g.getSuspendedMembers().remove(queueName);
        if (!g.getGroupMembersByName().contains(queueName)) {
            g.getGroupMembersByName().add(queueName);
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
     * The queue must already be known as a member of the group, either by an
     * explicit name, a current membership, or the manager cache. It leaves the
     * rotation at once and is resolved again: it may fall into a later group,
     * or none. It stays out of this group, whatever the matchers and the
     * DecideRule say, until {@link #addGroupMember} explicitly attaches a
     * queue covered by the exclusion. The queue is still crawled.
     *
     * @return true if the exclusion was added; false if the group does not
     *         exist, the classKey is null/empty, the classKey is not already
     *         known as a member of the group, or it is already covered by a
     *         name exclusion
     */
    public synchronized boolean excludeGroupMember(String groupName,
                                                   String classKey) {
        QueueGroup g = findGroupByName(groupName);
        String base = QueueGroup.nameBase(classKey);
        if (g == null || base == null) {
            return false;
        }
        for (String excluded : g.getExcludeByName()) {
            if (QueueGroup.coversName(excluded, base)) {
                return false;
            }
        }
        boolean member = false;
        for (String key : g.getGroupMembersByName()) {
            member |= resolvedGroup(key) == g
                    && QueueGroup.coversName(base, key);
        }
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
        g.excludeByName.add(base);
        g.getGroupMembersByName().removeIf(
                key -> QueueGroup.coversName(base, key));
        g.getSuspendedMembers().addAll(afterExclusionAdded(g, base));
        return true;
    }

    /** Lift a name exclusion and restore any DecideRule-attached queues. */
    private void liftNameExclusion(QueueGroup g, String base) {
        if (!g.excludeByName.remove(base)) {
            return;
        }
        evict(key -> QueueGroup.coversName(base, key));
        java.util.Set<String> suspended = g.getSuspendedMembers();
        for (String key : new ArrayList<String>(suspended)) {
            if (!QueueGroup.coversName(base, key) || g.isExcluded(key)) {
                continue;
            }
            suspended.remove(key);
            if (g.getGroupMembersByDecideRule() == null
                    || cache().containsKey(key)) {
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
    }

    // ---- runtime exclusions are only available by queue name ----

    /**
     * After a name exclusion was added, evict only members it covers. Other
     * queues, including manually attached queues excluded by configuration,
     * keep their group.
     *
     * @return the keys of the queues that left the group
     */
    protected List<String> afterExclusionAdded(QueueGroup group, String base) {
        List<String> excluded = new ArrayList<String>();
        for (String key : new ArrayList<String>(group.getGroupMembersByName())) {
            if (QueueGroup.coversName(base, key)) {
                if (!excluded.contains(key)) {
                    excluded.add(key);
                }
                group.getGroupMembersByName().remove(key);
            }
        }
        for (String key : group.memberKeys()) {
            if (QueueGroup.coversName(base, key) && !excluded.contains(key)) {
                excluded.add(key);
            }
        }
        for (Map.Entry<String, QueueGroup> e : cache().entrySet()) {
            if (e.getValue() == group && QueueGroup.coversName(base, e.getKey())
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
