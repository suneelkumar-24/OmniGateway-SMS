package org.omnigateway.sms;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import android.Manifest;
import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.telephony.SmsManager;
import android.telephony.SubscriptionInfo;
import android.telephony.SubscriptionManager;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.shadows.ShadowSmsManager;
import org.robolectric.shadows.ShadowSubscriptionManager.SubscriptionInfoBuilder;

import java.util.List;
import java.util.concurrent.TimeUnit;

import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;

/** The whole trip: server gives an SMS, the phone sends it, the server gets the report. */
@RunWith(RobolectricTestRunner.class)
public class GatewayFlowTest {

    @Test
    public void serverJobIsSentAndReportedBack() throws Exception {
        Application app = RuntimeEnvironment.getApplication();
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.SEND_SMS, Manifest.permission.READ_PHONE_STATE);
        Shadows.shadowOf(app.getSystemService(SubscriptionManager.class)).setActiveSubscriptionInfos(sim(11, 0), sim(22, 1));

        try (MockWebServer server = new MockWebServer()) {
            server.setDispatcher(new Dispatcher() {
                private boolean given = false;

                @Override
                public synchronized MockResponse dispatch(RecordedRequest request) {
                    if ("POST".equals(request.getMethod())) return new MockResponse().setBody("{}");
                    if (given) return new MockResponse().setBody("{\"has_job\":false}");
                    given = true;
                    return new MockResponse().setBody("{\"has_job\":true,\"job\":{\"id\":\"abc-1\","
                            + "\"recipient\":\"07400123456\",\"message\":\"Hello\"}}");
                }
            });
            server.start();
            app.getSharedPreferences("SmsGatewayPrefs", Context.MODE_PRIVATE).edit()
                    .putString("server_url", server.url("/sms").toString())
                    .putString("token", "dummy")
                    .putString(PortalHttp.PREF_AUTH, PortalHttp.AUTH_BEARER)
                    .putString(PhoneFormat.PREF_COUNTRY, "GB")
                    .putString("sim_selection_mode", DualSimManager.MODE_SIM2)
                    .putInt("delay_seconds", 1)
                    .commit();

            ServiceController<SmsGatewayService> service =
                    Robolectric.buildService(SmsGatewayService.class, new Intent(app, SmsGatewayService.class)).create().startCommand(0, 1);
            try {
                RecordedRequest poll = server.takeRequest(10, TimeUnit.SECONDS);
                assertNotNull(poll);
                assertEquals("Bearer dummy", poll.getHeader("Authorization"));
                assertFalse("token must not be in the URL", poll.getPath().contains("dummy"));

                ShadowSmsManager.TextSmsParams sms = null;
                for (int i = 0; i < 100 && sms == null; i++) {
                    Thread.sleep(100);
                    sms = lastSms(app, service.get(), 22);
                }
                List<SmsLogItem> log = LocalLogManager.getLogs(app);
                assertNotNull("SMS was not sent: " + (log.isEmpty() ? "no log" : log.get(0).error), sms);
                assertEquals("+447400123456", sms.getDestinationAddress());
                assertEquals("Hello", sms.getText());
                assertNull("SIM 1 must not send when SIM 2 is chosen", lastSms(app, service.get(), 11));

                sms.getSentIntent().send(Activity.RESULT_OK);
                JsonObject report = null;
                for (int i = 0; i < 50 && report == null; i++) {
                    Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
                    RecordedRequest request = server.takeRequest(200, TimeUnit.MILLISECONDS);
                    if (request != null && "POST".equals(request.getMethod())) {
                        report = JsonParser.parseString(request.getBody().readUtf8()).getAsJsonObject();
                    }
                }
                assertNotNull("No report reached the server", report);
                assertEquals("abc-1", report.get("job_id").getAsString());
                assertEquals("sent", report.get("status").getAsString());
                assertNull(report.get("error"));
            } finally {
                app.getSharedPreferences("SmsGatewayPrefs", Context.MODE_PRIVATE).edit().putBoolean("user_stopped", true).commit();
                service.destroy();
            }
        }
    }

    private static SubscriptionInfo sim(int id, int slot) {
        return SubscriptionInfoBuilder.newBuilder().setId(id).setSimSlotIndex(slot)
                .setCarrierName("SIM " + (slot + 1)).setDisplayName("SIM " + (slot + 1)).buildSubscriptionInfo();
    }

    /** SMS managers are kept per context, so look at both the app and the service. */
    private static ShadowSmsManager.TextSmsParams lastSms(Context app, Context service, int simId) {
        for (Context context : new Context[]{app, service}) {
            SmsManager manager = context.getSystemService(SmsManager.class).createForSubscriptionId(simId);
            ShadowSmsManager.TextSmsParams sms = Shadows.shadowOf(manager).getLastSentTextMessageParams();
            if (sms != null) return sms;
        }
        return null;
    }
}
