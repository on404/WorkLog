# Android Auto

The app has a screen for the car: an **At work** switch, a **Break** switch, today's goal and the week
(`CarScreen.kt`, built with Google's Car App Library).

## Who sees it

Android Auto runs this kind of app **only when it was installed from Google Play**. With the APK from GitHub the
screen doesn't show up, and Android Auto's "Unknown sources" switch doesn't change that: Google says it isn't for apps
built with the Car App Library ([testing apps for cars](https://developer.android.com/training/cars/testing#unknown-sources)).

## Using it in your own car

You need a Google Play developer account.

1. In the Play Console, create the app and open **Testing → Internal testing**.
2. Under **Advanced settings → Form factors**, add **Android Auto**.
3. Upload `WorkLog.aab` from the latest release and add your own Google account as a tester.
4. Uninstall the GitHub version if Play asks for it (save a backup first), then install from the test link.
5. Connect the phone to the car. If Work Log isn't there, turn it on in Android Auto → **Customize launcher**.

## Before a public release with Android Auto

- Google reviews car apps separately, and only takes some kinds: navigation, points of interest, internet of things,
  weather, media, messaging and calls. A work log is none of these. It is declared as "internet of things", the closest
  one, so **Google may say no**.
- To be safe, publish the phone app without the Android Auto form factor and without the `WorkLogCarService` part of the
  manifest, and keep the car screen on the internal test track.

## Widgets in the car

Google announced phone widgets on Android Auto in 2026, first for Android 17. When your phone gets that, Work Log's
widgets can be picked in Android Auto's settings, also with the APK from GitHub. This couldn't be tested yet.
