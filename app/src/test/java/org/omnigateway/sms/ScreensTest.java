package org.omnigateway.sms;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.Manifest;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.net.Uri;
import android.view.View;
import android.widget.TextView;

import com.google.android.material.bottomnavigation.BottomNavigationView;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;

/** Opens every tab in light and dark. Set SCREENSHOT_DIR to also save pictures of them. */
@RunWith(RobolectricTestRunner.class)
public class ScreensTest {

    @Test
    @Config(qualifiers = "w400dp-h860dp-xhdpi")
    public void lightScreens() throws Exception {
        openEveryTab("light");
    }

    @Test
    @Config(qualifiers = "w400dp-h860dp-night-xhdpi")
    public void darkScreens() throws Exception {
        openEveryTab("dark");
    }

    @Test
    public void newQrCodeAsksFirstAndNeverReusesTheOldToken() {
        Shadows.shadowOf(RuntimeEnvironment.getApplication())
                .grantPermissions(Manifest.permission.SEND_SMS, Manifest.permission.READ_PHONE_STATE);
        android.content.SharedPreferences prefs = RuntimeEnvironment.getApplication()
                .getSharedPreferences("SmsGatewayPrefs", Context.MODE_PRIVATE);
        prefs.edit().putString("server_url", "https://old.example/sms").putString("token", "old").commit();
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();

        activity.handleQrScanResult("{\"server_url\":\"http://127.0.0.1:9/sms\"}");
        assertEquals("https://old.example/sms", prefs.getString("server_url", ""));

        androidx.appcompat.app.AlertDialog dialog =
                (androidx.appcompat.app.AlertDialog) org.robolectric.shadows.ShadowDialog.getLatestDialog();
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick();
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        assertEquals("http://127.0.0.1:9/sms", prefs.getString("server_url", ""));
        assertEquals("", prefs.getString("token", "?"));
    }

    private void openEveryTab(String name) throws Exception {
        Context app = RuntimeEnvironment.getApplication();
        Shadows.shadowOf(RuntimeEnvironment.getApplication())
                .grantPermissions(Manifest.permission.SEND_SMS, Manifest.permission.READ_PHONE_STATE);
        app.getSharedPreferences("SmsGatewayPrefs", Context.MODE_PRIVATE).edit()
                .putString(PhoneFormat.PREF_COUNTRY, "GB")
                .putString("device_name", "Office phone")
                .commit();
        LocalLogManager.addLog(app, new SmsLogItem(1, "+12025550123", "Hello Ali, your order is ready.", false,
                "No mobile signal / SIM not registered on network", "10:41 AM"));
        LocalLogManager.addLog(app, new SmsLogItem(2, "+447400123456", "Hello Sara, your order is ready.", true, null, "10:42 AM"));

        Uri file = Uri.parse("content://test/customers.csv");
        Shadows.shadowOf(app.getContentResolver()).registerInputStream(file,
                new ByteArrayInputStream("phone,name,order\n+447400123456,Sara,A-101\n+12025550123,Ali,A-102\n".getBytes("UTF-8")));

        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        activity.loadCampaignFile(file);
        TextView message = activity.findViewById(R.id.etCampaignMessage);
        message.setText("Hello {name}, your order is ready for pickup.");
        assertTrue(((TextView) activity.findViewById(R.id.tvMessagePreview)).getText().toString()
                .contains("Hello Sara, your order is ready for pickup."));

        BottomNavigationView nav = activity.findViewById(R.id.bottomNav);
        int[] tabs = {R.id.nav_home, R.id.nav_connect, R.id.nav_bulk, R.id.nav_history, R.id.nav_settings};
        int[] pages = {R.id.pageHome, R.id.pageConnect, R.id.pageBulk, R.id.pageHistory, R.id.pageSettings};
        for (int i = 0; i < tabs.length; i++) {
            nav.setSelectedItemId(tabs[i]);
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            for (int j = 0; j < pages.length; j++) {
                assertEquals(i == j ? View.VISIBLE : View.GONE, activity.findViewById(pages[j]).getVisibility());
            }
            save(activity.findViewById(android.R.id.content), name + "-" + (i + 1));
        }
    }

    private static void save(View view, String name) throws Exception {
        String dir = System.getProperty("screenshots", "");
        if (dir.isEmpty()) return;
        Bitmap bitmap = Bitmap.createBitmap(view.getWidth(), view.getHeight(), Bitmap.Config.ARGB_8888);
        view.getRootView().draw(new Canvas(bitmap));
        new File(dir).mkdirs();
        try (FileOutputStream out = new FileOutputStream(new File(dir, name + ".png"))) {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
        }
    }
}
