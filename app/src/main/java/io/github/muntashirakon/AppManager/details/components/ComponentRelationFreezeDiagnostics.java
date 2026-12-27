// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.muntashirakon.AppManager.details.components;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.WorkerThread;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import io.github.muntashirakon.AppManager.runner.Runner;

/**
 * Checks the logcat tail for component-not-found crashes naming a component that was just frozen
 * from the relations tree. This is an observation, not proof of causation: the banner only quotes
 * the matching system line and never claims the freeze definitely caused it.
 */
public final class ComponentRelationFreezeDiagnostics {
    private static final String[] CRASH_MARKERS = {
            "ActivityNotFoundException", "ServiceNotFoundException", "IllegalStateException"
    };
    private static final int MAX_LINES = 5;

    private ComponentRelationFreezeDiagnostics() {
    }

    @NonNull
    public static List<String> findCrashLines(@Nullable String logcat,
                                              @NonNull Set<String> frozenSimpleNames) {
        if (logcat == null || logcat.isEmpty() || frozenSimpleNames.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> found = new ArrayList<>();
        for (String line : logcat.split("\\r?\\n")) {
            if (line.isEmpty()) continue;
            String lowerLine = line.toLowerCase(Locale.ROOT);
            boolean crash = false;
            for (String marker : CRASH_MARKERS) {
                if (lowerLine.contains(marker.toLowerCase(Locale.ROOT))) {
                    crash = true;
                    break;
                }
            }
            if (!crash) continue;
            for (String name : frozenSimpleNames) {
                if (!name.isEmpty() && lowerLine.contains(name.toLowerCase(Locale.ROOT))) {
                    found.add(line.length() > 260 ? line.substring(0, 260) + "…" : line);
                    break;
                }
            }
            if (found.size() >= MAX_LINES) break;
        }
        return found;
    }

    @Nullable
    @WorkerThread
    public static String readLogcatTail() {
        try {
            Runner.Result result = Runner.runCommand(new String[]{
                    "logcat", "-d", "-t", "400", "-v", "threadtime", "-b", "crash", "-b", "default"
            });
            if (!result.isSuccessful()) return null;
            return result.getOutput();
        } catch (Throwable ignored) {
            return null;
        }
    }
}
