package com.kriyven.inventory;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.kriyven.shared.Db;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class InventoryRepository {

    public record Item(UUID id, UUID businessId, String sku, String name, String unit, String category,
                       BigDecimal lowStockThreshold, BigDecimal balance, ObjectNode data, Instant createdAt,
                       Instant updatedAt, String barcode) {
        public boolean lowStock() {
            return lowStockThreshold != null && balance.compareTo(lowStockThreshold) <= 0;
        }
    }

    public record Movement(UUID id, UUID businessId, UUID itemId, String type, BigDecimal quantity,
                           BigDecimal balanceAfter, String reason, UUID recordId, String idempotencyKey,
                           UUID createdBy, Instant createdAt) {
    }

    private final JdbcClient jdbc;
    private final ObjectMapper mapper;
    private final RowMapper<Item> itemMapper;
    private final RowMapper<Movement> movementMapper;

    public InventoryRepository(JdbcClient jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.itemMapper = (rs, i) -> new Item(Db.uuid(rs, "id"), Db.uuid(rs, "business_id"), rs.getString("sku"),
                rs.getString("name"), rs.getString("unit_code"), rs.getString("category_code"),
                rs.getBigDecimal("low_stock_threshold"), rs.getBigDecimal("balance"),
                Db.object(mapper, rs.getString("data_json")), Db.instant(rs, "created_at"), Db.instant(rs, "updated_at"),
                rs.getString("barcode"));
        this.movementMapper = (rs, i) -> new Movement(Db.uuid(rs, "id"), Db.uuid(rs, "business_id"),
                Db.uuid(rs, "item_id"), rs.getString("movement_type"), rs.getBigDecimal("quantity"),
                rs.getBigDecimal("balance_after"), rs.getString("reason"), Db.uuid(rs, "record_id"),
                rs.getString("idempotency_key"), Db.uuid(rs, "created_by"), Db.instant(rs, "created_at"));
    }

    public void insertItem(Item item) {
        jdbc.sql("""
                        insert into items (id, business_id, sku, name, unit_code, category_code, low_stock_threshold,
                                           balance, data_json, created_at, updated_at, barcode)
                        values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                .params(item.id(), item.businessId(), item.sku(), item.name(), item.unit(), item.category(),
                        item.lowStockThreshold(), item.balance(), Db.json(mapper, item.data()),
                        Db.ts(item.createdAt()), Db.ts(item.updatedAt()), item.barcode())
                .update();
    }

    public void updateItem(Item item) {
        jdbc.sql("""
                        update items set name = ?, category_code = ?, low_stock_threshold = ?, data_json = ?, updated_at = ?,
                               barcode = ?
                        where business_id = ? and id = ?""")
                .params(item.name(), item.category(), item.lowStockThreshold(), Db.json(mapper, item.data()),
                        Db.ts(item.updatedAt()), item.barcode(), item.businessId(), item.id())
                .update();
    }

    public Optional<Item> findItemByBarcode(UUID businessId, String barcode) {
        return jdbc.sql("select * from items where business_id = ? and barcode = ?")
                .params(businessId, barcode).query(itemMapper).optional();
    }

    public void updateBalance(UUID businessId, UUID itemId, BigDecimal balance, Instant now) {
        jdbc.sql("update items set balance = ?, updated_at = ? where business_id = ? and id = ?")
                .params(balance, Db.ts(now), businessId, itemId).update();
    }

    public Optional<Item> findItem(UUID businessId, UUID id) {
        return jdbc.sql("select * from items where business_id = ? and id = ?")
                .params(businessId, id).query(itemMapper).optional();
    }

    public Optional<Item> findItemForUpdate(UUID businessId, UUID id) {
        return jdbc.sql("select * from items where business_id = ? and id = ? for update")
                .params(businessId, id).query(itemMapper).optional();
    }

    public Optional<Item> findItemBySku(UUID businessId, String sku) {
        return jdbc.sql("select * from items where business_id = ? and sku = ?")
                .params(businessId, sku).query(itemMapper).optional();
    }

    public List<Item> listItems(UUID businessId) {
        return jdbc.sql("select * from items where business_id = ? order by name")
                .param(businessId).query(itemMapper).list();
    }

    public void insertMovement(Movement m) {
        jdbc.sql("""
                        insert into stock_movements (id, business_id, item_id, movement_type, quantity, balance_after,
                                                     reason, record_id, idempotency_key, created_by, created_at)
                        values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                .params(m.id(), m.businessId(), m.itemId(), m.type(), m.quantity(), m.balanceAfter(), m.reason(),
                        m.recordId(), m.idempotencyKey(), m.createdBy(), Db.ts(m.createdAt()))
                .update();
    }

    public Optional<Movement> findMovementByKey(UUID businessId, String key) {
        return jdbc.sql("select * from stock_movements where business_id = ? and idempotency_key = ?")
                .params(businessId, key).query(movementMapper).optional();
    }

    public List<Movement> listMovements(UUID businessId, UUID itemId, int limit) {
        if (itemId == null) {
            return jdbc.sql("select * from stock_movements where business_id = ? order by created_at desc, id limit ?")
                    .params(businessId, limit).query(movementMapper).list();
        }
        return jdbc.sql("""
                        select * from stock_movements where business_id = ? and item_id = ?
                        order by created_at desc, id limit ?""")
                .params(businessId, itemId, limit).query(movementMapper).list();
    }

    public BigDecimal ledgerTotal(UUID businessId, UUID itemId) {
        return jdbc.sql("select coalesce(sum(quantity), 0) from stock_movements where business_id = ? and item_id = ?")
                .params(businessId, itemId).query(BigDecimal.class).single();
    }

    public Set<String> unitsInUse(UUID businessId) {
        return new HashSet<>(jdbc.sql("select distinct unit_code from items where business_id = ?")
                .param(businessId).query(String.class).list());
    }

    public Set<String> categoriesInUse(UUID businessId) {
        return new HashSet<>(jdbc.sql("select distinct category_code from items where business_id = ? and category_code is not null")
                .param(businessId).query(String.class).list());
    }
}
