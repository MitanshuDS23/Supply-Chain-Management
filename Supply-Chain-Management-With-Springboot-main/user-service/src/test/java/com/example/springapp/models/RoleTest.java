package com.example.springapp.models;

import com.example.common.security.Roles;
import com.example.common.web.BadRequestException;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RoleTest {

    @Test
    void parseIsCaseInsensitive() {
        assertThat(Role.parse("procurement-officer")).isEqualTo(Role.PROCUREMENT_OFFICER);
        assertThat(Role.parse(" customer ")).isEqualTo(Role.CUSTOMER);
    }

    @Test
    void unknownAndServiceRolesAreRejectedForAccounts() {
        assertThatThrownBy(() -> Role.parse("ROOT")).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> Role.parseAssignable("SERVICE")).isInstanceOf(BadRequestException.class);
    }

    @Test
    void everyPlatformRoleIsRepresented() {
        for (String r : new String[] { Roles.ADMIN, Roles.MANAGER, Roles.PROCUREMENT_OFFICER, Roles.WAREHOUSE_STAFF,
                Roles.DELIVERY_AGENT, Roles.FINANCE, Roles.SUPPLIER, Roles.CUSTOMER, Roles.SERVICE }) {
            assertThat(Role.valueOf(r).authority()).isEqualTo(r);
        }
    }

    @Test
    void legacyTypesMapToRoles() {
        assertThat(Role.fromLegacyType("admin")).isEqualTo(Role.ADMIN);
        assertThat(Role.fromLegacyType("deliveryboy")).isEqualTo(Role.DELIVERY_AGENT);
        assertThat(Role.fromLegacyType("producer")).isEqualTo(Role.SUPPLIER);
        assertThat(Role.fromLegacyType("user")).isEqualTo(Role.CUSTOMER);
        assertThat(Role.fromLegacyType(null)).isEqualTo(Role.CUSTOMER);
    }

    @Test
    void settingRoleKeepsLegacyTypeInSync() {
        Users u = new Users("x", "X", "x@scm.local", "hash", Role.WAREHOUSE_STAFF);
        assertThat(u.getType()).isEqualTo("warehouse_staff");
        u.setRole(Role.ADMIN);
        assertThat(u.getType()).isEqualTo("admin");
    }
}
