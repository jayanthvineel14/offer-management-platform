package dev.vineel.offers.web.dto;

import dev.vineel.offers.domain.Product;

import java.math.BigDecimal;

public record ProductResponse(String code, String name, BigDecimal maxDiscountPercent) {

    public static ProductResponse from(Product p) {
        return new ProductResponse(p.code(), p.name(), p.maxDiscountPercent());
    }
}
