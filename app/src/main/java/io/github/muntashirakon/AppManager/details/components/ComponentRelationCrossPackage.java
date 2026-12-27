// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.muntashirakon.AppManager.details.components;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.WorkerThread;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import io.github.muntashirakon.AppManager.apk.ApkUtils;
import io.github.muntashirakon.AppManager.apk.parser.ManifestComponent;
import io.github.muntashirakon.AppManager.apk.parser.ManifestIntentFilter;
import io.github.muntashirakon.AppManager.apk.parser.ManifestParser;
import io.github.muntashirakon.AppManager.compat.PackageManagerCompat;
import io.github.muntashirakon.AppManager.details.AppDetailsViewModel;

/**
 * Finds OTHER installed packages whose exported components declare an intent filter sharing an
 * action, category, authority/host or URI scheme with the selected component. This is a manifest
 * overlap, not a call graph: Android does not record explicit cross-package calls in manifests.
 */
public final class ComponentRelationCrossPackage {
    public static final int MAX_PACKAGES = 250;
    public static final int MAX_RESULTS = 25;
    /** Categories present on virtually every activity; useless for cross-package overlap. */
    private static final Set<String> GENERIC_CATEGORIES = new java.util.HashSet<>(
            java.util.Arrays.asList(android.content.Intent.CATEGORY_DEFAULT,
                    android.content.Intent.CATEGORY_LAUNCHER));

    public static final class Match {
        @NonNull public final String packageName;
        @NonNull public final String label;
        public final int components;
        @NonNull public final List<String> keys;

        Match(@NonNull String packageName, @NonNull String label, int components,
              @NonNull List<String> keys) {
            this.packageName = packageName;
            this.label = label;
            this.components = components;
            this.keys = keys;
        }
    }

    private ComponentRelationCrossPackage() {
    }

    /** Pure set comparison, unit-testable without an APK or Android runtime. */
    @NonNull
    public static Set<String> sharedKeys(@NonNull AppDetailsViewModel.ComponentIntentDetails target,
                                         @NonNull Set<String> targetAuthorities,
                                         @NonNull AppDetailsViewModel.ComponentIntentDetails other,
                                         @NonNull Set<String> otherAuthorities) {
        Set<String> keys = new LinkedHashSet<>();
        addShared(keys, target.actions, other.actions, "action: ");
        addSharedExcluding(keys, target.categories, other.categories, "category: ",
                GENERIC_CATEGORIES);
        for (String authority : otherAuthorities) {
            if (!authority.isEmpty() && (targetAuthorities.contains(authority)
                    || target.hosts.contains(authority))) {
                keys.add("authority: " + authority);
            }
        }
        for (String host : other.hosts) {
            if (!host.isEmpty() && (targetAuthorities.contains(host) || target.hosts.contains(host))) {
                keys.add("authority: " + host);
            }
        }
        addShared(keys, target.schemes, other.schemes, "scheme: ");
        return keys;
    }

    private static void addShared(@NonNull Set<String> out, @NonNull Set<String> left,
                                  @NonNull Set<String> right, @NonNull String prefix) {
        for (String value : left) {
            if (!value.isEmpty() && right.contains(value)) out.add(prefix + value);
        }
    }

    private static void addSharedExcluding(@NonNull Set<String> out, @NonNull Set<String> left,
                                           @NonNull Set<String> right, @NonNull String prefix,
                                           @NonNull Set<String> excluded) {
        for (String value : left) {
            if (!value.isEmpty() && !excluded.contains(value) && right.contains(value)) {
                out.add(prefix + value);
            }
        }
    }

    @NonNull
    @WorkerThread
    public static List<Match> scan(@NonNull Context context, @NonNull String ownPackage,
                                   @NonNull AppDetailsViewModel.ComponentIntentDetails target,
                                   @NonNull Set<String> targetAuthorities, int userId) {
        int flags = PackageManager.GET_META_DATA | PackageManager.GET_ACTIVITIES
                | PackageManager.GET_SERVICES | PackageManager.GET_RECEIVERS
                | PackageManager.GET_PROVIDERS;
        List<PackageInfo> packages;
        try {
            packages = PackageManagerCompat.getInstalledPackages(flags, userId);
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
        if (packages == null) return Collections.emptyList();
        PackageManager pm = context.getPackageManager();
        List<Match> results = new ArrayList<>();
        int scanned = 0;
        for (PackageInfo info : packages) {
            if (info == null || ownPackage.equals(info.packageName)) continue;
            ApplicationInfo app = info.applicationInfo;
            if (app == null || app.publicSourceDir == null) continue;
            if (++scanned > MAX_PACKAGES) break;
            Set<String> exported = exportedComponentNames(info);
            if (exported.isEmpty()) continue;
            try {
                List<ManifestComponent> components = new ManifestParser(
                        ApkUtils.getManifestFromApk(new File(app.publicSourceDir))).parseComponents();
                Set<String> keys = new LinkedHashSet<>();
                int count = 0;
                for (ManifestComponent component : components) {
                    if (component.cn == null || !exported.contains(component.cn.getClassName())) continue;
                    AppDetailsViewModel.ComponentIntentDetails details =
                            detailsOf(component.intentFilters);
                    Set<String> shared = sharedKeys(target, targetAuthorities,
                            details, details.hosts);
                    if (!shared.isEmpty()) {
                        count++;
                        keys.addAll(shared);
                    }
                }
                if (count > 0) {
                    CharSequence label = app.loadLabel(pm);
                    String name = label == null ? info.packageName : label.toString();
                    List<String> topKeys = new ArrayList<>(keys);
                    if (topKeys.size() > 4) topKeys = new ArrayList<>(topKeys.subList(0, 4));
                    results.add(new Match(info.packageName, name, count, topKeys));
                }
            } catch (Throwable ignored) {
                // One unreadable APK must not abort the whole scan.
            }
        }
        results.sort((a, b) -> {
            int cmp = Integer.compare(b.components, a.components);
            return cmp != 0 ? cmp : a.label.toLowerCase(Locale.ROOT)
                    .compareTo(b.label.toLowerCase(Locale.ROOT));
        });
        if (results.size() > MAX_RESULTS) return new ArrayList<>(results.subList(0, MAX_RESULTS));
        return results;
    }

    @NonNull
    private static Set<String> exportedComponentNames(@NonNull PackageInfo info) {
        Set<String> out = new HashSet<>();
        if (info.activities != null) {
            for (android.content.pm.ActivityInfo a : info.activities) {
                if (a.exported && a.name != null) out.add(a.name);
            }
        }
        if (info.services != null) {
            for (android.content.pm.ServiceInfo s : info.services) {
                if (s.exported && s.name != null) out.add(s.name);
            }
        }
        if (info.receivers != null) {
            for (android.content.pm.ActivityInfo r : info.receivers) {
                if (r.exported && r.name != null) out.add(r.name);
            }
        }
        if (info.providers != null) {
            for (android.content.pm.ProviderInfo p : info.providers) {
                if (p.exported && p.name != null) out.add(p.name);
            }
        }
        return out;
    }

    @NonNull
    private static AppDetailsViewModel.ComponentIntentDetails detailsOf(
            @NonNull List<ManifestIntentFilter> filters) {
        AppDetailsViewModel.ComponentIntentDetails details = new AppDetailsViewModel.ComponentIntentDetails();
        for (ManifestIntentFilter filter : filters) {
            details.actions.addAll(filter.actions);
            details.categories.addAll(filter.categories);
            for (ManifestIntentFilter.ManifestData data : filter.data) {
                if (data.scheme != null && !data.scheme.isEmpty()) details.schemes.add(data.scheme);
                if (data.host != null && !data.host.isEmpty()) details.hosts.add(data.host);
            }
        }
        return details;
    }

    @NonNull
    public static Set<String> authoritiesOf(@Nullable android.content.pm.ComponentInfo info) {
        if (!(info instanceof android.content.pm.ProviderInfo)) return Collections.emptySet();
        String authority = ((android.content.pm.ProviderInfo) info).authority;
        if (authority == null) return Collections.emptySet();
        Set<String> out = new LinkedHashSet<>();
        for (String part : authority.split(";")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) out.add(trimmed);
        }
        return out;
    }
}
