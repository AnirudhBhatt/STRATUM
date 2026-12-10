package com.stratum.orchestration.simulated;

import java.math.BigDecimal;
import java.util.List;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The synthetic customers and products of the simulated services, for building a transaction request. */
@Service
public class Catalogue {

    public record CustomerEntry(String ref, String name, String status, BigDecimal creditLimit) {
    }

    /** {@code available} is null for digital products, which have no stock. */
    public record ProductEntry(String sku, String name, BigDecimal unitPrice, boolean digital, Integer available) {
    }

    public record View(List<CustomerEntry> customers, List<ProductEntry> products) {
    }

    private final JdbcTemplate jdbc;

    Catalogue(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(readOnly = true)
    public View view() {
        var customers = jdbc.query("select external_ref, name, status, credit_limit from customers order by external_ref",
                (rs, i) -> new CustomerEntry(rs.getString(1), rs.getString(2), rs.getString(3), rs.getBigDecimal(4)));
        var products = jdbc.query("""
                        select p.sku, p.name, p.unit_price, p.digital, i.on_hand - i.reserved
                        from products p left join inventory_items i on i.product_id = p.id order by p.digital, p.sku""",
                (rs, i) -> new ProductEntry(rs.getString(1), rs.getString(2), rs.getBigDecimal(3), rs.getBoolean(4),
                        rs.getObject(5) == null ? null : rs.getInt(5)));
        return new View(customers, products);
    }
}
