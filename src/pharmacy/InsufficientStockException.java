/** Thrown when the requested quantity is more than the stock available. */
public class InsufficientStockException extends Exception {
    private final int requested;
    private final int available;
    public InsufficientStockException(String medName, int requested, int available) {
        super("Insufficient stock for " + medName + ": requested " + requested + ", available " + available);
        this.requested = requested;
        this.available = available;
    }
    public int getRequested() { return requested; }
    public int getAvailable() { return available; }
}
