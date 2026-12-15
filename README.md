# MailBrief — Outlook Summary Widget for Android

A native Android app (Kotlin, Jetpack Compose + Glance) that puts an executive summary of your Outlook inbox on the Home screen. It ranks each email by the sender's position in your organisation and reminds you about approvals that are still open.

| # | Requirement | Where it lives |
|---|---|---|
| 1 | Outlook connector | `auth/AuthManager.kt` (MSAL, Microsoft 365 sign-in) + `graph/GraphClient.kt` (Microsoft Graph, read-only) |
| 2 | Scheduler in minutes or hours | `sync/SyncScheduler.kt`, `sync/MailSyncWorker.kt`, the "Jadwal pengecekan email" card in the app |
| 3 | Notification sound with on/off | `notify/Notifier.kt`, the "Suara notifikasi" card (on/off, tone picker, preview, high-priority only, quiet hours) |
| 4 | Priority by job title and org chart | `priority/OrgDirectory.kt` + `priority/PriorityEngine.kt` |
| 5 | Summary of all incoming email | `summary/Summarizer.kt`: on-device by default, Claude AI optional |
| 6 | Approval reminders | `approval/*` (detection, tracking, auto-close, Snooze/Done actions) |
| — | Widget | `widget/MailBriefWidget.kt`: 4 responsive layouts with light/dark palettes |

---

## 1. Setup (about 15 minutes)

### a. Register the app in Microsoft Entra ID (Azure AD)
1. Go to **Entra admin center → App registrations → New registration**.
   - Name: `MailBrief`. Supported accounts: *Accounts in this organizational directory only*.
2. Under **Authentication → Add a platform → Android**:
   - Package name: `com.willy.mailbrief`
   - Signature hash: run
     `keytool -exportcert -alias androiddebugkey -keystore ~/.android/debug.keystore | openssl sha1 -binary | openssl base64`
     (the password is `android`), and repeat this later with your release key.
3. Under **API permissions → Microsoft Graph → Delegated**, add:
   `User.Read`, `Mail.Read`, `User.Read.All`, `offline_access`.
   **`User.Read.All` needs admin consent.** The app uses it to read the sender's job title and the manager chain. Without it, priority falls back to importance, approval and domain only.
4. Copy the **Application (client) ID** and the **Directory (tenant) ID**.

### b. Enter the values in the app (no rebuild needed)
Open the app and go to **Akun Outlook**:
1. **Data untuk tim IT** shows the package name, the signature hash and the redirect URI of this APK. **Salin permintaan untuk tim IT** copies a ready-to-send registration request.
2. When IT sends back the IDs, open **Konfigurasi Azure** and enter the **Application (client) ID** and the **Directory (tenant) ID** or company domain.
3. Tap **Masuk ke Outlook**. After you sign in, the menu shows your profile, which access is active, a **Tes koneksi** button, and **Minta akses organisasi** (User.Read.All) if admin consent is still pending.

APKs built by GitHub Actions are signed with the fixed development key `keystore/mailbrief-dev.jks`, so the signature hash stays the same on every build: `xXekHwm4/F96v50FFtbE2pWly+M=`.
For production, add the `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD` and `KEY_ALIAS` secrets with a private key, then register the new hash. Optional `AZURE_CLIENT_ID` and `AZURE_TENANT_ID` secrets pre-fill the configuration.

### c. Build
Open the folder in Android Studio (Ladybug or newer, JDK 17). Let Gradle sync, then run the app on a phone with **Android 8.0 or later**.
Once the app is installed, long-press the Home screen, choose **Widgets → MailBrief**, and add the widget.

> This code has not been compiled in the environment where it was written (that environment has no Android SDK). Expect to fix minor library-version issues on the first sync in Android Studio.

---

## 1b. Connection mode without IT: "Aplikasi Outlook"
In **Akun Outlook → Sumber email**, choose **Aplikasi Outlook** to read mail through the Microsoft Outlook for Android app that is already signed in on the phone. No Azure registration is needed.
1. Install Microsoft Outlook and sign in with the work account.
2. Tap **Beri akses notifikasi** and turn on MailBrief. On Android 13+ an APK installed from a browser shows "Restricted setting": open **App info → ⋮ → Allow restricted settings**, then try again.
3. In Outlook: **Settings → Notifications → Email → All** (or Focused and Other) so every email is captured.

What this mode cannot do: it only sees mail that produces a notification (sender name, subject, first lines); job titles and the org chart are unavailable, so priority uses the VIP list (names or emails), approval and urgency words; approvals do not auto-close. If Intune hides notification content, MailBrief can only count new mail. MailBrief stores only Outlook's notifications; other apps' notifications are ignored.

## 2. How priority works

`score = relationship + job seniority + request signals − noise`

| Signal | Points |
|---|---|
| Direct manager | +50 |
| Higher up the manager chain | +46 |
| VIP list (set in the app) | +45 |
| Peer with the same manager | +28 |
| Direct report | +24 |
| Same department | +20 |
| Same company (same email domain) | +12 |
| Job title: C-level / Director / VP-Head-GM / AVP-Sr Mgr / Manager / Lead / Staff | +40 / 34 / 28 / 24 / 18 / 10 / 5 (+6 if senior to you; half weight for external senders) |
| Approval request | +22 |
| Marked Important / Flagged | +15 / +10 |
| You are on To: / only on CC: | +8 / −6 |
| No-reply or newsletter sender / Outlook "Other" tab | −30 / −10 |

**High ≥ 60 · Medium ≥ 30 · Low < 30.** Tune the thresholds in `PriorityEngine.kt`.

## 3. Approval detection and reminders
- Detection covers English and Indonesian wording ("for your approval", "mohon persetujuan", "approve or reject", and similar) and workflow senders (Power Automate, SAP, ServiceNow, Concur, DocuSign).
- The due date comes from the Outlook flag, or from a date written next to words such as "deadline" or "paling lambat".
- Reminders fire at the interval you choose (30 min to 4 h). Within 4 hours of the due date, or after it, they come every 30 minutes.
- An approval closes automatically once you reply in that thread. You can also close it with **Sudah selesai** or postpone it with **Tunda 1 jam** on the notification.

## 4. Summary engine and data privacy
- **On-device (default):** strips greetings, quoted history and signatures, then takes the first key sentences. **No email content leaves the phone.**
- **Claude AI (optional):** sends the cleaned email text to `api.anthropic.com` to produce an executive headline, three bullets and a one-line summary per email. **Enable it only if your Information Security and data policy allow corporate email to be processed by an external AI service.** For production, route the call through a company backend proxy instead of keeping an API key on the phone.
- The API key is stored in `EncryptedSharedPreferences`. Graph access is **read-only**: the app never sends, deletes or changes mail.

## 5. Platform limits to know
- WorkManager cannot run periodic jobs more often than every 15 minutes. For 5–14 minute intervals the job reschedules itself after each run. Doze and Battery Saver can still delay runs, so for reliability exclude the app from battery optimisation.
- On Android 8+, a notification's sound belongs to its channel. Changing the sound therefore creates a new channel and removes the old one.
- The widget refreshes after every scheduler run, and the refresh button triggers an immediate sync.

## 6. Project map
```
app/src/main/java/com/willy/mailbrief/
├─ MailBriefApp.kt, ServiceLocator.kt
├─ auth/AuthManager.kt          MSAL sign-in and silent tokens
├─ graph/GraphClient.kt         inbox, org chart, sent items (read-only)
├─ priority/                    OrgDirectory, PriorityEngine
├─ approval/                    Detector, Tracker, ReminderWorker, ActionReceiver
├─ summary/Summarizer.kt        OnDevice + Claude
├─ sync/                        SyncScheduler, MailSyncWorker, MailSyncEngine
├─ notify/Notifier.kt           channels, sound, quiet hours
├─ widget/                      MailBriefWidget (Glance), WidgetTheme
└─ ui/                          MainActivity, SettingsScreen, MainViewModel
```
