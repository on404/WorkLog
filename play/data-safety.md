# Play Console answers (App content)

## Data safety
| Question | Answer |
|---|---|
| Does your app collect or share any of the required user data types? | **No** |
| Why | Everything stays on the device. No INTERNET permission, no SDK sends data. Data processed only on the device is not "collected" in Play's definition. This includes payslips and their numbers (3.4): kept in the app's private storage, excluded from Android's device backup. The watch app only exchanges status with the user's own paired watch through Google Play services. |
| Is all user data encrypted in transit? | Not applicable (nothing is transmitted) |
| Can users request that data is deleted? | Users delete data in the app, by clearing app storage or uninstalling |

## Permissions declaration: background location (`ACCESS_BACKGROUND_LOCATION`)
Play reviews this permission. You need:
1. **Core feature**: "Automatic check-in and check-out when the user arrives at and leaves their workplace (geofence), opt-in, off by default."
2. **Prominent disclosure**: in the app, before any location permission request (Settings ⚙ → Auto check-in → turn on → "Use your location?" dialog). Its text matches Play's required wording: what is collected (location), that it's used in the background ("even when the app is closed or not in use"), and why.
3. **Video** (YouTube link, under 30 s): open ⚙ → Auto check-in → switch on → disclosure → Continue → permission prompts → "Allow all the time" → status "On · workplace saved", then show the "Checked in automatically" notification.

If Play rejects it, the fallback is to publish without background location: remove `ACCESS_BACKGROUND_LOCATION` from the manifest (then auto check-in works only on Android 6–9, or remove the feature for the Play build).

## Other App content forms
| Form | Answer |
|---|---|
| Privacy policy | URL of `play/privacy-policy.html` (must be public) |
| Ads | No ads |
| App access | All functionality available without login |
| Content rating | Questionnaire: Utility / Productivity, no violence, no user content, no sharing of location with others → rated Everyone / PEGI 3 |
| Target audience | 18+ (adults at work) — avoids the Families policy |
| News app | No |
| Government app | No |
| Financial features | None (the app estimates a tax refund on the device; it doesn't provide financial services, loans or payments) |
| Health | None |
