package dev.vineel.offers.domain;

import java.math.BigDecimal;

/** A product offers can be created for, with the largest discount it allows. */
public record Product(String code, String name, BigDecimal maxDiscountPercent) {
}
