# Privacy policy

Clementine Remote controls the Clementine music player over your local network. It has no
analytics, advertising or tracking, and it doesn't send anything to us. The one service it uses
beyond your Clementine is the push service described below, which you can turn off.

- **Local network.** The app connects to the Clementine you choose, found on your local network or
  by its address.
- **Background updates.** While the phone is charging, the app connects to the last Clementine
  you used to update the music you keep on the phone. You can turn this off in Settings, with
  *Update kept music in the background*.
- **Pushes.** With the same setting on, a Clementine you've paired with can wake the app when you
  change there what the phone keeps. That goes through a push service: a UnifiedPush app, if you
  have one on the phone, or otherwise Google's, in the version from Google Play. With more than one
  of these on the phone, you can choose which in Settings, with *Push service*. The service gives
  the app an address, which the app gives to that Clementine, and Clementine sends its pushes
  straight there. Only the phone can read what a push says, which is just that there's something to
  collect: it says nothing about your music. Google's service gives the app an identifier of its own
  for this, and knows when pushes come. Turning the setting off ends it.
- **Storage.** The app keeps the address of your Clementine and its settings on your device.
  Songs you download from Clementine are saved in the download folder you choose, which is the
  app's own Music folder unless you change it.
- **Phone state.** If you allow it, the app notices incoming and outgoing calls so it can
  lower or pause Clementine's volume. Call information is used on the device and is never
  stored or sent anywhere.
- **Camera.** If you allow it, the app uses the camera to scan the pairing code Clementine
  shows. It only reads the code in the picture, on the device; pictures aren't kept or sent
  anywhere.
- **Notifications** show playback controls and download progress.
- **Other apps.** Automation apps such as Tasker can use the app as a plugin, to control
  Clementine through it. They can only do that if you set them up to.
- **Links** in the About screen open in your browser.
- **Crash reports.** The app doesn't send crash reports itself. If you've let Android share
  usage and diagnostics data with Google, Google Play tells us when the app crashes, with the
  code it was running and the device's model and Android version, but nothing that identifies
  you.

Apart from that, nothing leaves your device except the commands and requests sent to your own
Clementine.

Questions: open an issue at https://github.com/clementine-player/Android-Remote/issues
