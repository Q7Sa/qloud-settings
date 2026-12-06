# Privacy Policy

1. **Offline by Default:** Qloud Settings makes **zero network requests** until you explicitly choose to link a Minecraft account.
2. **No Passwords or Microsoft Tokens:** Authentication uses Mojang's standard `join` / `hasJoined` session verification. Your Microsoft/Minecraft access token is sent **only** to Mojang's official session server, never to Qloud Settings.
3. **End-to-End Encrypted Storage:** Your settings profiles and opt-in mod configs are encrypted on your device before upload. The server stores only ciphertext blobs plus minimal metadata (Minecraft UUID, username, device names, snapshot timestamps, and byte sizes for quota enforcement).
4. **Public Shares (Opt-In Only):** Creating a share link stores only portable vanilla `options.txt` keys in plaintext so others can preview and import them.
5. **Zero Tracking:** The web dashboard uses no third-party analytics, ads, trackers, or external CDNs.
6. **Portability & Deletion:** You can export all data (`GET /v1/export`) or permanently delete your account and all encrypted data (`DELETE /v1/account`) at any time.
