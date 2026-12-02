# Publishing Work Log on Google Play

What is ready in this folder: the signed app bundle (`WorkLog-3.0.aab`, from the release), the store texts in English and Hebrew, the icon and feature graphic, screenshots, the privacy policy and the answers for the Play Console forms. The steps below need your own Google account, so only you can do them.

## Your app's identity
| | |
|---|---|
| Package name | `io.github.on404.worklog` |
| Signing certificate SHA-256 | `AA:A7:0E:CD:54:D6:84:CA:D5:D6:3C:1C:0A:36:F5:FA:23:32:E1:D5:52:7E:79:2B:91:69:95:90:20:BE:31:C9` |
| Version | 3.0 (code 11), target Android 17 (API 37), works from Android 6.0 (API 23) |

The bundle is signed with the same key as the APKs you already installed. In Play this key becomes your **upload key**; Play App Signing then signs what users download.

## 1. Create the developer account (once)
1. Go to play.google.com/console and sign up ($25 one-time fee).
2. Choose **Personal** (just you) or **Organization** (a company; needs a D-U-N-S number).
3. Complete **identity verification** (ID document, contact details, phone). This is also Android **developer verification**: apps on Play are registered for it automatically.

New personal accounts must run a **closed test with at least 12 testers for 14 days in a row** before they can publish to everyone. Organization accounts don't have this step.

## 2. Create the app
1. Play Console → **Create app** → name "Work Log – Hours Tracker", default language English (United States), App, Free.
2. **Store presence → Main store listing**: paste from `listing-en.md`. Add a Hebrew translation with `listing-he.md`.
3. Graphics: `graphics/icon-512.png`, `graphics/feature-graphic-1024x500.png`, and 2–8 phone screenshots (`screenshots/`).

## 3. App content (Policy → App content)
Use `data-safety.md`: privacy policy URL, ads (none), app access, content rating, target audience (18+), data safety (no data collected).

**Background location** needs the permissions declaration with a short video — see `data-safety.md`. Review for this takes longer. If you'd rather publish quickly, tell me and I'll make a Play build without background location.

## 4. Privacy policy URL
Play needs a public web address. Host `privacy-policy.html` anywhere public, for example a public GitHub Gist, Google Sites, or by sharing the published privacy-policy page publicly (https://claude.ai/artifact/B6rNxaCy2ZS5HBZetxZmc6). Put your email in it first.

## 5. Upload and test
1. **Testing → Closed testing → Create track** → upload `WorkLog-3.0.aab`.
2. Accept **Play App Signing** when asked (recommended).
3. Add at least 12 testers (email list or Google Group), roll out, share the opt-in link, and keep them in for 14 days.
4. After 14 days: **Apply for production**, answer the questions, then **Production → Create release** with the same bundle.

## 6. Sideloaded APKs (outside Play)
From 2026 certified Android phones in Brazil, Indonesia, Singapore and Thailand only install apps from verified developers, and this goes worldwide in 2027. After step 1, register the package name and certificate above in Play Console → **Android developer verification** (or in the Android Developer Console if you only share APKs) so the GitHub APKs keep installing everywhere.
