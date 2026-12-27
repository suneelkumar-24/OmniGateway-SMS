# Help improve OmniGateway SMS

Everyone is welcome, and small changes help too. You do not need to ask before you start on something small.

## Ways to help

- **Add your country's SMS limits.** No Android knowledge needed, see below.
- **Add a server example** for another language or framework, such as Python, Laravel, Django, Go or .NET.
- **Translate the app** into your language.
- **Test it on your phone** and tell us the brand, Android version and country.
- **Fix a bug or add a feature.** For something big, open an issue first so nobody does the same work twice.

## Make your first change

1. Fork the repository and make a branch from `main`.
2. Open the folder in Android Studio, or use the command line with JDK 17 and the Android SDK (platform 34).
3. Make one focused change.
4. Run the checks. The first run downloads some files and can take several minutes.
   ```bash
   ./gradlew assembleDebug testDebugUnitTest
   ```
5. Open a pull request that says what changed and how you tested it. The same checks run there automatically.

## Where things are

Java files are in `app/src/main/java/org/omnigateway/sms/`.

| You want to change | Look in |
|---|---|
| Screens | `MainActivity.java` and `app/src/main/res/layout/` |
| Getting and sending SMS | `SmsGatewayService.java` |
| Reports to the server | `ReportUploader.java` |
| Login methods | `PortalHttp.java` |
| Phone numbers | `PhoneFormat.java` |
| SMS limits | `RateLimitManager.java` and `app/src/main/assets/country_limits.json` |
| SIM choice | `DualSimManager.java` |
| Excel sending and `{name}` | `OfflineCampaignManager.java`, `SpreadsheetColumnAParser.java`, `MessageTemplate.java` |
| Servers and the QR setup page | `examples/` |
| Tests | `app/src/test/` |

## Add a country

Add your two-letter country code to `app/src/main/assets/country_limits.json`, in the same form as the entries already there. In the pull request, link to the official rule from your telecom authority or SIM company.

## Add a server example

Make a folder in `examples/`. It should follow the two requests in the README, refuse a wrong token, never hand the same SMS to two phones, and show the setup QR code. You can reuse `setup.html` and `qrcode.js`.

## Rules

- **No secrets.** Never commit keystores, passwords, tokens, `.env` files or real phone numbers.
- **No ties to one company.** No fixed server addresses, tracking or branding.
- **Work for every country.** Do not fix number formats, languages or rules to one country.
- **Keep the limits.** Changes that help people send spam or avoid SMS limits are not accepted.
- **No extra permissions**, such as reading SMS, without a clear reason.
- **Android 5.0 (API 21) and newer** must keep working.
- **Be kind.** Discuss the work, not the person.

Your contribution is shared under the project's [MIT License](LICENSE).
