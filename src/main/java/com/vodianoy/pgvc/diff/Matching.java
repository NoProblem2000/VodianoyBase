package com.vodianoy.pgvc.diff;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.function.Function;

/**
 * Pairs objects of the old and the new snapshot. When identities are comparable (both snapshots come from the same
 * database) objects are first paired by identity (oid / attnum) - that is how a RENAME is recognised - and the
 * remaining ones by name.
 */
final class Matching<T> {

    record Pair<T>(T from, T to) {
    }

    final List<Pair<T>> matched = new ArrayList<>();
    final List<T> removed = new ArrayList<>();
    final List<T> added = new ArrayList<>();

    static <T> Matching<T> of(Collection<T> fromObjects, Collection<T> toObjects, Function<T, Long> identity,
                              Function<T, String> name, boolean useIdentity) {
        return of(fromObjects, toObjects, identity, name, useIdentity, null, null);
    }

    /**
     * Same pairing, plus one fallback for comparisons where identities cannot be used (different databases or a
     * snapshot recorded in another environment): a table, view or sequence moved to another schema keeps its
     * unqualified name. Remaining objects are paired by that name when it is unambiguous on both sides and
     * {@code compatible} accepts the pair, so the diff emits {@code ALTER ... SET SCHEMA} instead of DROP + CREATE.
     *
     * @param plainName unqualified object name, or null to disable the fallback
     * @param compatible extra check for a candidate pair, or null to accept every unique pair
     */
    static <T> Matching<T> of(Collection<T> fromObjects, Collection<T> toObjects, Function<T, Long> identity,
                              Function<T, String> name, boolean useIdentity,
                              Function<T, String> plainName, BiPredicate<T, T> compatible) {
        Matching<T> m = new Matching<>();
        Set<T> usedTo = Collections.newSetFromMap(new IdentityHashMap<>());
        Map<T, T> pairs = new IdentityHashMap<>();

        if (useIdentity) {
            Map<Long, T> toById = new HashMap<>();
            for (T t : toObjects) {
                long id = identity.apply(t);
                if (id > 0) {
                    toById.put(id, t);
                }
            }
            for (T f : fromObjects) {
                long id = identity.apply(f);
                T t = id > 0 ? toById.get(id) : null;
                if (t != null && usedTo.add(t)) {
                    pairs.put(f, t);
                }
            }
        }
        Map<String, T> toByName = new HashMap<>();
        for (T t : toObjects) {
            if (!usedTo.contains(t)) {
                toByName.put(name.apply(t), t);
            }
        }
        for (T f : fromObjects) {
            if (pairs.containsKey(f)) {
                continue;
            }
            T t = toByName.get(name.apply(f));
            if (t != null && usedTo.add(t)) {
                pairs.put(f, t);
            }
        }
        if (!useIdentity && plainName != null) {
            pairMovedByName(fromObjects, toObjects, pairs, usedTo, plainName, compatible);
        }
        for (T f : fromObjects) {
            T t = pairs.get(f);
            if (t == null) {
                m.removed.add(f);
            } else {
                m.matched.add(new Pair<>(f, t));
            }
        }
        for (T t : toObjects) {
            if (!usedTo.contains(t)) {
                m.added.add(t);
            }
        }
        return m;
    }

    /** Pairs leftovers that share an unqualified name when there is exactly one candidate on each side. */
    private static <T> void pairMovedByName(Collection<T> fromObjects, Collection<T> toObjects,
                                            Map<T, T> pairs, Set<T> usedTo, Function<T, String> plainName,
                                            BiPredicate<T, T> compatible) {
        Map<String, List<T>> fromLeft = new HashMap<>();
        for (T f : fromObjects) {
            if (!pairs.containsKey(f)) {
                fromLeft.computeIfAbsent(plainName.apply(f), k -> new ArrayList<>()).add(f);
            }
        }
        Map<String, List<T>> toLeft = new HashMap<>();
        for (T t : toObjects) {
            if (!usedTo.contains(t)) {
                toLeft.computeIfAbsent(plainName.apply(t), k -> new ArrayList<>()).add(t);
            }
        }
        for (Map.Entry<String, List<T>> e : fromLeft.entrySet()) {
            List<T> from = e.getValue();
            List<T> to = toLeft.get(e.getKey());
            if (from.size() != 1 || to == null || to.size() != 1) {
                continue;
            }
            T f = from.get(0);
            T t = to.get(0);
            if ((compatible == null || compatible.test(f, t)) && usedTo.add(t)) {
                pairs.put(f, t);
            }
        }
    }
}
