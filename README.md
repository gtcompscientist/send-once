# Send Once

An Android app (11 and up) that takes anything from the share sheet, shares it again to a
destination you set up, and deletes the file afterwards.

## Destinations

| Type | What it does |
| --- | --- |
| Email | Opens your email app with the file attached, addressed to one or more fixed addresses (or none) |
| App | Goes straight to any app in the share sheet |
| Contact or chat | Goes straight to another app's own share shortcut, such as a chat |

Your destinations appear in the direct share row of the Android share sheet: tap one and there is
no second question. Android decides which apps get a place in that row and in what order. If yours
is not there, tap **Send Once** and pick the destination from its list, or choose **Other app…**
for the normal share sheet.

### Importing contacts and chats

Android shows other apps' share shortcuts only to the default home app. **Add destination >
Contact or chat in an app** therefore makes Send Once the home app while you pick, and stops being
one when you tap Done. If you have more than one home app, Android may ask which to go back to.

An app can remove or change its shortcuts at any time. If one stops working, import it again.

## What gets deleted

- **The temporary copy**, always. Android does not say when a receiving app has finished with a
  file, so the copy is deleted once it has not been read for 15 minutes (adjustable). Clean-up runs
  about every 15 minutes, so it can take a little longer. Copies nobody reads go after a day.
- **The original**, if it is a photo, video or audio file on the device. Android asks you to
  confirm when you come back from the app you sent with. In the settings you can choose the trash
  instead, or keep originals.

Android gives apps no way to delete other shared originals, such as PDFs from a file manager, so
those stay where they are and Send Once says so.

The app cannot tell whether you pressed send in the other app, only that you came back.

## Building

Needs JDK 17 or newer and the Android SDK (platform 36).

    ./gradlew assembleDebug        # app/build/outputs/apk/debug/app-debug.apk
    ./gradlew testDebugUnitTest
