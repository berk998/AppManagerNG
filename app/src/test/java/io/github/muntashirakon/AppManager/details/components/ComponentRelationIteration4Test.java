// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.muntashirakon.AppManager.details.components;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import io.github.muntashirakon.AppManager.details.AppDetailsViewModel;

public class ComponentRelationIteration4Test {
    @Test
    public void shared_keys_find_a_overlap_without_claiming_a_call() {
        AppDetailsViewModel.ComponentIntentDetails target = new AppDetailsViewModel.ComponentIntentDetails();
        target.actions.add("android.intent.action.VIEW");
        target.categories.add("android.intent.category.DEFAULT");
        target.categories.add("android.intent.category.BROWSABLE");
        target.schemes.add("https");
        target.hosts.add("example.com");
        AppDetailsViewModel.ComponentIntentDetails other = new AppDetailsViewModel.ComponentIntentDetails();
        other.actions.add("android.intent.action.VIEW");
        other.actions.add("android.intent.action.SEND");
        other.categories.add("android.intent.category.BROWSABLE");
        other.categories.add("android.intent.category.LAUNCHER");
        other.schemes.add("content");
        other.hosts.add("example.com");

        Set<String> keys = ComponentRelationCrossPackage.sharedKeys(target,
                Collections.singleton("com.example.provider"), other, other.hosts);
        assertTrue(keys.contains("action: android.intent.action.VIEW"));
        assertTrue(keys.contains("category: android.intent.category.BROWSABLE"));
        assertTrue(keys.contains("authority: example.com"));
        assertFalse(keys.contains("category: android.intent.category.DEFAULT"));
        assertFalse(keys.contains("category: android.intent.category.LAUNCHER"));
        assertFalse(keys.contains("action: android.intent.action.SEND"));
        assertFalse(keys.contains("scheme: https"));
    }

    @Test
    public void crash_diagnostics_only_reports_lines_naming_a_frozen_component() {
        String logcat = "12:01:01 E AndroidRuntime: android.os.Bundle\n"
                + "12:01:02 E AndroidRuntime: android.content.ActivityNotFoundException: "
                + "Unable to find explicit activity class {com.example/.BrowserLauncher}\n"
                + "12:01:03 E AndroidRuntime: java.lang.IllegalStateException: BrowserLauncher not found\n"
                + "12:01:04 E AndroidRuntime: android.content.ServiceNotFoundException: OtherService\n";
        Set<String> frozen = new HashSet<>(Collections.singletonList("BrowserLauncher"));
        List<String> found = ComponentRelationFreezeDiagnostics.findCrashLines(logcat, frozen);
        assertEquals(2, found.size());
        assertTrue(found.get(0).contains("ActivityNotFoundException"));
        assertTrue(found.get(1).contains("IllegalStateException"));
        assertTrue(ComponentRelationFreezeDiagnostics.findCrashLines(logcat, Collections.emptySet()).isEmpty());
    }
}
