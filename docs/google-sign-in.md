# Connect YouTube to Lucy

Google only lets an app read a YouTube account if the app is registered. Because Lucy is your own app, you register it once, for free, with the same Google account you use for YouTube.

1. Open Google's [quick setup guide](https://support.google.com/cloud/answer/15544987) and follow its link to the **Personal mode onboarding page**. Sign in with the account you use for YouTube. Personal mode only lets that one account in, and needs no review by Google.
2. Choose **Android** as the application type and enter:
   - Package name: `app.lucy`
   - SHA-1 fingerprint: `C0:FE:BA:C0:B8:83:8F:14:BA:DB:F6:DF:B8:DE:5B:55:3C:07:98:BC`
3. In the same project, open [YouTube Data API v3](https://console.cloud.google.com/apis/library/youtube.googleapis.com) and press **Enable**.
4. In Lucy, open **Sync**, tap **Connect YouTube** under Connections, and choose the account. Google can take from five minutes to a few hours to accept a new registration.

There is no key or secret to copy into Lucy. The fingerprint is public and belongs to the signing key of the official `lucy.apk`. A build signed with another key needs its own fingerprint here, which `keytool -list -v -keystore your.keystore` prints.

## What Lucy reads

- Access is read-only: likes, subscriptions and the newest uploads of the channels you follow. Lucy can't change anything in your account.
- YouTube does not share its own recommendations with other apps. Lucy makes hers: your liked music picks the artists, and Deezer's catalogue names songs that go with them. Deezer sees artist names, never your account.
- The lists are kept in memory only and are gone when Lucy closes. **Disconnect** under Connections removes the access.
