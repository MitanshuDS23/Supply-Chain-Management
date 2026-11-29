package com.example.procurement.domain;

import org.hibernate.boot.Metadata;
import org.hibernate.boot.MetadataSources;
import org.hibernate.boot.registry.StandardServiceRegistry;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.dialect.MySQLDialect;
import org.hibernate.mapping.Collection;
import org.hibernate.mapping.Column;
import org.hibernate.mapping.Table;
import org.hibernate.mapping.UniqueKey;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Hibernate mapping of the segregation-of-duties editors, built without a database (ddl-auto=update creates it). */
class PurchaseOrderMappingTest {

    private static StandardServiceRegistry registry;
    private static Metadata metadata;

    @BeforeAll
    static void buildMetadataWithoutADatabase() {
        // Outside Spring, logback runs unconfigured (DEBUG) and Hibernate would log its whole boot.
        if (LoggerFactory.getLogger("org.hibernate") instanceof ch.qos.logback.classic.Logger hibernateLog) {
            hibernateLog.setLevel(ch.qos.logback.classic.Level.WARN);
        }
        registry = new StandardServiceRegistryBuilder()
                .applySetting(AvailableSettings.DIALECT, MySQLDialect.class.getName())
                .applySetting("hibernate.temp.use_jdbc_metadata_defaults", "false")
                .build();
        metadata = new MetadataSources(registry)
                .addAnnotatedClass(PurchaseOrder.class)
                .addAnnotatedClass(PurchaseOrderItem.class)
                .buildMetadata();
    }

    @AfterAll
    static void shutDown() {
        StandardServiceRegistryBuilder.destroy(registry);
    }

    private static List<String> names(List<Column> columns) {
        return columns.stream().map(Column::getName).toList();
    }

    @Test
    void editorsAreALazyCollectionTableWithOneRowPerPurchaseOrderAndUsername() {
        Collection editors = metadata.getCollectionBinding(PurchaseOrder.class.getName() + ".editors");

        assertThat(editors).isNotNull();
        // lazy: items is a bag, and two eagerly fetched bags fail ("cannot simultaneously fetch multiple bags")
        assertThat(editors.isLazy()).isTrue();
        assertThat(editors.isSet()).isTrue();
        Table table = editors.getCollectionTable();
        assertThat(table.getName()).isEqualTo("purchase_order_editors");
        assertThat(names(editors.getKey().getColumns())).containsExactly("purchase_order_id");
        Column username = editors.getElement().getColumns().get(0);
        assertThat(username.getName()).isEqualTo("username");
        assertThat(username.getLength()).isEqualTo(100L);
        assertThat(username.isNullable()).isFalse();
        // one row per (PO, username): Hibernate makes both columns the primary key of a Set's collection table and
        // drops the identical uk_po_editor; without that primary key the unique constraint would remain
        assertThat(names(table.getPrimaryKey().getColumns())).containsExactly("purchase_order_id", "username");
        UniqueKey unique = table.getUniqueKeys().get("uk_po_editor");
        if (unique != null) {
            assertThat(names(unique.getColumns())).containsExactlyInAnyOrder("purchase_order_id", "username");
        }
    }

    @Test
    void theOtherColumnsOfThePurchaseOrderAreUnchanged() {
        var binding = metadata.getEntityBinding(PurchaseOrder.class.getName());
        assertThat(binding.getTable().getName()).isEqualTo("purchase_orders");
        assertThat(names(binding.getProperty("lastModifiedBy").getValue().getColumns())).containsExactly("last_modified_by");
        assertThat(names(binding.getProperty("submittedBy").getValue().getColumns())).containsExactly("submitted_by");
        assertThat(binding.getProperty("items").getValue()).isInstanceOf(org.hibernate.mapping.Bag.class);
    }

    @Test
    void recordedEditorsAreLowerCasedAndMatchedIgnoringCase() {
        PurchaseOrder po = new PurchaseOrder();
        po.recordEditor("Manager");
        po.recordEditor("MANAGER");
        po.recordEditor(" ");
        po.recordEditor(null);

        assertThat(po.getEditors()).containsExactly("manager");
        assertThat(po.wasEditedBy("mAnAgEr")).isTrue();
        assertThat(po.wasEditedBy("officer")).isFalse();
        assertThat(po.wasEditedBy(null)).isFalse();
    }
}
