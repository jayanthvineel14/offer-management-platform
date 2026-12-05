package dev.vineel.offers.domain;

/** What one channel shows the customer. SMS has no subject. Blank text is treated as missing. */
public record Message(String subject, String body) {

    public Message {
        subject = blankToNull(subject);
        body = blankToNull(body);
    }

    private static String blankToNull(String s) {
        if (s == null) {
            return null;
        }
        String trimmed = s.strip();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
