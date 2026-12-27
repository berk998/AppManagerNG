// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.muntashirakon.AppManager.details.components;

import android.content.pm.ActivityInfo;
import android.content.pm.ComponentInfo;
import android.content.pm.ProviderInfo;
import android.content.pm.ServiceInfo;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import io.github.muntashirakon.AppManager.details.AppDetailsFragment;
import io.github.muntashirakon.AppManager.details.AppDetailsViewModel;
import io.github.muntashirakon.AppManager.details.struct.AppDetailsComponentItem;
import io.github.muntashirakon.AppManager.details.struct.AppDetailsItem;

/**
 * Turns the components of one app into a flat, drawable tree rooted at a single component. Edges are taken from the
 * data the component tabs already have: the process a component runs in, the intent actions and categories it declares,
 * the authorities/hosts and schemes its manifest data uses, and the permissions guarding its entry points. Nothing
 * here starts or changes a component; the tree is only an explanation of what would be affected when the root
 * component is frozen or blocked.
 */
public final class ComponentRelationGraph {
    public static final int KIND_GROUP = 0;
    public static final int KIND_ACTIVITY = 1;
    public static final int KIND_SERVICE = 2;
    public static final int KIND_RECEIVER = 3;
    public static final int KIND_PROVIDER = 4;

    /** How many components one branch may show, and how many leaves the whole tree may contain by default.
     *  "Show more" raises the budget in steps; the group's full member list is always kept in {@link Graph},
     *  so batch freeze/unfreeze covers every member the header announces even when the tree is truncated. */
    public static final int MAX_PER_GROUP = 120;
    public static final int MAX_LEAVES = 120;
    public static final int EXPAND_STEP = 120;

    public enum SortMode {
        ORDER, NAME, TYPE, LINKS, BLOCKED_FIRST
    }

    public static final class Node {
        @NonNull public final String title;
        @NonNull public final String subtitle;
        public final int depth;
        /** Index of the node this one hangs from, or -1 for the root. */
        public final int parent;
        public final int kind;
        @AppDetailsFragment.Property public final int property;
        public final boolean blocked;
        public final boolean exported;
        /** Number of relation groups this component appears in (displayed as "×N" when > 1). */
        public final int links;
        /** Non-null on a "+N · Show more" row: the group header whose budget should be raised. */
        @Nullable public final String expandTarget;
        @Nullable public final AppDetailsComponentItem item;

        Node(@NonNull String title, @NonNull String subtitle, int depth, int parent, int kind,
             @AppDetailsFragment.Property int property, boolean blocked, boolean exported, int links,
             @Nullable String expandTarget, @Nullable AppDetailsComponentItem item) {
            this.title = title;
            this.subtitle = subtitle;
            this.depth = depth;
            this.parent = parent;
            this.kind = kind;
            this.property = property;
            this.blocked = blocked;
            this.exported = exported;
            this.links = links;
            this.expandTarget = expandTarget;
            this.item = item;
        }

        public boolean isComponent() {
            return item != null;
        }
    }

    /** Built tree plus the complete member list of every relation group (independent of the display budget). */
    public static final class Graph {
        @NonNull public final List<Node> nodes;
        @NonNull public final Map<String, List<Node>> groupMembers;

        Graph(@NonNull List<Node> nodes, @NonNull Map<String, List<Node>> groupMembers) {
            this.nodes = nodes;
            this.groupMembers = groupMembers;
        }
    }

    /** Difference of the relation-group titles of two built graphs (used by "Compare relations"). */
    public static final class GroupDiff {
        @NonNull public final List<String> common;
        @NonNull public final List<String> onlyFirst;
        @NonNull public final List<String> onlySecond;

        GroupDiff(@NonNull List<String> common, @NonNull List<String> onlyFirst,
                  @NonNull List<String> onlySecond) {
            this.common = common;
            this.onlyFirst = onlyFirst;
            this.onlySecond = onlySecond;
        }
    }

    @NonNull
    public static GroupDiff groupDiff(@NonNull Graph first, @NonNull Graph second) {
        Set<String> firstGroups = first.groupMembers.keySet();
        Set<String> secondGroups = second.groupMembers.keySet();
        List<String> common = new ArrayList<>();
        List<String> onlyFirst = new ArrayList<>();
        List<String> onlySecond = new ArrayList<>();
        for (String title : firstGroups) {
            if (secondGroups.contains(title)) common.add(title);
            else onlyFirst.add(title);
        }
        for (String title : secondGroups) {
            if (!firstGroups.contains(title)) onlySecond.add(title);
        }
        return new GroupDiff(common, onlyFirst, onlySecond);
    }

    /** Filter/sort state applied on top of a built graph without re-reading the manifest. */
    public static final class ViewOptions {
        @NonNull public String query = "";
        @NonNull public Set<String> collapsedGroupTitles = Collections.emptySet();
        @NonNull public Set<String> hiddenGroupTitles = Collections.emptySet();
        public boolean onlyBlocked;
        public boolean onlyExported;
        @NonNull public Set<String> recentComponentNames = Collections.emptySet();
        @NonNull public Set<String> recentProcessNames = Collections.emptySet();
        public boolean onlyRecent;

        public boolean hasAttributeFilters() {
            return onlyBlocked || onlyExported || onlyRecent;
        }

        public boolean isRecent(@NonNull Node node) {
            return recentComponentNames.contains(node.title)
                    || (node.item != null && recentComponentNames.contains(node.item.name))
                    || (node.item != null && node.item.item.processName != null
                    && recentProcessNames.contains(node.item.item.processName));
        }
    }

    private static final class Candidate {
        @NonNull final AppDetailsComponentItem item;
        @AppDetailsFragment.Property final int property;
        final int kind;
        @NonNull final Set<String> actions;
        @NonNull final Set<String> categories;
        @NonNull final Set<String> hosts;
        @NonNull final Set<String> schemes;
        @Nullable final String process;
        final boolean exported;
        @Nullable final String permission;
        /** Non-system permissions guarding this component (used for grouping). */
        @NonNull final Set<String> permissions;
        // Split once at construction: authorities() used to re-split (regex) the root's and every
        // candidate's authority string for every comparison when building the graph.
        @NonNull final Set<String> authoritySet;

        Candidate(@NonNull AppDetailsComponentItem item, @AppDetailsFragment.Property int property,
                  @NonNull Map<String, AppDetailsViewModel.ComponentIntentDetails> details) {
            this.item = item;
            this.property = property;
            this.kind = kindOf(item, property);
            AppDetailsViewModel.ComponentIntentDetails intentDetails = lookup(details, item.name);
            actions = intentDetails == null ? Collections.emptySet() : intentDetails.actions;
            categories = intentDetails == null ? Collections.emptySet() : intentDetails.categories;
            hosts = intentDetails == null ? Collections.emptySet() : intentDetails.hosts;
            schemes = intentDetails == null ? Collections.emptySet() : intentDetails.schemes;
            process = item.item.processName;
            exported = item.item.exported;
            permission = displayPermissionOf(item.item);
            permissions = appPermissionsOf(item.item);
            authoritySet = splitAuthorities(authorities());
        }

        @NonNull String authorities() {
            if (!(item.item instanceof ProviderInfo)) return "";
            String authority = ((ProviderInfo) item.item).authority;
            return authority == null ? "" : authority;
        }
    }

    private ComponentRelationGraph() {
    }

    /**
     * Builds the tree. kindLabels holds four entries, from {@link #KIND_ACTIVITY} to {@link #KIND_PROVIDER}; the
     * relation labels are passed in so this stays a plain data transformation that can be unit-tested without a theme.
     */
    @NonNull
    public static Graph build(@NonNull AppDetailsComponentItem root,
                              @AppDetailsFragment.Property int rootProperty,
                              @NonNull List<AppDetailsItem<?>> activities,
                              @NonNull List<AppDetailsItem<?>> services,
                              @NonNull List<AppDetailsItem<?>> receivers,
                              @NonNull List<AppDetailsItem<?>> providers,
                              @NonNull Map<String, AppDetailsViewModel.ComponentIntentDetails> details,
                              @NonNull String[] kindLabels,
                              @NonNull String processLabel, @NonNull String actionLabel,
                              @NonNull String categoryLabel, @NonNull String authorityLabel,
                              @NonNull String schemeLabel, @NonNull String permissionLabel,
                              @NonNull String componentsLabel, @NonNull String blockedLabel,
                              @NonNull String rootLabel, @NonNull String exportedLabel,
                              @NonNull String showMoreLabel, int leafBudget) {
        List<Node> nodes = new ArrayList<>();
        Candidate rootCandidate = new Candidate(root, rootProperty, details);
        nodes.add(new Node(simpleName(root.name), rootKindLabel(rootCandidate, kindLabels, rootLabel), 0, -1,
                rootCandidate.kind, rootProperty, root.isBlocked(), rootCandidate.exported, 0, null, root));

        List<Candidate> all = new ArrayList<>();
        addCandidates(all, activities, AppDetailsFragment.ACTIVITIES, details);
        addCandidates(all, services, AppDetailsFragment.SERVICES, details);
        addCandidates(all, receivers, AppDetailsFragment.RECEIVERS, details);
        addCandidates(all, providers, AppDetailsFragment.PROVIDERS, details);

        Map<String, List<Candidate>> byProcess = new LinkedHashMap<>();
        Map<String, List<Candidate>> byAction = new LinkedHashMap<>();
        Map<String, List<Candidate>> byCategory = new LinkedHashMap<>();
        Map<String, List<Candidate>> byAuthority = new LinkedHashMap<>();
        Map<String, List<Candidate>> byScheme = new LinkedHashMap<>();
        Map<String, List<Candidate>> byPermission = new LinkedHashMap<>();
        for (Candidate candidate : all) {
            if (candidate.item == root || candidate.item.name.equals(root.name)) continue;
            if (candidate.process != null && !candidate.process.isEmpty()
                    && candidate.process.equals(rootCandidate.process)) {
                add(byProcess, candidate.process, candidate);
            }
            for (String action : intersection(rootCandidate.actions, candidate.actions)) {
                add(byAction, action, candidate);
            }
            for (String category : intersection(rootCandidate.categories, candidate.categories)) {
                add(byCategory, category, candidate);
            }
            for (String authority : sharedAuthorities(rootCandidate, candidate)) {
                add(byAuthority, authority, candidate);
            }
            for (String scheme : intersection(rootCandidate.schemes, candidate.schemes)) {
                add(byScheme, scheme, candidate);
            }
            for (String permission : intersection(rootCandidate.permissions, candidate.permissions)) {
                add(byPermission, permission, candidate);
            }
        }

        // A component can be linked for several reasons at once; count them so a leaf can show how many
        // groups it appears in instead of looking like unrelated duplicates.
        Map<String, Integer> linkCounts = new LinkedHashMap<>();
        countLinks(linkCounts, byProcess);
        countLinks(linkCounts, byAction);
        countLinks(linkCounts, byCategory);
        countLinks(linkCounts, byAuthority);
        countLinks(linkCounts, byScheme);
        countLinks(linkCounts, byPermission);

        Map<String, List<Node>> groupMembers = new LinkedHashMap<>();
        int budget = Math.max(1, leafBudget);
        addGroup(nodes, groupMembers, processLabel, byProcess, kindLabels, componentsLabel, blockedLabel,
                exportedLabel, showMoreLabel, linkCounts, true, budget);
        addGroup(nodes, groupMembers, actionLabel, byAction, kindLabels, componentsLabel, blockedLabel,
                exportedLabel, showMoreLabel, linkCounts, false, budget);
        addGroup(nodes, groupMembers, categoryLabel, byCategory, kindLabels, componentsLabel, blockedLabel,
                exportedLabel, showMoreLabel, linkCounts, false, budget);
        addGroup(nodes, groupMembers, authorityLabel, byAuthority, kindLabels, componentsLabel, blockedLabel,
                exportedLabel, showMoreLabel, linkCounts, false, budget);
        addGroup(nodes, groupMembers, schemeLabel, byScheme, kindLabels, componentsLabel, blockedLabel,
                exportedLabel, showMoreLabel, linkCounts, false, budget);
        addGroup(nodes, groupMembers, permissionLabel, byPermission, kindLabels, componentsLabel, blockedLabel,
                exportedLabel, showMoreLabel, linkCounts, false, budget);
        return new Graph(nodes, groupMembers);
    }

    /**
     * Reorders leaves inside every group while keeping the tree's parent indexes valid. "Show more" rows stay at
     * the bottom of their group and group order (and thus the chip order) never changes.
     */
    @NonNull
    public static List<Node> sorted(@NonNull List<Node> nodes, @NonNull SortMode mode) {
        if (mode == SortMode.ORDER || nodes.size() < 3) return nodes;
        List<Node> result = new ArrayList<>(nodes.size());
        result.add(nodes.get(0));
        int i = 1;
        while (i < nodes.size()) {
            Node head = nodes.get(i);
            int headerIndex = result.size();
            result.add(head);
            int j = i + 1;
            List<Node> children = new ArrayList<>();
            while (j < nodes.size() && nodes.get(j).depth == 2 && nodes.get(j).parent == i) {
                children.add(nodes.get(j));
                j++;
            }
            List<Node> expandRows = new ArrayList<>();
            List<Node> leaves = new ArrayList<>();
            for (Node child : children) {
                if (child.expandTarget != null) expandRows.add(child);
                else leaves.add(child);
            }
            leaves.sort(leafComparator(mode));
            for (Node child : leaves) {
                result.add(new Node(child.title, child.subtitle, child.depth, headerIndex, child.kind,
                        child.property, child.blocked, child.exported, child.links, null, child.item));
            }
            for (Node child : expandRows) {
                result.add(new Node(child.title, child.subtitle, child.depth, headerIndex, child.kind,
                        child.property, child.blocked, child.exported, child.links, child.expandTarget, child.item));
            }
            i = j;
        }
        return result;
    }

    @NonNull
    private static java.util.Comparator<Node> leafComparator(@NonNull SortMode mode) {
        switch (mode) {
            case NAME:
                return (a, b) -> a.title.toLowerCase(Locale.ROOT).compareTo(b.title.toLowerCase(Locale.ROOT));
            case TYPE:
                return (a, b) -> {
                    int cmp = Integer.compare(a.kind, b.kind);
                    return cmp != 0 ? cmp : a.title.toLowerCase(Locale.ROOT)
                            .compareTo(b.title.toLowerCase(Locale.ROOT));
                };
            case LINKS:
                return (a, b) -> {
                    int cmp = Integer.compare(b.links, a.links);
                    return cmp != 0 ? cmp : a.title.toLowerCase(Locale.ROOT)
                            .compareTo(b.title.toLowerCase(Locale.ROOT));
                };
            case BLOCKED_FIRST:
                return (a, b) -> {
                    int cmp = Boolean.compare(b.blocked, a.blocked);
                    return cmp != 0 ? cmp : a.title.toLowerCase(Locale.ROOT)
                            .compareTo(b.title.toLowerCase(Locale.ROOT));
                };
            case ORDER:
            default:
                return (a, b) -> 0;
        }
    }

    /**
     * Computes the rows to actually draw from a built tree: a text filter (matching leaves keep their
     * ancestor groups, so a hit is never orphaned), attribute filters, and/or collapsed / hidden groups.
     * An active filter overrides collapsing, so matches inside a collapsed group still show.
     * Parent indexes are remapped to the returned list; the input list is not modified.
     */
    @NonNull
    public static List<Node> visibleNodes(@NonNull List<Node> nodes, @NonNull ViewOptions options) {
        if (nodes.isEmpty()) return nodes;
        String needle = options.query.trim().toLowerCase(Locale.ROOT);
        boolean searching = !needle.isEmpty();
        boolean filtering = options.hasAttributeFilters();
        Set<Integer> keep = new HashSet<>();
        keep.add(0);
        for (int i = 1; i < nodes.size(); i++) {
            Node node = nodes.get(i);
            if (isHiddenGroup(node, options.hiddenGroupTitles)
                    || isUnderHiddenGroup(nodes, i, options.hiddenGroupTitles)) continue;
            if (node.depth != 1 && isExpandRow(node)) {
                // Keep "Show more" only when no filter is narrowing the tree.
                if (!searching && !filtering && !isUnderCollapsedGroup(nodes, i, options.collapsedGroupTitles)) {
                    keep.add(i);
                }
                continue;
            }
            if (node.depth == 1 && node.kind == KIND_GROUP) {
                if (!filtering && (!searching || matchesText(node, needle))) {
                    keep.add(i);
                    if (searching) addAncestors(nodes, keep, node.parent);
                }
                continue;
            }
            if (filtering && (!node.isComponent()
                    || (options.onlyBlocked && !node.blocked)
                    || (options.onlyExported && !node.exported)
                    || (options.onlyRecent && !options.isRecent(node)))) {
                continue;
            }
            if (searching && !matchesText(node, needle)) continue;
            if (!searching && !filtering && isUnderCollapsedGroup(nodes, i, options.collapsedGroupTitles)) continue;
            keep.add(i);
            if (searching) addAncestors(nodes, keep, node.parent);
        }
        // A group header is only shown when it has visible children (or matched its own title in a text search).
        if (searching || filtering) {
            Set<Integer> withChildren = new HashSet<>();
            withChildren.add(0);
            for (int index : keep) {
                Node node = nodes.get(index);
                if (node.depth == 2) withChildren.add(node.parent);
            }
            Set<Integer> groups = new HashSet<>(keep);
            for (int index : keep) {
                Node node = nodes.get(index);
                if (node.depth == 1 && !withChildren.contains(index)) groups.remove(index);
            }
            keep = groups;
        }
        List<Node> visible = new ArrayList<>(keep.size());
        Map<Integer, Integer> remap = new LinkedHashMap<>();
        for (int i = 0; i < nodes.size(); i++) {
            if (!keep.contains(i)) continue;
            Node node = nodes.get(i);
            int newIndex = visible.size();
            remap.put(i, newIndex);
            int newParent = node.parent >= 0 && remap.containsKey(node.parent) ? remap.get(node.parent) : -1;
            visible.add(newParent == node.parent ? node
                    : new Node(node.title, node.subtitle, node.depth, newParent, node.kind,
                            node.property, node.blocked, node.exported, node.links, node.expandTarget, node.item));
        }
        return visible;
    }

    @NonNull
    public static List<Node> visibleNodes(@NonNull List<Node> nodes, @Nullable String query,
                                          @NonNull Set<String> collapsedGroupTitles) {
        return visibleNodes(nodes, query, collapsedGroupTitles, Collections.emptySet());
    }

    /** Like {@link #visibleNodes(List, String, Set)} but also hides whole relation-type groups. */
    @NonNull
    public static List<Node> visibleNodes(@NonNull List<Node> nodes, @Nullable String query,
                                          @NonNull Set<String> collapsedGroupTitles,
                                          @NonNull Set<String> hiddenGroupTitles) {
        ViewOptions options = new ViewOptions();
        options.query = query == null ? "" : query;
        options.collapsedGroupTitles = collapsedGroupTitles;
        options.hiddenGroupTitles = hiddenGroupTitles;
        return visibleNodes(nodes, options);
    }

    private static boolean matchesText(@NonNull Node node, @NonNull String needle) {
        if (node.title.toLowerCase(Locale.ROOT).contains(needle)
                || node.subtitle.toLowerCase(Locale.ROOT).contains(needle)) return true;
        return node.item != null && node.item.name.toLowerCase(Locale.ROOT).contains(needle);
    }

    private static void addAncestors(@NonNull List<Node> nodes, @NonNull Set<Integer> keep, int parent) {
        int index = parent;
        while (index > 0 && index < nodes.size()) {
            keep.add(index);
            index = nodes.get(index).parent;
        }
    }

    private static boolean isExpandRow(@NonNull Node node) {
        return node.expandTarget != null;
    }

    private static boolean isHiddenGroup(@NonNull Node node, @NonNull Set<String> hiddenGroupTitles) {
        if (node.depth != 1 || node.kind != KIND_GROUP) return false;
        // Group titles carry the shared value ("Общий процесс: com.example.app"), while chips
        // store the relation-type label ("Общий процесс"), so match the label prefix.
        for (String label : hiddenGroupTitles) {
            if (node.title.equals(label) || node.title.startsWith(label + ": ")) return true;
        }
        return false;
    }

    private static boolean isUnderHiddenGroup(@NonNull List<Node> nodes, int index,
                                              @NonNull Set<String> hiddenGroupTitles) {
        if (hiddenGroupTitles.isEmpty() || index < 1 || index >= nodes.size()) return false;
        int parent = nodes.get(index).parent;
        while (parent >= 0 && parent < nodes.size()) {
            Node ancestor = nodes.get(parent);
            if (isHiddenGroup(ancestor, hiddenGroupTitles)) return true;
            parent = ancestor.parent;
        }
        return false;
    }

    private static boolean isUnderCollapsedGroup(@NonNull List<Node> nodes, int index,
                                                 @NonNull Set<String> collapsedGroupTitles) {
        if (collapsedGroupTitles.isEmpty() || index < 1 || index >= nodes.size()) return false;
        int parent = nodes.get(index).parent;
        while (parent >= 0 && parent < nodes.size()) {
            Node ancestor = nodes.get(parent);
            if (ancestor.depth == 1 && ancestor.kind == KIND_GROUP
                    && collapsedGroupTitles.contains(ancestor.title)) {
                return true;
            }
            parent = ancestor.parent;
        }
        return false;
    }

    private static void addCandidates(@NonNull List<Candidate> out, @NonNull List<AppDetailsItem<?>> items,
                                      @AppDetailsFragment.Property int property,
                                      @NonNull Map<String, AppDetailsViewModel.ComponentIntentDetails> details) {
        for (AppDetailsItem<?> item : items) {
            if (item instanceof AppDetailsComponentItem) {
                out.add(new Candidate((AppDetailsComponentItem) item, property, details));
            }
        }
    }

    private static void add(@NonNull Map<String, List<Candidate>> target, @NonNull String key,
                            @NonNull Candidate candidate) {
        List<Candidate> list = target.get(key);
        if (list == null) {
            list = new ArrayList<>();
            target.put(key, list);
        }
        list.add(candidate);
    }

    private static void countLinks(@NonNull Map<String, Integer> counts,
                                   @NonNull Map<String, List<Candidate>> group) {
        for (List<Candidate> candidates : group.values()) {
            for (Candidate candidate : candidates) {
                Integer count = counts.get(candidate.item.name);
                counts.put(candidate.item.name, count == null ? 1 : count + 1);
            }
        }
    }

    private static void addGroup(@NonNull List<Node> nodes, @NonNull Map<String, List<Node>> groupMembers,
                                 @NonNull String label, @NonNull Map<String, List<Candidate>> group,
                                 @NonNull String[] kindLabels, @NonNull String componentsLabel,
                                 @NonNull String blockedLabel, @NonNull String exportedLabel,
                                 @NonNull String showMoreLabel, @NonNull Map<String, Integer> linkCounts,
                                 boolean isProcessGroup, int leafBudget) {
        if (group.isEmpty()) return;
        for (Map.Entry<String, List<Candidate>> entry : group.entrySet()) {
            List<Candidate> candidates = entry.getValue();
            // Reserve one slot for the group header; never emit a header with no leaves under it.
            int room = leafBudget - nodes.size() - 1;
            if (room <= 0) return;
            int shown = Math.min(candidates.size(), Math.min(MAX_PER_GROUP, room));
            int hidden = candidates.size() - shown;
            // Reserve one slot for the "Show more" row below: without it, a group that exactly
            // fills the leaf budget would drop the excess with no visible marker at all.
            if (hidden > 0 && shown == room && shown > 1) {
                shown--;
                hidden++;
            }
            int parent = nodes.size();
            String groupTitle = label + ": " + entry.getKey();
            String subtitle = candidates.size() + " " + componentsLabel
                    + (hidden > 0 ? " · +" + hidden : "");
            nodes.add(new Node(groupTitle, subtitle,
                    1, 0, KIND_GROUP, AppDetailsFragment.ACTIVITIES, false, false, 0, null, null));
            List<Node> allMembers = new ArrayList<>(candidates.size());
            for (int i = 0; i < candidates.size(); i++) {
                Candidate candidate = candidates.get(i);
                StringBuilder leafSubtitle = new StringBuilder(kindLabels[candidate.kind - KIND_ACTIVITY]);
                // In the process group the key (the process name) is already the group header and would
                // repeat identically on every leaf; keep it only where the key IS the relation
                // (shared action / category / authority / scheme / permission).
                if (!isProcessGroup) leafSubtitle.append(" \u00b7 ").append(entry.getKey());
                if (candidate.exported) leafSubtitle.append(" · ").append(exportedLabel);
                if (candidate.permission != null && !candidate.permission.isEmpty()) {
                    leafSubtitle.append(" · ").append(candidate.permission);
                }
                if (candidate.item.isBlocked()) leafSubtitle.append(" · ").append(blockedLabel);
                Integer links = linkCounts.get(candidate.item.name);
                if (links != null && links > 1) leafSubtitle.append(" · ×").append(links);
                Node leaf = new Node(simpleName(candidate.item.name), leafSubtitle.toString(),
                        2, parent, candidate.kind, candidate.property, candidate.item.isBlocked(),
                        candidate.exported, links == null ? 0 : links, null, candidate.item);
                allMembers.add(leaf);
                if (i < shown) nodes.add(leaf);
            }
            groupMembers.put(groupTitle, allMembers);
            // Make truncation visible and actionable instead of silently dropping the rest of a large group.
            if (hidden > 0 && nodes.size() < leafBudget) {
                nodes.add(new Node("+" + hidden + " · " + showMoreLabel, componentsLabel,
                        2, parent, KIND_GROUP, AppDetailsFragment.ACTIVITIES, false, false, 0,
                        groupTitle, null));
            }
        }
    }

    /** Display permission used on leaf subtitles: write permission wins for providers, matching earlier behaviour. */
    @Nullable
    private static String displayPermissionOf(@NonNull ComponentInfo info) {
        if (info instanceof ServiceInfo) return ((ServiceInfo) info).permission;
        if (info instanceof ProviderInfo) {
            ProviderInfo provider = (ProviderInfo) info;
            return provider.writePermission != null ? provider.writePermission : provider.readPermission;
        }
        if (info instanceof ActivityInfo) return ((ActivityInfo) info).permission;
        return null;
    }

    /** All non-system permissions guarding a component, used to group entry points by shared protection. */
    @NonNull
    private static Set<String> appPermissionsOf(@NonNull ComponentInfo info) {
        Set<String> result = new LinkedHashSet<>();
        if (info instanceof ActivityInfo) addAppPermission(result, ((ActivityInfo) info).permission);
        if (info instanceof ServiceInfo) addAppPermission(result, ((ServiceInfo) info).permission);
        if (info instanceof ProviderInfo) {
            ProviderInfo provider = (ProviderInfo) info;
            addAppPermission(result, provider.readPermission);
            addAppPermission(result, provider.writePermission);
        }
        return result;
    }

    private static void addAppPermission(@NonNull Set<String> out, @Nullable String permission) {
        if (permission == null || permission.isEmpty()) return;
        if (permission.startsWith("android.") || permission.startsWith("com.android.")) return;
        out.add(permission);
    }

    @NonNull
    private static Set<String> intersection(@NonNull Set<String> left, @NonNull Set<String> right) {
        if (left.isEmpty() || right.isEmpty()) return Collections.emptySet();
        Set<String> result = new LinkedHashSet<>();
        for (String value : left) {
            if (right.contains(value)) result.add(value);
        }
        return result;
    }

    @NonNull
    private static Set<String> sharedAuthorities(@NonNull Candidate root, @NonNull Candidate candidate) {
        Set<String> result = new LinkedHashSet<>();
        // ProviderInfo.authority may hold several ';'-separated authorities; both sides are pre-split
        // into sets at construction, so this is a plain set intersection over hosts/authorities.
        for (String host : candidate.hosts) {
            if (!host.isEmpty() && (root.authoritySet.contains(host) || root.hosts.contains(host))) {
                result.add(host);
            }
        }
        for (String authority : candidate.authoritySet) {
            if (root.authoritySet.contains(authority) || root.hosts.contains(authority)) {
                result.add(authority);
            }
        }
        return result;
    }

    @NonNull
    private static Set<String> splitAuthorities(@NonNull String authorities) {
        Set<String> result = new LinkedHashSet<>();
        for (String authority : authorities.split(";")) {
            String trimmed = authority.trim();
            if (!trimmed.isEmpty()) result.add(trimmed);
        }
        return result;
    }

    @Nullable
    private static AppDetailsViewModel.ComponentIntentDetails lookup(
            @NonNull Map<String, AppDetailsViewModel.ComponentIntentDetails> details, @NonNull String name) {
        AppDetailsViewModel.ComponentIntentDetails value = details.get(name);
        if (value != null) return value;
        return details.get(simpleName(name));
    }

    @NonNull
    private static String simpleName(@NonNull String name) {
        int dot = name.lastIndexOf('.');
        return dot < 0 || dot == name.length() - 1 ? name : name.substring(dot + 1);
    }

    private static int kindOf(@NonNull AppDetailsComponentItem item, int property) {
        switch (property) {
            case AppDetailsFragment.ACTIVITIES:
                return KIND_ACTIVITY;
            case AppDetailsFragment.SERVICES:
                return KIND_SERVICE;
            case AppDetailsFragment.RECEIVERS:
                return KIND_RECEIVER;
            case AppDetailsFragment.PROVIDERS:
                return KIND_PROVIDER;
            default:
                return item.item instanceof ServiceInfo ? KIND_SERVICE
                        : item.item instanceof ProviderInfo ? KIND_PROVIDER
                        : item.item instanceof ActivityInfo ? KIND_ACTIVITY : KIND_RECEIVER;
        }
    }

    @NonNull
    private static String rootKindLabel(@NonNull Candidate root, @NonNull String[] kindLabels,
                                        @NonNull String rootLabel) {
        return kindLabels[root.kind - KIND_ACTIVITY] + " · " + rootLabel;
    }
}
