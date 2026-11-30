package com.kriyven.business;

import com.kriyven.config.ConfigValidator;
import com.kriyven.config.model.BusinessConfig;
import com.kriyven.config.model.BusinessConfig.EntityDef;
import com.kriyven.config.model.BusinessConfig.FieldDef;
import com.kriyven.shared.ApiException;
import java.util.UUID;

/**
 * The authorization context of one request: derived from the authenticated user's membership in the business,
 * never from client-supplied tenant or role claims.
 */
public record AccessContext(UUID businessId, UUID userId, String role, int configVersion, BusinessConfig config,
                            Permissions permissions) {

    public boolean owner() {
        return ConfigValidator.OWNER.equals(role);
    }

    public void requireOwner() {
        if (!owner()) {
            throw ApiException.forbidden("Only the business owner can do this");
        }
    }

    public EntityDef entity(String key, String permission) {
        EntityDef entity = config.entity(key).orElseThrow(() -> ApiException.notFound("Entity '" + key + "'"));
        if (!permissions.can(key, permission)) {
            throw ApiException.forbidden("You do not have '" + permission + "' permission for " + entity.pluralLabel());
        }
        return entity;
    }

    public void requireInventory(String permission) {
        if (!config.moduleEnabled("inventory")) {
            throw ApiException.unprocessable("MODULE_DISABLED", "The inventory module is not enabled for this business");
        }
        if (!permissions.canInventory(permission)) {
            throw ApiException.forbidden("You do not have '" + permission + "' permission for inventory");
        }
    }

    public void requireMoney(String permission) {
        if (!config.moduleEnabled("money")) {
            throw ApiException.unprocessable("MODULE_DISABLED", "The money module is not enabled for this business");
        }
        if (!permissions.canMoney(permission)) {
            throw ApiException.forbidden("You do not have '" + permission + "' permission for money");
        }
    }

    public boolean canSee(FieldDef field) {
        return !field.restrictedFlag() || permissions.canViewRestricted();
    }
}
