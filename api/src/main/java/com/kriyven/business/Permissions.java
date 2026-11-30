package com.kriyven.business;

import com.kriyven.config.ConfigValidator;
import com.kriyven.config.model.BusinessConfig;
import com.kriyven.config.model.BusinessConfig.EntityDef;
import com.kriyven.config.model.BusinessConfig.RoleDef;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Effective permissions of one membership role under one configuration version. */
public record Permissions(Map<String, Set<String>> entities, Set<String> inventory, Set<String> money,
                          boolean canViewRestricted, boolean canManageConfig, boolean canManageMembers) {

    public static Permissions of(String role, BusinessConfig config) {
        Map<String, Set<String>> entities = new LinkedHashMap<>();
        if (ConfigValidator.OWNER.equals(role)) {
            for (EntityDef e : config.entities()) {
                entities.put(e.key(), new LinkedHashSet<>(ConfigValidator.ENTITY_PERMISSIONS));
            }
            return new Permissions(entities, new LinkedHashSet<>(ConfigValidator.INVENTORY_PERMISSIONS),
                    new LinkedHashSet<>(ConfigValidator.MONEY_PERMISSIONS), true, true, true);
        }
        RoleDef def = config.role(role).orElse(null);
        if (def == null) {
            return new Permissions(entities, Set.of(), Set.of(), false, false, false);
        }
        List<String> wildcard = def.permissions().getOrDefault("*", List.of());
        for (EntityDef e : config.entities()) {
            Set<String> perms = new LinkedHashSet<>(wildcard);
            perms.addAll(def.permissions().getOrDefault(e.key(), List.of()));
            if (!perms.isEmpty() && !perms.contains("read")) {
                perms.add("read");
            }
            if (!perms.isEmpty()) {
                entities.put(e.key(), perms);
            }
        }
        Set<String> inventory = new LinkedHashSet<>(def.inventory());
        if (!inventory.isEmpty()) {
            inventory.add("read");
        }
        Set<String> money = new LinkedHashSet<>(def.money());
        if (!money.isEmpty()) {
            money.add("read");
        }
        return new Permissions(entities, inventory, money, Boolean.TRUE.equals(def.viewRestricted()), false, false);
    }

    public boolean can(String entity, String permission) {
        return entities.getOrDefault(entity, Set.of()).contains(permission);
    }

    public boolean canInventory(String permission) {
        return inventory.contains(permission);
    }

    public boolean canMoney(String permission) {
        return money.contains(permission);
    }
}
