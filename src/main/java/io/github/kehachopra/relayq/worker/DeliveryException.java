package io.github.kehachopra.relayq.worker;

/** A failed delivery. Permanent failures would fail the same way again, so they are not retried. */
public class DeliveryException extends Exception {
    private final boolean permanent;

    public DeliveryException(String message, boolean permanent) {
        super(message);
        this.permanent = permanent;
    }

    public boolean isPermanent() {
        return permanent;
    }
}
