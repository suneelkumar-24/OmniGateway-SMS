package org.omnigateway.sms;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

@RunWith(RobolectricTestRunner.class)
public class FormattingTest {
    private final Context context = RuntimeEnvironment.getApplication();

    @Test
    public void localNumbersBecomeInternationalForEachCountry() {
        assertEquals("+923001234567", PhoneFormat.forSending("03001234567", "PK"));
        assertEquals("+923001234567", PhoneFormat.forSending("3001234567", "PK"));
        assertEquals("+923001234567", PhoneFormat.forSending("923001234567", "PK"));
        assertEquals("+447400123456", PhoneFormat.forSending("07400 123456", "GB"));
        assertEquals("+13052345678", PhoneFormat.forSending("(305) 234-5678", "US"));
        assertEquals("+919123456789", PhoneFormat.forSending("9123456789", "IN"));
        assertEquals("+6581234567", PhoneFormat.forSending("81234567", "SG"));
    }

    @Test
    public void internationalNumbersAndShortCodesAreKept() {
        assertEquals("+447400123456", PhoneFormat.forSending("+44 7400 123456", "PK"));
        assertEquals("8080", PhoneFormat.forSending("8080", "US"));
    }

    @Test
    public void messageFieldsAreFilledFromTheRow() {
        Map<String, String> row = new HashMap<>();
        row.put("name", "Sara $1");
        row.put("order no", "A-101");
        row.put("نام", "سارہ");
        assertEquals("Hello Sara $1, order A-101 is ready",
                MessageTemplate.fill("Hello {name}, order {Order_No} is ready", row));
        assertEquals("Sara $1 Sara $1", MessageTemplate.fill("{{ name }} {$name}", row));
        assertEquals("سارہ", MessageTemplate.fill("{نام}", row));
        assertEquals(Collections.singleton("city"), MessageTemplate.unknownFields("{name} {city}", Arrays.asList("name")));
        assertTrue(MessageTemplate.hasBlank("{city}", row));
        assertFalse(MessageTemplate.hasBlank("{name}", row));
    }

    @Test
    public void csvColumnsReachTheMessage() throws Exception {
        String csv = "Phone,Name\n+447400123456,Sara\n+12025550123,Ali\n";
        SpreadsheetColumnAParser.ParseResult result = SpreadsheetColumnAParser.parse(
                new ByteArrayInputStream(csv.getBytes(StandardCharsets.UTF_8)), "people.csv");
        assertEquals(2, result.rows.size());
        assertEquals("Hello Sara, your order is ready for pickup.",
                MessageTemplate.fill("Hello {name}, your order is ready for pickup.", result.rows.get(0).data));
    }

    @Test
    public void limitsDependOnTheCountry() {
        assertEquals(700, CountryLimits.forCountry(context, "PK").perDay);
        assertTrue(CountryLimits.forCountry(context, "PK").specific);
        assertEquals(400, CountryLimits.forCountry(context, "GB").perDay);
        assertFalse(CountryLimits.forCountry(context, "GB").specific);
    }

    @Test
    public void anyKindOfServerIdComesBackUnchanged() {
        for (String id : new String[]{"101", "\"940af9d7-b49b-4899\"", "987654321012345", "\"7\""}) {
            JsonObject report = new JsonObject();
            report.addProperty("job_id", JobIds.toLocal(context, JsonParser.parseString(id)));
            JobIds.restore(context, report);
            assertEquals(id, report.get("job_id").toString());
        }
        assertTrue(JobIds.isOffline(JobIds.newOfflineId()));
    }

    @Test
    public void connectionTestExplainsTheProblem() {
        assertNull(MainActivity.describeTestResult(200, null, "{\"has_job\":false}"));
        assertTrue(MainActivity.describeTestResult(401, null, "").contains("token"));
        assertTrue(MainActivity.describeTestResult(301, "https://a.example/x", "").contains("https://a.example/x"));
        assertTrue(MainActivity.describeTestResult(200, null, "<html>").contains("JSON"));
    }
}
