// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.muntashirakon.AppManager.details.components;

import android.app.ActivityManager;
import android.app.ApplicationStartInfo;
import android.os.Build;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;

import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import io.github.muntashirakon.AppManager.R;
import io.github.muntashirakon.AppManager.compat.ActivityManagerCompat;
import io.github.muntashirakon.AppManager.details.struct.AppDetailsComponentItem;
import io.github.muntashirakon.AppManager.details.struct.AppDetailsItem;

/**
 * Observed runtime facts for the components of one app, kept separate from manifest grouping:
 * which processes are alive right now, and (on Android 15+) which processes had recent start
 * reasons recorded by the system. Nothing here infers calls between components.
 */
public final class ComponentRelationObservability {
    @NonNull public final Set<String> runningProcesses;
    @NonNull public final Set<String> recentlyStartedProcesses;
    @NonNull public final Set<String> recentlyStartedComponents;

    @NonNull
    public static ComponentRelationObservability empty() {
        return new ComponentRelationObservability(Collections.emptySet(),
                Collections.emptySet(), Collections.emptySet());
    }

    private ComponentRelationObservability(@NonNull Set<String> runningProcesses,
                                           @NonNull Set<String> recentlyStartedProcesses,
                                           @NonNull Set<String> recentlyStartedComponents) {
        this.runningProcesses = runningProcesses;
        this.recentlyStartedProcesses = recentlyStartedProcesses;
        this.recentlyStartedComponents = recentlyStartedComponents;
    }

    @NonNull
    public static ComponentRelationObservability collect(@NonNull List<AppDetailsItem<?>> activities,
                                                         @NonNull List<AppDetailsItem<?>> services,
                                                         @NonNull List<AppDetailsItem<?>> receivers,
                                                         @NonNull List<AppDetailsItem<?>> providers,
                                                         @Nullable String packageName, int userId) {
        Set<String> allProcesses = new HashSet<>();
        collectProcesses(activities, allProcesses);
        collectProcesses(services, allProcesses);
        collectProcesses(receivers, allProcesses);
        collectProcesses(providers, allProcesses);
        if (packageName != null && !packageName.isEmpty()) allProcesses.add(packageName);

        Set<String> running = new HashSet<>();
        try {
            List<ActivityManager.RunningAppProcessInfo> infos = ActivityManagerCompat.getRunningAppProcesses();
            if (infos != null) {
                for (ActivityManager.RunningAppProcessInfo info : infos) {
                    if (info != null && info.processName != null && allProcesses.contains(info.processName)) {
                        running.add(info.processName);
                    }
                }
            }
        } catch (Throwable ignored) {
            // Running-process visibility can be restricted; report only what the system gave us.
        }

        Set<String> recentProcesses = new HashSet<>();
        Set<String> recentComponents = new HashSet<>();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM && packageName != null) {
            try {
                List<ApplicationStartInfo> infos = ActivityManagerCompat.getHistoricalProcessStartReasons(
                        packageName, 200, userId);
                collectStarts(infos, packageName, allProcesses, recentProcesses, recentComponents);
            } catch (Throwable ignored) {
                // Privileged history is optional; an empty result is reported honestly.
            }
        }
        return new ComponentRelationObservability(running, recentProcesses, recentComponents);
    }

    public boolean isRecent(@NonNull String componentName, @Nullable String processName) {
        return recentlyStartedComponents.contains(componentName)
                || (processName != null && recentlyStartedProcesses.contains(processName));
    }

    private static void collectProcesses(@NonNull List<AppDetailsItem<?>> items, @NonNull Set<String> out) {
        for (AppDetailsItem<?> item : items) {
            if (item instanceof AppDetailsComponentItem) {
                String process = ((AppDetailsComponentItem) item).item.processName;
                if (process != null && !process.isEmpty()) out.add(process);
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    private static void collectStarts(@Nullable List<ApplicationStartInfo> infos, @NonNull String packageName,
                                      @NonNull Set<String> appProcesses,
                                      @NonNull Set<String> recentProcesses,
                                      @NonNull Set<String> recentComponents) {
        if (infos == null) return;
        for (ApplicationStartInfo info : infos) {
            String process = info.getProcessName();
            if (process != null && appProcesses.contains(process)) recentProcesses.add(process);
            android.content.Intent intent = info.getIntent();
            if (intent != null && intent.getComponent() != null
                    && packageName.equals(intent.getComponent().getPackageName())) {
                recentComponents.add(intent.getComponent().getClassName());
                recentComponents.add(intent.getComponent().getPackageName() + "."
                        + intent.getComponent().getClassName());
            }
        }
    }

    /** Preview facts for one component, used by the group freeze confirmation. */
    public static final class Subject {
        @NonNull public final String name;
        public final boolean exported;
        public final boolean entryPoint;
        public final boolean running;

        public Subject(@NonNull String name, boolean exported, boolean entryPoint, boolean running) {
            this.name = name;
            this.exported = exported;
            this.entryPoint = entryPoint;
            this.running = running;
        }
    }

    /** Plain-language summary shown above the exclude list in the confirmation dialog. */
    @NonNull
    public static String previewText(@NonNull android.content.Context context,
                                     @NonNull List<Subject> subjects, boolean freeze,
                                     @NonNull String selectedCounter) {
        if (subjects.isEmpty()) return "";
        StringBuilder out = new StringBuilder("\n").append(selectedCounter);
        int exported = 0;
        int running = 0;
        boolean entryPoint = false;
        for (Subject subject : subjects) {
            if (subject.exported) exported++;
            if (subject.entryPoint) entryPoint = true;
            if (subject.running) running++;
        }
        if (exported > 0) {
            out.append('\n').append(context.getString(R.string.component_relations_preview_exported, exported));
        }
        if (running > 0) {
            out.append('\n').append(context.getString(R.string.component_relations_preview_running, running));
        }
        if (freeze && entryPoint) {
            out.append('\n').append(context.getString(R.string.component_relations_preview_entry));
        }
        if (freeze) {
            out.append('\n').append(context.getString(R.string.component_relations_preview_risk));
        }
        return out.toString();
    }
}
