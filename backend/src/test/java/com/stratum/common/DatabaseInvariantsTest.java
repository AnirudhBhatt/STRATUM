package com.stratum.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.jdbc.core.JdbcTemplate;

import com.stratum.support.IntegrationTest;

/** Invariants that must hold even if application code is wrong: they live in the schema. */
@IntegrationTest
class DatabaseInvariantsTest {

    @Autowired JdbcTemplate jdbc;

    @Test
    void auditLogIsAppendOnly() {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into audit_logs (id, actor_type, action, resource_type, resource_id) values (?, 'SYSTEM', 'TEST', 'TEST', 'x')", id);

        assertThatThrownBy(() -> jdbc.update("update audit_logs set action = 'TAMPERED' where id = ?", id))
                .isInstanceOf(UncategorizedSQLException.class)
                .hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbc.update("delete from audit_logs where id = ?", id))
                .hasMessageContaining("append-only");
    }

    @Test
    void stockCannotBeReservedBeyondOnHand() {
        UUID product = jdbc.queryForObject("select id from products where sku = 'STR-LTD-08'", UUID.class);

        assertThatThrownBy(() -> jdbc.update("update inventory_items set reserved = on_hand + 1 where product_id = ?", product))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_inventory_not_oversold");
    }

    @Test
    void referenceDataIsSeeded() {
        assertThat(jdbc.queryForObject("select count(*) from roles", Integer.class)).isEqualTo(4);
        assertThat(jdbc.queryForObject("select count(*) from service_registry where simulated", Integer.class)).isEqualTo(4);
        assertThat(jdbc.queryForList(
                "select p.code from permissions p join role_permissions rp on rp.permission_id = p.id "
                        + "join roles r on r.id = rp.role_id where r.code = 'VIEWER' order by p.code", String.class))
                .containsExactly("ALERT_READ", "ANALYTICS_READ", "SERVICE_READ", "TRANSACTION_READ");
    }
}
