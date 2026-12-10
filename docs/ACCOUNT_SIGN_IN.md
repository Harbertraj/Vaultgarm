# One-tap sign-in for Google Drive and Dropbox

Google and Dropbox do not let an app take a user's e-mail and password. The user signs in on the provider's
own page (Google's accepts an e-mail address or phone number and password) (and 2-step verification), then allows access.
TDrive never sees the password.

To avoid asking every user for a client ID, register TDrive once and build the keys in. Put them in `local.properties`
(not committed, like the Telegram keys):

```
GOOGLE_CLIENT_ID=...
GOOGLE_CLIENT_SECRET=...
DROPBOX_APP_KEY=...
```

With a key set, "Network & cloud > + > that provider" shows only a **Sign in** button. Without it, the old screen that asks
for a client ID is shown, so nothing breaks.

## Google (Drive and Google Photos)
1. console.cloud.google.com: create a project and enable **Google Drive API** and **Google Photos Picker API**.
2. OAuth consent screen: External. Add the scopes `https://www.googleapis.com/auth/drive` and
   `https://www.googleapis.com/auth/photospicker.mediaitems.readonly`.
3. While the app is in *Testing*, add every Gmail address that will sign in as a test user, and note that Google expires
   the sign-in after 7 days. Choose **Publish app** to stop that. An unverified app shows a warning and is limited to
   100 users; `drive` is a restricted scope, so a public release needs Google's verification.
4. Credentials > Create credentials > OAuth client ID > **Desktop app**. Copy the ID and secret into `local.properties`.

## Dropbox
1. dropbox.com/developers/apps: Scoped access, Full Dropbox.
2. Permissions: files.metadata.read, files.metadata.write, files.content.read, files.content.write.
3. Redirect URI: `http://localhost:53682/`. Copy the App key into `DROPBOX_APP_KEY`.
