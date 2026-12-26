// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.muntashirakon.AppManager.details.components;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.pm.ActivityInfo;
import android.content.pm.ComponentInfo;
import android.content.pm.ProviderInfo;
import android.content.pm.ServiceInfo;

import org.junit.Test;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.github.muntashirakon.AppManager.details.AppDetailsFragment;
import io.github.muntashirakon.AppManager.details.AppDetailsViewModel;
import io.github.muntashirakon.AppManager.details.components.ComponentRelationGraph.Node;
import io.github.muntashirakon.AppManager.details.struct.AppDetailsComponentItem;
import io.github.muntashirakon.AppManager.details.struct.AppDetailsItem;
import io.github.muntashirakon.AppManager.rules.RuleType;
import io.github.muntashirakon.AppManager.rules.struct.ComponentRule;

public class ComponentRelationGraphTest {
    private static final String[] KIND_LABELS = {"Activity", "Service", "Receiver", "Provider"};

    @Test
    public void groups_components_by_process_action_category_and_authority() {
        AppDetailsComponentItem root = component(new ActivityInfo(), "Main", "com.example:remote",
                Collections.singletonList("android.intent.action.MAIN"));
        AppDetailsComponentItem service = component(new ServiceInfo(), "SyncService", "com.example:remote",
                Collections.emptyList());
        AppDetailsComponentItem receiver = component(new ActivityInfo(), "BootReceiver", "com.example",
                Collections.singletonList("android.intent.action.MAIN"));
        ProviderInfo providerInfo = new ProviderInfo();
        providerInfo.authority = "com.example.data";
        AppDetailsComponentItem provider = component(providerInfo, "DataProvider", "com.example",
                Collections.emptyList());
        AppDetailsComponentItem unrelated = component(new ServiceInfo(), "UnrelatedService", "com.example:other",
                Collections.emptyList());

        Map<String, AppDetailsViewModel.ComponentIntentDetails> details = new HashMap<>();
        putDetails(details, root, Collections.singletonList("com.example.data"));
        putDetails(details, service, Collections.emptyList());
        putDetails(details, receiver, Collections.emptyList());
        putDetails(details, provider, Collections.emptyList());
        putDetails(details, unrelated, Collections.emptyList());

        List<Node> nodes = ComponentRelationGraph.build(root, AppDetailsFragment.ACTIVITIES,
                Collections.singletonList(root), Collections.singletonList(service),
                Collections.singletonList(receiver), Collections.singletonList(provider),
                details, KIND_LABELS, "Same process", "Shared action", "Shared category", "Shared authority", "Shared scheme",
                "Shared permission", "components", "blocked", "root", "exported", "Show more", 120).nodes;

        assertTrue(nodes.size() > 4);
        assertEquals("Main", nodes.get(0).title);
        assertEquals(-1, nodes.get(0).parent);
        assertEquals(ComponentRelationGraph.KIND_ACTIVITY, nodes.get(0).kind);

        assertHasLeaf(nodes, "SyncService", 2, ComponentRelationGraph.KIND_SERVICE,
                AppDetailsFragment.SERVICES);
        assertHasLeaf(nodes, "BootReceiver", 2, ComponentRelationGraph.KIND_RECEIVER,
                AppDetailsFragment.RECEIVERS);
        assertHasLeaf(nodes, "DataProvider", 2, ComponentRelationGraph.KIND_PROVIDER,
                AppDetailsFragment.PROVIDERS);
        assertFalse(hasLeaf(nodes, "UnrelatedService"));
    }

    @Test
    public void root_is_not_listed_as_its_own_relation() {
        AppDetailsComponentItem root = component(new ActivityInfo(), "Main", "com.example",
                Collections.singletonList("android.intent.action.VIEW"));
        List<Node> nodes = ComponentRelationGraph.build(root, AppDetailsFragment.ACTIVITIES,
                Collections.singletonList(root), Collections.emptyList(), Collections.emptyList(),
                Collections.emptyList(), detailsOf(root), KIND_LABELS,
                "Same process", "Shared action", "Shared category", "Shared authority", "Shared scheme", "Shared permission", "components", "blocked", "root", "exported", "Show more", 120).nodes;
        assertEquals(1, nodes.size());
    }

    @Test
    public void blocked_leaf_is_marked() {
        AppDetailsComponentItem root = component(new ActivityInfo(), "Main", "com.example",
                Collections.emptyList());
        AppDetailsComponentItem service = component(new ServiceInfo(), "SyncService", "com.example",
                Collections.emptyList());
        service.setRule(new ComponentRule("com.example", "SyncService", RuleType.SERVICE,
                ComponentRule.COMPONENT_BLOCKED_IFW));
        List<Node> nodes = ComponentRelationGraph.build(root, AppDetailsFragment.ACTIVITIES,
                Collections.singletonList(root), Collections.singletonList(service),
                Collections.emptyList(), Collections.emptyList(), detailsOf(root, service), KIND_LABELS,
                "Same process", "Shared action", "Shared category", "Shared authority", "Shared scheme", "Shared permission", "components", "blocked", "root", "exported", "Show more", 120).nodes;
        Node leaf = findLeaf(nodes, "SyncService");
        assertTrue(leaf.blocked);
        assertTrue(leaf.subtitle.contains("blocked"));
    }

    @Test
    public void large_group_is_truncated_visibly() {
        AppDetailsComponentItem root = component(new ActivityInfo(), "Main", "com.example",
                Collections.emptyList());
        List<AppDetailsItem<?>> services = new java.util.ArrayList<>();
        services.add(root);
        // 130 services in the root's process: past the total leaf budget (120), so the excess must
        // be reported as a "+N" node, not silently dropped (batch freeze covers all shown members).
        for (int i = 0; i < 130; i++) {
            services.add(component(new ServiceInfo(), "Svc" + i, "com.example", Collections.emptyList()));
        }
        List<Node> nodes = ComponentRelationGraph.build(root, AppDetailsFragment.ACTIVITIES,
                Collections.singletonList(root), services, Collections.emptyList(),
                Collections.emptyList(), detailsOf(root), KIND_LABELS,
                "Same process", "Shared action", "Shared category", "Shared authority", "Shared scheme",
                "Shared permission", "components", "blocked", "root", "exported", "Show more", 120).nodes;
        boolean hasMoreNode = false;
        boolean headerReportsHidden = false;
        for (Node node : nodes) {
            if (node.title.startsWith("+") && !node.isComponent()) hasMoreNode = true;
            if (node.title.startsWith("Same process") && node.subtitle.contains("+")) {
                headerReportsHidden = true;
            }
        }
        assertTrue(hasMoreNode);
        assertTrue(headerReportsHidden);
    }

    @Test
    public void exported_and_multi_authority_leaves_are_described() {
        AppDetailsComponentItem root = component(new ActivityInfo(), "Main", "com.example",
                Collections.emptyList());
        ServiceInfo serviceInfo = new ServiceInfo();
        AppDetailsComponentItem service = component(serviceInfo, "SyncService", "com.example",
                Collections.emptyList());
        serviceInfo.exported = true;
        serviceInfo.permission = "com.example.permission.BIND";
        ProviderInfo providerInfo = new ProviderInfo();
        // Two authorities in one ProviderInfo.authority string; the root declares the second as a host.
        providerInfo.authority = "com.example.other;com.example.data";
        AppDetailsComponentItem provider = component(providerInfo, "DataProvider", "com.example.other",
                Collections.emptyList());

        Map<String, AppDetailsViewModel.ComponentIntentDetails> details = new HashMap<>();
        putDetails(details, root, Collections.singletonList("com.example.data"));
        putDetails(details, service, Collections.emptyList());
        putDetails(details, provider, Collections.emptyList());

        List<Node> nodes = ComponentRelationGraph.build(root, AppDetailsFragment.ACTIVITIES,
                Collections.singletonList(root), Collections.singletonList(service),
                Collections.emptyList(), Collections.singletonList(provider),
                details, KIND_LABELS, "Same process", "Shared action", "Shared category", "Shared authority", "Shared scheme",
                "Shared permission", "components", "blocked", "root", "exported", "Show more", 120).nodes;
        Node leaf = findLeaf(nodes, "SyncService");
        assertTrue(leaf.subtitle.contains("exported"));
        assertTrue(leaf.subtitle.contains("com.example.permission.BIND"));
        assertTrue(hasLeaf(nodes, "DataProvider"));
    }

    @Test
    public void filter_keeps_match_and_ancestors_only() {
        AppDetailsComponentItem root = component(new ActivityInfo(), "Main", "com.example:remote",
                Collections.emptyList());
        AppDetailsComponentItem service = component(new ServiceInfo(), "SyncService", "com.example:remote",
                Collections.emptyList());
        AppDetailsComponentItem other = component(new ServiceInfo(), "OtherService", "com.example:remote",
                Collections.emptyList());
        List<Node> nodes = ComponentRelationGraph.build(root, AppDetailsFragment.ACTIVITIES,
                Collections.singletonList(root), listOf(service, other),
                Collections.emptyList(), Collections.emptyList(), detailsOf(root, service, other), KIND_LABELS,
                "Same process", "Shared action", "Shared category", "Shared authority", "Shared scheme",
                "Shared permission", "components", "blocked", "root", "exported", "Show more", 120).nodes;

        List<Node> visible = ComponentRelationGraph.visibleNodes(nodes, "syncservice",
                Collections.emptySet());
        assertEquals("Main", visible.get(0).title);
        assertTrue(hasLeaf(visible, "SyncService"));
        assertFalse(hasLeaf(visible, "OtherService"));
        // The matching leaf keeps a valid parent pointing at its (remapped) group header.
        Node leaf = findLeaf(visible, "SyncService");
        assertTrue(leaf.parent > 0 && leaf.parent < visible.size());
        assertEquals(1, visible.get(leaf.parent).depth);
        // No match at all leaves just the root.
        assertEquals(1, ComponentRelationGraph.visibleNodes(nodes, "no-such-thing",
                Collections.emptySet()).size());
    }

    @Test
    public void collapsed_group_hides_children_but_filter_overrides() {
        AppDetailsComponentItem root = component(new ActivityInfo(), "Main", "com.example:remote",
                Collections.emptyList());
        AppDetailsComponentItem service = component(new ServiceInfo(), "SyncService", "com.example:remote",
                Collections.emptyList());
        List<Node> nodes = ComponentRelationGraph.build(root, AppDetailsFragment.ACTIVITIES,
                Collections.singletonList(root), Collections.singletonList(service),
                Collections.emptyList(), Collections.emptyList(), detailsOf(root, service), KIND_LABELS,
                "Same process", "Shared action", "Shared category", "Shared authority", "Shared scheme",
                "Shared permission", "components", "blocked", "root", "exported", "Show more", 120).nodes;
        String groupTitle = null;
        for (Node node : nodes) {
            if (node.depth == 1 && node.kind == ComponentRelationGraph.KIND_GROUP) groupTitle = node.title;
        }
        assertTrue(groupTitle != null);

        List<Node> collapsed = ComponentRelationGraph.visibleNodes(nodes, "",
                Collections.singleton(groupTitle));
        assertFalse(hasLeaf(collapsed, "SyncService"));
        assertTrue(hasGroup(collapsed, groupTitle));

        List<Node> filtered = ComponentRelationGraph.visibleNodes(nodes, "SyncService",
                Collections.singleton(groupTitle));
        assertTrue(hasLeaf(filtered, "SyncService"));
    }

    @Test
    public void hidden_relation_group_stays_hidden_even_with_a_filter() {
        AppDetailsComponentItem root = component(new ActivityInfo(), "Main", "com.example:remote",
                Collections.emptyList());
        AppDetailsComponentItem service = component(new ServiceInfo(), "SyncService", "com.example:remote",
                Collections.emptyList());
        List<Node> nodes = ComponentRelationGraph.build(root, AppDetailsFragment.ACTIVITIES,
                Collections.singletonList(root), Collections.singletonList(service),
                Collections.emptyList(), Collections.emptyList(), detailsOf(root, service), KIND_LABELS,
                "Same process", "Shared action", "Shared category", "Shared authority", "Shared scheme",
                "Shared permission", "components", "blocked", "root", "exported", "Show more", 120).nodes;
        String groupTitle = null;
        for (Node node : nodes) {
            if (node.depth == 1 && node.kind == ComponentRelationGraph.KIND_GROUP) groupTitle = node.title;
        }
        assertTrue(groupTitle != null);
        Set<String> hidden = Collections.singleton(groupTitle);
        assertFalse(hasGroup(ComponentRelationGraph.visibleNodes(nodes, "", Collections.emptySet(), hidden),
                groupTitle));
        assertFalse(hasLeaf(ComponentRelationGraph.visibleNodes(nodes, "SyncService",
                Collections.emptySet(), hidden), "SyncService"));
    }

    @Test
    public void groups_components_by_shared_app_permission_and_ignores_system_permissions() {
        AppDetailsComponentItem root = component(new ActivityInfo(), "Main", "com.example",
                Collections.emptyList());
        ((ActivityInfo) root.item).permission = "com.example.permission.INTERNAL";
        ServiceInfo serviceInfo = new ServiceInfo();
        AppDetailsComponentItem service = component(serviceInfo, "SyncService", "com.example",
                Collections.emptyList());
        serviceInfo.permission = "com.example.permission.INTERNAL";
        ProviderInfo providerInfo = new ProviderInfo();
        AppDetailsComponentItem provider = component(providerInfo, "DataProvider", "com.example",
                Collections.emptyList());
        providerInfo.readPermission = "com.example.permission.INTERNAL";
        ServiceInfo systemInfo = new ServiceInfo();
        AppDetailsComponentItem system = component(systemInfo, "JobService", "com.example",
                Collections.emptyList());
        systemInfo.permission = "android.permission.BIND_JOB_SERVICE";

        ComponentRelationGraph.Graph graph = ComponentRelationGraph.build(root, AppDetailsFragment.ACTIVITIES,
                Collections.singletonList(root), listOf(service, system), Collections.emptyList(),
                Collections.singletonList(provider), detailsOf(root, service, system, provider), KIND_LABELS,
                "Same process", "Shared action", "Shared category", "Shared authority", "Shared scheme",
                "Shared permission", "components", "blocked", "root", "exported", "Show more", 120);
        boolean foundPermissionGroup = false;
        for (Node node : graph.nodes) {
            if (node.title.equals("Shared permission: com.example.permission.INTERNAL")) {
                foundPermissionGroup = true;
            }
        }
        assertTrue(foundPermissionGroup);
        List<Node> members = graph.groupMembers.get("Shared permission: com.example.permission.INTERNAL");
        assertEquals(2, members.size());
        assertFalse(graph.groupMembers.containsKey("Shared permission: android.permission.BIND_JOB_SERVICE"));
        for (Node member : members) assertFalse("JobService".equals(member.title));
        assertTrue(hasLeaf(graph.nodes, "JobService")); // still grouped by the shared process
        assertTrue(hasLeaf(graph.nodes, "SyncService"));
        assertTrue(hasLeaf(graph.nodes, "DataProvider"));
    }

    @Test
    public void full_group_members_survive_truncation_and_show_more_raises_budget() {
        AppDetailsComponentItem root = component(new ActivityInfo(), "Main", "com.example",
                Collections.emptyList());
        List<AppDetailsItem<?>> services = new java.util.ArrayList<>();
        services.add(root);
        for (int i = 0; i < 130; i++) {
            services.add(component(new ServiceInfo(), "Svc" + i, "com.example", Collections.emptyList()));
        }
        Map<String, AppDetailsViewModel.ComponentIntentDetails> details = detailsOf(root);
        String[] labels = {"Same process", "Shared action", "Shared category", "Shared authority",
                "Shared scheme", "Shared permission", "components", "blocked", "root", "exported", "Show more"};
        ComponentRelationGraph.Graph small = ComponentRelationGraph.build(root, AppDetailsFragment.ACTIVITIES,
                Collections.singletonList(root), services, Collections.emptyList(), Collections.emptyList(),
                details, KIND_LABELS, labels[0], labels[1], labels[2], labels[3], labels[4], labels[5],
                labels[6], labels[7], labels[8], labels[9], labels[10], 120);
        String groupTitle = "Same process: com.example";
        assertEquals(130, small.groupMembers.get(groupTitle).size());
        Node more = null;
        for (Node node : small.nodes) {
            if (node.expandTarget != null) more = node;
        }
        assertTrue(more != null);
        assertEquals(groupTitle, more.expandTarget);
        assertTrue(more.title.contains("Show more"));
        assertTrue(small.nodes.size() < small.groupMembers.get(groupTitle).size());

        ComponentRelationGraph.Graph expanded = ComponentRelationGraph.build(root, AppDetailsFragment.ACTIVITIES,
                Collections.singletonList(root), services, Collections.emptyList(), Collections.emptyList(),
                details, KIND_LABELS, labels[0], labels[1], labels[2], labels[3], labels[4], labels[5],
                labels[6], labels[7], labels[8], labels[9], labels[10], 240);
        assertTrue(expanded.nodes.size() > small.nodes.size());
        assertEquals(130, expanded.groupMembers.get(groupTitle).size());
    }

    @Test
    public void filter_by_blocked_exported_and_qualified_name() {
        AppDetailsComponentItem root = component(new ActivityInfo(), "Main", "com.example",
                Collections.emptyList());
        AppDetailsComponentItem blocked = component(new ServiceInfo(), "BlockedSvc", "com.example",
                Collections.emptyList());
        blocked.setRule(new ComponentRule("com.example", "BlockedSvc", RuleType.SERVICE,
                ComponentRule.COMPONENT_BLOCKED_IFW));
        ServiceInfo exportedInfo = new ServiceInfo();
        exportedInfo.exported = true;
        AppDetailsComponentItem exported = component(exportedInfo, "ExportedSvc", "com.example",
                Collections.emptyList());
        List<Node> nodes = ComponentRelationGraph.build(root, AppDetailsFragment.ACTIVITIES,
                Collections.singletonList(root), listOf(blocked, exported), Collections.emptyList(),
                Collections.emptyList(), detailsOf(root, blocked, exported), KIND_LABELS,
                "Same process", "Shared action", "Shared category", "Shared authority", "Shared scheme",
                "Shared permission", "components", "blocked", "root", "exported", "Show more", 120).nodes;

        ComponentRelationGraph.ViewOptions onlyBlocked = new ComponentRelationGraph.ViewOptions();
        onlyBlocked.onlyBlocked = true;
        List<Node> blockedNodes = ComponentRelationGraph.visibleNodes(nodes, onlyBlocked);
        assertTrue(hasLeaf(blockedNodes, "BlockedSvc"));
        assertFalse(hasLeaf(blockedNodes, "ExportedSvc"));

        ComponentRelationGraph.ViewOptions onlyExported = new ComponentRelationGraph.ViewOptions();
        onlyExported.onlyExported = true;
        List<Node> exportedNodes = ComponentRelationGraph.visibleNodes(nodes, onlyExported);
        assertTrue(hasLeaf(exportedNodes, "ExportedSvc"));
        assertFalse(hasLeaf(exportedNodes, "BlockedSvc"));

        // Real component names are qualified ("com.example.RemoteSvc"), so a full-name search must reach them.
        AppDetailsComponentItem qualified = component(new ServiceInfo(), "com.example.RemoteSvc",
                "com.example", Collections.emptyList());
        List<Node> qualifiedNodes = ComponentRelationGraph.build(root, AppDetailsFragment.ACTIVITIES,
                Collections.singletonList(root), listOf(qualified), Collections.emptyList(),
                Collections.emptyList(), detailsOf(root, qualified), KIND_LABELS,
                "Same process", "Shared action", "Shared category", "Shared authority", "Shared scheme",
                "Shared permission", "components", "blocked", "root", "exported", "Show more", 120).nodes;
        ComponentRelationGraph.ViewOptions fqcn = new ComponentRelationGraph.ViewOptions();
        fqcn.query = "com.example.RemoteSvc";
        assertTrue(hasLeaf(ComponentRelationGraph.visibleNodes(qualifiedNodes, fqcn), "RemoteSvc"));
    }

    @Test
    public void sort_modes_keep_parent_indexes_valid() {
        AppDetailsComponentItem root = component(new ActivityInfo(), "Main", "com.example",
                Collections.emptyList());
        AppDetailsComponentItem zeta = component(new ServiceInfo(), "Zeta", "com.example",
                Collections.emptyList());
        AppDetailsComponentItem alpha = component(new ServiceInfo(), "Alpha", "com.example",
                Collections.emptyList());
        zeta.setRule(new ComponentRule("com.example", "Zeta", RuleType.SERVICE,
                ComponentRule.COMPONENT_BLOCKED_IFW));
        List<Node> nodes = ComponentRelationGraph.build(root, AppDetailsFragment.ACTIVITIES,
                Collections.singletonList(root), listOf(zeta, alpha), Collections.emptyList(),
                Collections.emptyList(), detailsOf(root, zeta, alpha), KIND_LABELS,
                "Same process", "Shared action", "Shared category", "Shared authority", "Shared scheme",
                "Shared permission", "components", "blocked", "root", "exported", "Show more", 120).nodes;
        for (ComponentRelationGraph.SortMode mode : ComponentRelationGraph.SortMode.values()) {
            List<Node> sorted = ComponentRelationGraph.sorted(nodes, mode);
            for (int i = 1; i < sorted.size(); i++) {
                Node node = sorted.get(i);
                assertTrue(node.parent >= 0 && node.parent < i);
                assertTrue(sorted.get(node.parent).depth == node.depth - 1);
            }
        }
        List<Node> byName = ComponentRelationGraph.sorted(nodes, ComponentRelationGraph.SortMode.NAME);
        assertEquals("Alpha", byName.get(2).title);
        assertEquals("Zeta", byName.get(3).title);
    }

    @Test
    public void group_diff_of_two_roots() {
        List<String> view = Collections.singletonList("android.intent.action.VIEW");
        AppDetailsComponentItem first = component(new ActivityInfo(), "First", "com.example", view);
        ((ActivityInfo) first.item).permission = "com.example.permission.A";
        AppDetailsComponentItem firstChild = component(new ActivityInfo(), "FirstChild", "com.example", view);
        ((ActivityInfo) firstChild.item).permission = "com.example.permission.A";
        AppDetailsComponentItem second = component(new ActivityInfo(), "Second", "com.example", view);
        ((ActivityInfo) second.item).permission = "com.example.permission.B";
        AppDetailsComponentItem secondChild = component(new ActivityInfo(), "SecondChild", "com.example", view);
        ((ActivityInfo) secondChild.item).permission = "com.example.permission.B";
        List<AppDetailsItem<?>> all = listOf(first, firstChild, second, secondChild);

        String[] labels = {"Same process", "Shared action", "Shared category", "Shared authority",
                "Shared scheme", "Shared permission", "components", "blocked", "root", "exported", "Show more"};
        ComponentRelationGraph.Graph a = ComponentRelationGraph.build(first, AppDetailsFragment.ACTIVITIES,
                all, Collections.emptyList(), Collections.emptyList(), Collections.emptyList(),
                detailsOf(first, firstChild, second, secondChild), KIND_LABELS,
                labels[0], labels[1], labels[2], labels[3], labels[4], labels[5],
                labels[6], labels[7], labels[8], labels[9], labels[10], 120);
        ComponentRelationGraph.Graph b = ComponentRelationGraph.build(second, AppDetailsFragment.ACTIVITIES,
                all, Collections.emptyList(), Collections.emptyList(), Collections.emptyList(),
                detailsOf(first, firstChild, second, secondChild), KIND_LABELS,
                labels[0], labels[1], labels[2], labels[3], labels[4], labels[5],
                labels[6], labels[7], labels[8], labels[9], labels[10], 120);

        ComponentRelationGraph.GroupDiff diff = ComponentRelationGraph.groupDiff(a, b);
        assertEquals(2, diff.common.size());
        assertTrue(diff.common.contains("Same process: com.example"));
        assertTrue(diff.common.contains("Shared action: android.intent.action.VIEW"));
        assertEquals(1, diff.onlyFirst.size());
        assertTrue(diff.onlyFirst.contains("Shared permission: com.example.permission.A"));
        assertEquals(1, diff.onlySecond.size());
        assertTrue(diff.onlySecond.contains("Shared permission: com.example.permission.B"));
    }

    private static boolean hasGroup(List<Node> nodes, String title) {
        for (Node node : nodes) {
            if (node.kind == ComponentRelationGraph.KIND_GROUP && title.equals(node.title)) return true;
        }
        return false;
    }

    @SafeVarargs
    private static List<AppDetailsItem<?>> listOf(AppDetailsItem<?>... items) {
        java.util.List<AppDetailsItem<?>> list = new java.util.ArrayList<>();
        Collections.addAll(list, items);
        return list;
    }

    @Test
    public void process_group_leaf_subtitle_omits_repeated_process_name() {
        AppDetailsComponentItem root = component(new ActivityInfo(), "Main", "com.example:remote",
                Collections.emptyList());
        AppDetailsComponentItem service = component(new ServiceInfo(), "SyncService", "com.example:remote",
                Collections.emptyList());
        List<Node> nodes = ComponentRelationGraph.build(root, AppDetailsFragment.ACTIVITIES,
                Collections.singletonList(root), Collections.singletonList(service),
                Collections.emptyList(), Collections.emptyList(), detailsOf(root, service), KIND_LABELS,
                "Same process", "Shared action", "Shared category", "Shared authority", "Shared scheme",
                "Shared permission", "components", "blocked", "root", "exported", "Show more", 120).nodes;
        Node leaf = findLeaf(nodes, "SyncService");
        // The process name is already the group header; repeating it on every leaf only drowns the
        // state words (exported/blocked) and gets ellipsized into noise.
        assertFalse(leaf.subtitle.contains("com.example:remote"));
        assertTrue(leaf.subtitle.startsWith("Service"));
    }

    @Test
    public void components_sharing_a_data_scheme_are_grouped() {
        AppDetailsComponentItem root = component(new ActivityInfo(), "Main", "com.example",
                Collections.emptyList());
        AppDetailsComponentItem receiver = component(new ActivityInfo(), "ShareReceiver", "com.example.other",
                Collections.emptyList());
        Map<String, AppDetailsViewModel.ComponentIntentDetails> details = new HashMap<>();
        putDetails(details, root, Collections.emptyList());
        putDetails(details, receiver, Collections.emptyList());
        details.get(root.name).schemes.add("content");
        details.get(receiver.name).schemes.add("content");
        List<Node> nodes = ComponentRelationGraph.build(root, AppDetailsFragment.ACTIVITIES,
                Collections.singletonList(root), Collections.emptyList(),
                Collections.singletonList(receiver), Collections.emptyList(),
                details, KIND_LABELS, "Same process", "Shared action", "Shared category", "Shared authority", "Shared scheme",
                "Shared permission", "components", "blocked", "root", "exported", "Show more", 120).nodes;
        assertTrue(hasLeaf(nodes, "ShareReceiver"));
        boolean found = false;
        for (Node node : nodes) {
            if (node.title.startsWith("Shared scheme: content")) found = true;
        }
        assertTrue(found);
    }

    private static void assertHasLeaf(List<Node> nodes, String title, int depth, int kind, int property) {
        Node leaf = findLeaf(nodes, title);
        assertEquals(title, leaf.title);
        assertEquals(depth, leaf.depth);
        assertEquals(kind, leaf.kind);
        assertEquals(property, leaf.property);
        assertTrue(leaf.parent >= 0);
    }

    private static boolean hasLeaf(List<Node> nodes, String title) {
        return findLeaf(nodes, title) != null;
    }

    private static Node findLeaf(List<Node> nodes, String title) {
        for (Node node : nodes) {
            if (node.isComponent() && title.equals(node.title)) return node;
        }
        return null;
    }

    private static AppDetailsComponentItem component(ComponentInfo info, String name, String process,
                                                     List<String> actions) {
        info.name = name;
        info.processName = process;
        info.enabled = true;
        AppDetailsComponentItem item = new AppDetailsComponentItem(info);
        item.setIntentActions(actions);
        return item;
    }

    private static Map<String, AppDetailsViewModel.ComponentIntentDetails> detailsOf(
            AppDetailsComponentItem... items) {
        Map<String, AppDetailsViewModel.ComponentIntentDetails> result = new HashMap<>();
        for (AppDetailsComponentItem item : items) putDetails(result, item, Collections.emptyList());
        return result;
    }

    private static void putDetails(Map<String, AppDetailsViewModel.ComponentIntentDetails> target,
                                   AppDetailsComponentItem item, List<String> hosts) {
        AppDetailsViewModel.ComponentIntentDetails details = new AppDetailsViewModel.ComponentIntentDetails();
        details.actions.addAll(item.getIntentActions());
        details.categories.addAll(item.getIntentCategories());
        details.hosts.addAll(hosts);
        target.put(item.name, details);
    }
}
