package dev.vineel.offers.domain.decisioning;

/** Customer responses reported back by the delivery platform. */
public enum ResponseType {
    SENT,
    OPENED,
    CLICKED,
    /** The customer applied for or accepted the product; it is not offered to them again. */
    APPLIED,
    /** Consent for the channel is withdrawn for every future run. */
    UNSUBSCRIBED
}
