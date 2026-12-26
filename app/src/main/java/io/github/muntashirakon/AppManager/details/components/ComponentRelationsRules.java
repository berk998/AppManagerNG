// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.muntashirakon.AppManager.details.components;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import io.github.muntashirakon.AppManager.rules.struct.ComponentRule;
import io.github.muntashirakon.AppManager.rules.struct.RuleEntry;

/**
 * Parses pasted / imported rule lines for a single component-relations group. Only component rules
 * of the current package that belong to that group are accepted; malformed or foreign lines are
 * skipped so one bad line never aborts the rest.
 */
public final class ComponentRelationsRules {
    public static final class ParseResult {
        @NonNull public final List<ComponentRule> rules;
        public final int skipped;

        ParseResult(@NonNull List<ComponentRule> rules, int skipped) {
            this.rules = rules;
            this.skipped = skipped;
        }
    }

    private ComponentRelationsRules() {
    }

    @NonNull
    public static String key(@NonNull String ruleTypeName, @NonNull String componentName) {
        return ruleTypeName + ":" + componentName;
    }

    @NonNull
    public static ParseResult parse(@NonNull String text, @NonNull String packageName,
                                    @NonNull Set<String> allowedKeys) {
        List<ComponentRule> rules = new ArrayList<>();
        int skipped = 0;
        for (String line : text.split("\\r?\\n")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) continue;
            try {
                RuleEntry entry = RuleEntry.unflattenFromString(null, trimmed, true);
                if (!(entry instanceof ComponentRule)
                        || !packageName.equals(entry.packageName)
                        || !allowedKeys.contains(key(entry.type.name(), entry.name))) {
                    skipped++;
                    continue;
                }
                rules.add((ComponentRule) entry);
            } catch (IllegalArgumentException e) {
                skipped++;
            }
        }
        return new ParseResult(rules, skipped);
    }

    /** Returns the status to write for a group member, preferring its exact saved rule status. */
    @NonNull
    public static String statusFor(@Nullable ComponentRule saved, boolean blocked,
                                   @NonNull String defaultBlockingMethod,
                                   @NonNull String defaultedStatus) {
        if (saved != null) return saved.getComponentStatus();
        return blocked ? defaultBlockingMethod : defaultedStatus;
    }
}
