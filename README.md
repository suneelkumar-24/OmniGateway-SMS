# OmniGateway SMS

Turn an Android phone into an SMS gateway for your own website or app. Your server hands the phone an SMS, the phone sends it from your SIM, and your server gets the result. You can also send from an Excel file with no internet.

Free, open source, and not tied to any company or server. It works with any backend that can answer a web request.

| Home | Connect | Excel | History | Settings |
|---|---|---|---|---|
| ![Home](docs/images/light-1.png) | ![Connect](docs/images/light-2.png) | ![Excel](docs/images/light-3.png) | ![History](docs/images/light-4.png) | ![Settings](docs/images/light-5.png) |

## Before you use it: the rules

- **You must follow the law.** You are responsible for the telecom, anti-spam and privacy laws of your country, and for the terms of your SIM company. Many SIM plans do not allow automatic or bulk SMS.
- **Only message people who agreed to it.** Use it for order updates, reminders, codes and alerts. Do not use it for spam, scams or harassment.
- **Google Play.** Google Play limits which apps may use the `SEND_SMS` permission, and a gateway like this may not be accepted. Install the APK directly, or through your company's device management.
- **No warranty.** The authors are not responsible for blocked SIMs, SMS charges, lost messages or misuse. See the [MIT License](LICENSE).

## What it does

- **Any server:** paste a URL, or scan a QR code that fills in everything.
- **Three login methods:** `X-Gateway-Token`, `Authorization: Bearer` or `X-API-Key`.
- **Every country:** local numbers are changed to international format for the country of your SIM, or one you choose.
- **SMS limits per country:** three time windows, always on, and you can change them.
- **SIM 1, SIM 2 or both:** choose which SIM sends, or share SMS between both.
- **Excel and CSV:** personal messages such as `Hello {name}, your order is ready for pickup.`
- **Delivery reports:** results are kept on the phone when the internet is down and sent later.
- **Runs in the background:** starts again after a phone restart.

## Quick start

Install the app, scan one QR code, and it works. There is no URL or token to type.

**1. Install the app** on the phone that has the SIM, open it, and allow SMS and Phone. Download the APK from [Releases](https://github.com/suneelkumar-24/OmniGateway-SMS/releases). It is a test version for now, so please tell us how it works on your phone. You can also build it yourself (see below).

**2. Put a server online.** Choose one:

- **PHP hosting (PHP 8 with SQLite):** upload the [`examples/php`](examples/php) folder to your site, for example as `sms`. Then open `https://example.com/sms/setup.php`.
- **Node.js:** run `node server.js` inside [`examples/node`](examples/node), then open the link it prints. On a real domain, start it with `PUBLIC_URL=https://example.com`.

**3. Scan the QR code** with **Scan QR to set up** in the app, and tap **Connect**. The page says when the phone is connected.

The server makes its own secret token. The app takes the country and starting SMS limits from your SIM. You can change everything later in **Settings**.

> Open the PHP setup page right after you upload it. The first browser to open it becomes the owner, and all others are refused. To start again, delete `sms-gateway-config.php` on the server, then scan the new code.

To queue an SMS from your PHP code:

```php
require 'sms/sms-gateway.php';
queue_sms('+447700900123', 'Your order is ready');
```

With the Node.js example (your token is in `.sms-gateway-token`). This example keeps its list in memory, so waiting SMS are lost if it restarts:

```bash
curl -X POST https://example.com/send \
  -H "X-Gateway-Token: YOUR_TOKEN" -H "Content-Type: application/json" \
  -d '{"to": "+447700900123", "message": "Your order is ready"}'
```

## Connect your own backend

You need one URL that answers two kinds of request. The app uses exactly the URL you enter. It does not add paths and does not follow redirects.

### 1. The phone asks for an SMS: `GET your-url`

When there is an SMS to send:

```json
{
  "has_job": true,
  "job": { "id": 101, "recipient": "+447700900123", "message": "Hello" }
}
```

When there is nothing to send:

```json
{ "has_job": false }
```

- `id` can be a number or text, such as a UUID. The report uses the same `id`.
- `safe_delay_seconds` in `job` is optional. It sets the wait after this SMS.
- The phone also sends its state in the URL: `device_id`, `device_name`, `model`, `battery`, `charging`, `sim_ready`, `pending_reports`, `app_version` and its limits.
- `test=1` means someone tapped **Test connection**. Do not return a real SMS.
- The phone does not ask while it is waiting for an SMS limit, so a quiet phone is not always offline.

### 2. The phone reports the result: `POST your-url`

```json
{
  "job_id": 101,
  "status": "sent",
  "device_id": "DEV-1234ABCD",
  "device_name": "Office phone"
}
```

| Status | Meaning |
|---|---|
| `sent` | The SIM company accepted the SMS |
| `failed` | It was not sent. `error` says why |
| `unknown` | The SIM did not answer. It may still go out, so do not send it again automatically |
| `delivered` | It reached the other phone |
| `undelivered` | The SIM company could not deliver it |

One SMS can get two reports: first `sent`, later `delivered` or `undelivered`. Not every SIM company sends delivery reports.

### Set up with a QR code

Both examples already do this. In your own backend, make a QR code from this JSON on your admin page. Do not paste your token into an online QR website.

```json
{
  "server_url": "https://example.com/sms-gateway",
  "token": "YOUR_TOKEN",
  "auth_type": "gateway",
  "device_name": "Office phone",
  "country": "GB"
}
```

`auth_type` is `gateway`, `bearer` or `api_key`. Only `server_url` is required. You can also set `window1_mins`, `window1_limit`, `window2_hours`, `window2_limit`, `window3_hours`, `window3_limit` and `delay_seconds`.

### Keep it safe

- Use HTTPS. With plain HTTP, others on the network can read the token and the messages.
- Keep the token on the server only, and refuse requests without it (HTTP 401).
- Mark an SMS as taken before you return it, so two phones never send the same one. Both examples do this.

## Send from Excel

Use `.xlsx`, `.csv` or `.txt`, with phone numbers in **column A**. Other columns can hold anything you want in the message:

| phone | name | order |
|---|---|---|
| +447700900123 | Sara | A-101 |
| +12025550123 | Ali | A-102 |

Write `{name}` or `{order}` in the message, and each person gets their own details. The app shows the first SMS before you send, and warns you if a column is missing. Tap **Save a sample file** in the app to start from a working file.

## Countries and SMS limits

Every country has its own rules. When you choose a country, the app fills in starting limits from [`country_limits.json`](app/src/main/assets/country_limits.json). Countries without an entry get careful general numbers.

**These numbers are suggestions, not legal advice.** Check the rules of your telecom authority and your SIM plan, then change them in **Settings**. The limits count SMS from the whole phone, both SIMs together.

Know the official rule for your country? Please add it with a link to the source.

## Keep it running

Tap **Allow background use** on the Home screen. On Vivo, Oppo, Xiaomi, Realme and Tecno phones, also turn on **Autostart** for the app in the phone's settings. Keep the phone charging.

## Build it

You need JDK 17 and the Android SDK (platform 34).

```bash
./gradlew assembleDebug        # app/build/outputs/apk/debug/app-debug.apk
./gradlew testDebugUnitTest    # run the tests
```

For a signed release, copy `keystore.properties.example` to `keystore.properties`, fill in your own keystore, and run `./gradlew assembleRelease`. That file is ignored by git. Never commit a keystore or its password.

Making your own version? Change `applicationId` in `app/build.gradle` so both apps can be installed on one phone.

## Help improve it

Bug reports, translations and country limits are welcome. See [CONTRIBUTING.md](CONTRIBUTING.md). For security problems, see [SECURITY.md](SECURITY.md).

## License

[MIT](LICENSE)
