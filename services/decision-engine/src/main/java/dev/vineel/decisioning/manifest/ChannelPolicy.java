package dev.vineel.decisioning.manifest;

/**
 * Contact limits for one channel. A customer is skipped on the channel when
 * the last contact on it was fewer than {@code minDaysBetween} days before the
 * send date, or when the contacts in the last 7 or 30 days already reached
 * {@code max7d} or {@code max30d}.
 */
public record ChannelPolicy(int minDaysBetween, int max7d, int max30d) {
}
