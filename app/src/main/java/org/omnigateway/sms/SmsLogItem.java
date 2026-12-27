package org.omnigateway.sms;

public class SmsLogItem {
    public int jobId;
    public String recipient;
    public String message;
    public boolean success; // true = SIM accepted it (sent), false = sending failed
    public String error;    // null if success, or failure reason
    public String timestamp;
    // Operator delivery report: "awaiting", "delivered" or "not_delivered" (null for failed sends).
    // "unconfirmed" = the SIM never answered in time, so nobody knows yet whether it went out.
    public String delivery;
    public String deliveryError;

    public SmsLogItem() {}

    public SmsLogItem(int jobId, String recipient, String message, boolean success, String error, String timestamp) {
        this.jobId = jobId;
        this.recipient = recipient;
        this.message = message;
        this.success = success;
        this.error = error;
        this.timestamp = timestamp;
        this.delivery = success ? "awaiting" : null;
    }

    public boolean isProblem() {
        return !success || "not_delivered".equals(delivery);
    }
}
