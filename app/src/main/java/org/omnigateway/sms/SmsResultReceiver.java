package org.omnigateway.sms;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.telephony.SmsManager;
import android.telephony.SmsMessage;
import android.util.Log;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;

/**
 * Receives the two results Android gives for every SMS part:
 *  1. SENT      - did the SIM/operator accept it (fails on no balance/package, no signal, etc.)
 *  2. DELIVERED - the operator's delivery report: did it actually reach the recipient's phone.
 * Registered in the manifest so delivery reports that arrive hours later are still caught.
 */
public class SmsResultReceiver extends BroadcastReceiver {
    private static final String TAG = "SmsResultReceiver";
    public static final String ACTION_SENT = "org.omnigateway.sms.SMS_SENT";
    public static final String ACTION_DELIVERED = "org.omnigateway.sms.SMS_DELIVERED";
    public static final String EXTRA_JOB_ID = "job_id";
    public static final String EXTRA_PART = "part";
    public static final String EXTRA_PARTS = "parts";

    /** Waits for the SENT result of every part of one job. */
    public static class SendTracker {
        final CountDownLatch latch;
        volatile String error = null;
        // Set when the service stopped waiting (reported "unconfirmed"); the SIM's answer, if it
        // ever comes, is then reported straight from this receiver
        boolean late = false;

        SendTracker(int parts) {
            latch = new CountDownLatch(parts);
        }
    }

    /** Tracks delivery reports of a multi-part job until every part has reported. */
    private static class DeliveryState {
        final int parts;
        int delivered = 0;
        boolean done = false;

        DeliveryState(int parts) {
            this.parts = parts;
        }
    }

    static final Map<Integer, SendTracker> sendTrackers = new ConcurrentHashMap<>();
    private static final Map<Integer, DeliveryState> deliveryStates = new ConcurrentHashMap<>();

    public static SendTracker startTracking(int jobId, int parts) {
        SendTracker tracker = new SendTracker(parts);
        sendTrackers.put(jobId, tracker);
        deliveryStates.put(jobId, new DeliveryState(parts));
        return tracker;
    }

    public static void stopTracking(int jobId) {
        sendTrackers.remove(jobId);
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        int jobId = intent.getIntExtra(EXTRA_JOB_ID, -1);
        if (jobId < 0) return;

        if (ACTION_SENT.equals(intent.getAction())) {
            SendTracker lateTracker = handleSent(jobId, getResultCode(), intent);
            if (lateTracker != null) {
                PendingResult pending = goAsync();
                new Thread(() -> {
                    try {
                        SmsGatewayService.onLateSendResult(context.getApplicationContext(), jobId, lateTracker.error);
                    } finally {
                        pending.finish();
                    }
                }).start();
            }
        } else if (ACTION_DELIVERED.equals(intent.getAction())) {
            PendingResult pending = goAsync();
            new Thread(() -> {
                try {
                    handleDelivered(context.getApplicationContext(), jobId, intent);
                } finally {
                    pending.finish();
                }
            }).start();
        }
    }

    /** Returns the tracker when this was the last part of a job the service already gave up waiting for. */
    private SendTracker handleSent(int jobId, int resultCode, Intent intent) {
        SendTracker tracker = sendTrackers.get(jobId);
        if (tracker == null) return null;
        if (resultCode != Activity.RESULT_OK && tracker.error == null) {
            int detail = intent.getIntExtra("errorCode", -1);
            tracker.error = describeSendError(resultCode) + (detail > 0 ? " [operator code " + detail + "]" : "");
        }
        synchronized (tracker) {
            tracker.latch.countDown();
            if (tracker.late && tracker.latch.getCount() == 0) {
                sendTrackers.remove(jobId);
                return tracker;
            }
        }
        return null;
    }

    private void handleDelivered(Context context, int jobId, Intent intent) {
        byte[] pdu = intent.getByteArrayExtra("pdu");
        String format = intent.getStringExtra("format");
        if (pdu == null) {
            Log.w(TAG, "Delivery report without PDU for job " + jobId);
            return;
        }

        SmsMessage report;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            report = SmsMessage.createFromPdu(pdu, format != null ? format : "3gpp");
        } else {
            report = SmsMessage.createFromPdu(pdu);
        }
        if (report == null) return;

        int status = report.getStatus();
        Boolean delivered; // null = operator still trying, wait for the final report
        String reason = null;
        if ("3gpp2".equals(format)) {
            int errorClass = (status >> 24) & 0x03;
            if (status == 0) delivered = true;
            else if (errorClass == 2) delivered = null;
            else {
                delivered = false;
                reason = "Operator could not deliver (CDMA status " + status + ")";
            }
        } else {
            // GSM TP-Status: 0x00-0x1F delivered, 0x20-0x3F still trying, 0x40+ failed
            if (status < 0x20) delivered = true;
            else if (status < 0x40) delivered = null;
            else {
                delivered = false;
                reason = describeDeliveryStatus(status);
            }
        }
        if (delivered == null) return;

        DeliveryState state = deliveryStates.get(jobId);
        boolean finalReport;
        synchronized (SmsResultReceiver.class) {
            if (state == null) {
                // App was restarted since sending; one report is the best evidence we have
                finalReport = true;
            } else if (state.done) {
                return;
            } else if (!delivered) {
                state.done = true;
                finalReport = true;
            } else {
                state.delivered++;
                finalReport = state.delivered >= state.parts;
                if (finalReport) state.done = true;
            }
        }
        if (!finalReport) return;
        deliveryStates.remove(jobId);

        LocalLogManager.updateDelivery(context, jobId, delivered, reason);
        ReportUploader.reportDelivery(context, jobId, delivered, reason);
        SmsGatewayService.onDeliveryReport(jobId, delivered, reason);
    }

    static String describeSendError(int code) {
        switch (code) {
            case SmsManager.RESULT_ERROR_GENERIC_FAILURE:
                return "SIM/operator rejected the SMS (usually no SMS package or balance, or the number is blocked)";
            case SmsManager.RESULT_ERROR_RADIO_OFF:
                return "Phone radio is off (airplane mode?)";
            case SmsManager.RESULT_ERROR_NULL_PDU:
                return "Message could not be encoded";
            case SmsManager.RESULT_ERROR_NO_SERVICE:
                return "No mobile signal / SIM not registered on network";
            case 5: // RESULT_ERROR_LIMIT_EXCEEDED
                return "Android SMS limit reached - open the phone and tap 'Always allow' on the SMS warning";
            case 7: // RESULT_ERROR_SHORT_CODE_NOT_ALLOWED
            case 8: // RESULT_ERROR_SHORT_CODE_NEVER_ALLOWED
                return "Short code / premium number not allowed";
            default:
                return "SMS sending failed (Android code " + code + ")";
        }
    }

    private static String describeDeliveryStatus(int status) {
        switch (status) {
            case 0x41: return "Operator: incompatible destination";
            case 0x42: return "Operator: connection rejected by recipient network";
            case 0x43: return "Operator: recipient not obtainable";
            case 0x45: return "Operator: no interworking available";
            case 0x46: return "Operator: SMS validity period expired (recipient phone off / out of coverage too long)";
            case 0x47: return "Operator: deleted by sender";
            case 0x48: return "Operator: deleted by network administration";
            case 0x49: return "Operator: SMS does not exist";
            case 0x60: case 0x61: case 0x62: case 0x63: case 0x64: case 0x65:
                return "Operator gave up delivering (recipient unreachable, code 0x" + Integer.toHexString(status) + ")";
            default:
                return "Operator reported not delivered (code 0x" + Integer.toHexString(status) + ")";
        }
    }
}
