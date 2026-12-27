package org.omnigateway.sms;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.telephony.SmsManager;
import android.telephony.SubscriptionInfo;
import android.telephony.SubscriptionManager;
import android.util.Log;

import androidx.core.content.ContextCompat;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Smart Dual-SIM Manager with Round-Robin Load Balancing and Carrier Detection.
 */
public class DualSimManager {

    private static final String TAG = "DualSimManager";
    private static final String PREF_NAME = "SmsGatewayPrefs";

    public static final String MODE_DEFAULT = "DEFAULT";
    public static final String MODE_SIM1 = "SIM_1";
    public static final String MODE_SIM2 = "SIM_2";
    public static final String MODE_ROUND_ROBIN = "ROUND_ROBIN";

    private static final AtomicInteger dispatchCounter = new AtomicInteger(0);

    public static class SimCardInfo {
        public final int subscriptionId;
        public final int simSlotIndex;
        public final String carrierName;
        public final String displayName;

        public SimCardInfo(int subscriptionId, int simSlotIndex, String carrierName, String displayName) {
            this.subscriptionId = subscriptionId;
            this.simSlotIndex = simSlotIndex;
            this.carrierName = carrierName;
            this.displayName = displayName;
        }

        @Override
        public String toString() {
            return "SIM " + (simSlotIndex + 1) + " (" + carrierName + ")";
        }
    }

    /**
     * Get list of active SIM cards currently inserted and available in the device.
     */
    public static List<SimCardInfo> getActiveSimCards(Context context) {
        List<SimCardInfo> list = new ArrayList<>();
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP_MR1) {
            return list;
        }

        if (ContextCompat.checkSelfPermission(context, android.Manifest.permission.READ_PHONE_STATE)
                != PackageManager.PERMISSION_GRANTED) {
            return list;
        }

        try {
            SubscriptionManager sm = (SubscriptionManager) context.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE);
            if (sm != null) {
                List<SubscriptionInfo> subList = sm.getActiveSubscriptionInfoList();
                if (subList != null) {
                    for (SubscriptionInfo info : subList) {
                        String carrier = info.getCarrierName() != null ? info.getCarrierName().toString() : "Unknown";
                        String display = info.getDisplayName() != null ? info.getDisplayName().toString() : ("SIM " + (info.getSimSlotIndex() + 1));
                        list.add(new SimCardInfo(info.getSubscriptionId(), info.getSimSlotIndex(), carrier, display));
                    }
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "Error fetching active SIM cards: " + e.getMessage());
        }

        return list;
    }

    /**
     * Resolve the target SmsManager based on specific slot or user preference.
     * @param specificSlot 1 for SIM 1, 2 for SIM 2, or null for user preference.
     */
    public static SmsManager resolveSmsManager(Context context, Integer specificSlot) {
        List<SimCardInfo> sims = getActiveSimCards(context);
        if (sims.isEmpty()) {
            return getDefaultSystemSmsManager(context);
        }

        int targetSubId = SubscriptionManager.INVALID_SUBSCRIPTION_ID;

        if (specificSlot != null) {
            if (specificSlot == 1 && !sims.isEmpty()) {
                targetSubId = sims.get(0).subscriptionId;
            } else if (specificSlot == 2 && sims.size() > 1) {
                targetSubId = sims.get(1).subscriptionId;
            } else if (specificSlot == 2 && !sims.isEmpty()) {
                targetSubId = sims.get(0).subscriptionId; // Fallback to SIM 1 if only 1 SIM present
            }
        }

        if (targetSubId == SubscriptionManager.INVALID_SUBSCRIPTION_ID) {
            return resolveSmsManager(context);
        }

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                SmsManager base = context.getSystemService(SmsManager.class);
                if (base != null) {
                    return base.createForSubscriptionId(targetSubId);
                }
            }
            return SmsManager.getSmsManagerForSubscriptionId(targetSubId);
        } catch (Exception e) {
            Log.w(TAG, "Failed to create SmsManager for subscription " + targetSubId + ", falling back to default: " + e.getMessage());
        }

        return getDefaultSystemSmsManager(context);
    }

    /**
     * Resolve the target SmsManager based on user preference (SIM 1, SIM 2, Round-Robin, or Default).
     */
    public static SmsManager resolveSmsManager(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
        String mode = prefs.getString("sim_selection_mode", MODE_ROUND_ROBIN);

        List<SimCardInfo> sims = getActiveSimCards(context);
        if (sims.isEmpty()) {
            return getDefaultSystemSmsManager(context);
        }

        int targetSubId = SubscriptionManager.INVALID_SUBSCRIPTION_ID;

        if (MODE_SIM1.equals(mode)) {
            targetSubId = sims.get(0).subscriptionId;
        } else if (MODE_SIM2.equals(mode)) {
            targetSubId = sims.size() > 1 ? sims.get(1).subscriptionId : sims.get(0).subscriptionId;
        } else if (MODE_ROUND_ROBIN.equals(mode)) {
            int index = Math.abs(dispatchCounter.getAndIncrement() % sims.size());
            targetSubId = sims.get(index).subscriptionId;
            Log.d(TAG, "Round-Robin selected SIM slot: " + (sims.get(index).simSlotIndex + 1) + " (" + sims.get(index).carrierName + ")");
        }

        if (targetSubId != SubscriptionManager.INVALID_SUBSCRIPTION_ID) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    SmsManager base = context.getSystemService(SmsManager.class);
                    if (base != null) {
                        return base.createForSubscriptionId(targetSubId);
                    }
                }
                return SmsManager.getSmsManagerForSubscriptionId(targetSubId);
            } catch (Exception e) {
                Log.w(TAG, "Failed to create SmsManager for subscription " + targetSubId + ", falling back to default: " + e.getMessage());
            }
        }

        return getDefaultSystemSmsManager(context);
    }

    private static SmsManager getDefaultSystemSmsManager(Context context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            SmsManager base = context.getSystemService(SmsManager.class);
            if (base != null) return base;
        }
        return SmsManager.getDefault();
    }
}
