// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.muntashirakon.AppManager.details.components;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

import io.github.muntashirakon.AppManager.rules.RuleType;
import io.github.muntashirakon.AppManager.rules.struct.ComponentRule;

public class ComponentRelationsRulesTest {
    @Test
    public void parses_exported_group_rules_and_skips_foreign_or_malformed_lines() {
        String own = new ComponentRule("com.example", "SyncService", RuleType.SERVICE,
                ComponentRule.COMPONENT_BLOCKED_IFW_DISABLE).flattenToString(true);
        String unfreeze = new ComponentRule("com.example", "BootReceiver", RuleType.RECEIVER,
                ComponentRule.COMPONENT_TO_BE_DEFAULTED).flattenToString(true);
        String otherPackage = new ComponentRule("com.other", "SyncService", RuleType.SERVICE,
                ComponentRule.COMPONENT_BLOCKED_IFW_DISABLE).flattenToString(true);
        String outsideGroup = new ComponentRule("com.example", "Unrelated", RuleType.ACTIVITY,
                ComponentRule.COMPONENT_BLOCKED_IFW_DISABLE).flattenToString(true);
        String text = own + "\n" + unfreeze + "\n" + otherPackage + "\n" + outsideGroup
                + "\ngarbage\tline\n";

        Set<String> allowed = new HashSet<>();
        allowed.add(ComponentRelationsRules.key(RuleType.SERVICE.name(), "SyncService"));
        allowed.add(ComponentRelationsRules.key(RuleType.RECEIVER.name(), "BootReceiver"));

        ComponentRelationsRules.ParseResult result = ComponentRelationsRules.parse(text, "com.example", allowed);
        assertEquals(2, result.rules.size());
        assertEquals(3, result.skipped);
        assertEquals("SyncService", result.rules.get(0).name);
        assertEquals(ComponentRule.COMPONENT_BLOCKED_IFW_DISABLE, result.rules.get(0).getComponentStatus());
        assertEquals("BootReceiver", result.rules.get(1).name);
        assertEquals(ComponentRule.COMPONENT_TO_BE_DEFAULTED, result.rules.get(1).getComponentStatus());
    }

    @Test
    public void status_for_prefers_exact_saved_rule_and_falls_back_to_boolean_state() {
        ComponentRule saved = new ComponentRule("com.example", "Main", RuleType.ACTIVITY,
                ComponentRule.COMPONENT_DISABLED);
        assertEquals(ComponentRule.COMPONENT_DISABLED,
                ComponentRelationsRules.statusFor(saved, false, "blocked", "defaulted"));
        assertEquals("blocked", ComponentRelationsRules.statusFor(null, true, "blocked", "defaulted"));
        assertEquals("defaulted", ComponentRelationsRules.statusFor(null, false, "blocked", "defaulted"));
        assertTrue(ComponentRelationsRules.parse("", "com.example", Collections.emptySet()).rules.isEmpty());
    }
}
