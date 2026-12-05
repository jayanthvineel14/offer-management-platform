package dev.vineel.offers.domain;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Products and their discount caps. The default catalog is fictional sample data. */
public final class ProductCatalog {

    private final Map<String, Product> products = new LinkedHashMap<>();

    public ProductCatalog(List<Product> products) {
        for (Product p : products) {
            this.products.put(p.code(), p);
        }
    }

    public static ProductCatalog defaultCatalog() {
        return new ProductCatalog(List.of(
                new Product("CC-CASHBACK", "Cashback Credit Card (annual fee)", new BigDecimal("50")),
                new Product("CC-TRAVEL", "Travel Rewards Card (annual fee)", new BigDecimal("75")),
                new Product("CHQ-PLUS", "Plus Chequing Account (monthly fee)", new BigDecimal("100")),
                new Product("LOC-FLEX", "Flex Line of Credit (setup fee)", new BigDecimal("25"))));
    }

    public Optional<Product> find(String code) {
        return code == null ? Optional.empty() : Optional.ofNullable(products.get(code));
    }

    public List<Product> all() {
        return List.copyOf(products.values());
    }
}
