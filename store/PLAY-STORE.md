# FastPOS on Google Play — everything to paste

The app is `in.fastpos.app`. Its Play address will be
https://play.google.com/store/apps/details?id=in.fastpos.app

GitHub builds the app (`.github/workflows/android.yml`). Nothing needs installing on a laptop.

---

## What only you can do, in order

### 1. Create the developer account (about 15 minutes, then Google checks it)

1. In Chrome, sign in as **info@guhya.co.in**, then open https://play.google.com/console/signup.
   - The Google account you are signed in with owns the developer account for good, so use the Guhya account, not a personal Gmail.
2. Choose **An organisation**. Organisation type: **Company / business**.
3. Enter these details, exactly as Dun & Bradstreet holds them:
   - **Organisation:** Guhya Software Solutions Private Limited
   - **D-U-N-S:** 767599643
   - **Address:** 4-2177/1, Vellore Road, Revenue Ward No. 4, Chittoor, Andhra Pradesh 517001
   - **Website:** https://guhya.co.in
   - **Contact email:** info@guhya.co.in
   - **Contact phone:** +91 63040 52836
   - **Developer name shown on Play:** Guhya Software Solutions
4. Pay the **US$25 one-time fee**.
5. Complete the identity check Google asks for.
6. Wait for Google's verification, usually a few days. Answer any request the same day.

An organisation account does **not** need the "12 testers for 14 days" step that personal accounts need.

### 2. Make the upload key (2 minutes, one time only)

On the Mac:

```bash
cd ~/Projects/github/guhya-pos-mobile-app
./release/make-upload-key.sh
```

The script makes the key in `~/.fastpos-android/`, then shows how to put three secrets into GitHub. If the GitHub CLI is installed, it can add them for you. Keep a copy of `~/.fastpos-android` somewhere safe.

### 3. Push

```bash
git push
```

GitHub → **Actions** → **Android app** → the run → **Artifacts** gives you `fastpos-1.0.0-<code>.aab`.

### 4. Create the app in Play Console and upload the first build

1. Click **Create app** and fill in:
   - **Name:** FastPOS
   - **Default language:** English (United Kingdom) — or English (India), if offered
   - **Type:** App
   - **Price:** Free
   - Tick the declarations.
2. Go to **Test and release → Testing → Internal testing → Create new release**.
   - Accept **Play App Signing**, which is Google's recommendation.
   - Upload the `.aab` from step 3. Release name: `1.0.0`. Click **Save** → **Review** → **Roll out**.
3. Open **Testers**, create a list called "Cafes", and add the Gmail addresses of the tablets' Google accounts.
   - Copy the **opt-in link** and send it to the cafés on WhatsApp.
   - They tap the link, then **Install** from Play, and from then on updates arrive on their own.

Internal testing has no review and is live within minutes. Use it for the first weeks in Cafe Gopala and the other cafés.

### 5. Production, when printing is proven (paste from the sections below)

1. Fill in **Grow users → Store presence → Main store listing**.
2. Fill in **Policy and programs → App content**: every item listed below.
3. Go to **Test and release → Production → Create new release** and choose **Add from library** (the same build).
   - Countries: India (add more later).
   - Google's review takes up to about 7 days.
4. When the app is live, set `var FASTPOS_PLAY_URL = 'https://play.google.com/store/apps/details?id=in.fastpos.app';` in `fastpos-website/index.html`. The "Get the app" button then appears.

### 6. Later: automatic uploads (optional)

Set this up once and every `git tag v1.0.1 && git push --tags` reaches Internal testing by itself.

1. Play Console → **Setup → API access**: link a Google Cloud project, then **Create new service account**.
   - In Google Cloud, create the account, then **Keys → Add key → JSON**, which downloads a file.
2. Back in Play Console → **Users and permissions**: invite that service-account email with **Release to testing tracks** for FastPOS.
3. GitHub → repo **Settings → Secrets → Actions** → new secret `PLAY_SERVICE_ACCOUNT_JSON`, with the whole JSON file as the value.

The **first** build of a new app must be uploaded by hand (step 4). Google does not allow anything else.

---

## Store listing

**App name** (30 max)
```
FastPOS: Restaurant POS
```

**Short description** (80 max)
```
Billing, kitchen tickets and silent printing for restaurants and cafés.
```

**Full description** (4,000 max)
```
FastPOS is the till for restaurants, cafés and food counters — made in India for the way Indian restaurants work.

TAKE ORDERS FAST
• Tables and takeaway on one screen; tap a dish to add it
• Half / full portions, notes for the kitchen, one-tap undo
• Bills with GST, discounts and packaging worked out for you

PRINT WITHOUT A COMPUTER
• Print bills and kitchen tickets (KOT) silently from this tablet
• Works with network (LAN) printers, USB printers through an OTG cable, and Bluetooth thermal printers
• Separate tickets for each kitchen station
• No laptop and no "print agent" to keep running

KITCHEN SCREEN
• New orders appear on the kitchen screen the moment they are sent
• Start, ready, served — the counter sees it at once

GET PAID
• UPI QR on the bill, cash and card
• Every payment recorded; day totals and reports for the owner

YOUR CUSTOMERS
• Save a customer by phone number; their visits and favourite dishes come back next time
• Digital bill and rewards by QR — no WhatsApp message to pay for
• Birthday treats, coupons and meal plans

FOR THE OWNER
• Menu, prices and GST in one place
• Staff logins with roles, attendance with a photo
• Several restaurants under one login
• Works on tablets and phones

FastPOS runs at app.fastpos.in — the app adds silent printing to USB, Bluetooth and network printers. Sign up at fastpos.in.
```

**App category:** Business
**Tags (if asked):** Point of sale, Restaurant, Business
**Contact email:** hello@fastpos.in
**Phone:** +91 63040 52836
**Website:** https://fastpos.in
**Privacy policy:** https://fastpos.in/privacy.html

**Graphics:** all are in `store/`.

| Play asks for | File |
|---|---|
| App icon 512×512 | `store/icon-512.png` |
| Feature graphic 1024×500 | `store/feature-graphic-1024x500.png` |
| Phone screenshots (2–8) | `store/screenshots/phone-1-tables.png`, `phone-2-order.png`, `phone-3-bill.png` |
| 7-inch tablet screenshots | `store/screenshots/tablet-1-tables.png` … `tablet-4-kitchen.png` |
| 10-inch tablet screenshots | the same four `tablet-*.png` |

The screenshots show a made-up café ("Annapoorna Cafe"), not anyone's real data.

---

## App content (Policy and programs → App content)

**Privacy policy:** https://fastpos.in/privacy.html

**Ads:** No, my app does not contain ads.

**App access:** All or some functionality is restricted → add instructions:
```
FastPOS is a till for restaurants; everything is behind a login.
Restaurant (register number): <DEMO REGISTER NO>
Username: owner
Password: <DEMO PASSWORD>
After signing in: Cashier → tap a table → tap dishes → "Take payment".
Settings → Printers shows the printing options (a printer is needed to print).
```
Make a demo restaurant for Google's reviewers first: register a new restaurant at fastpos.in using an email you control, and add a few dishes. Do **not** give them a real café's login.

**Content rating:**
- Category: **Utility, Productivity, Communication, or Other**.
- Answer **No** to everything: violence, sexual content, language, drugs, gambling, and user-to-user content shared with the public.
- The app does not share the user's location.
- The app is not a web browser or search engine, and it lets you buy digital goods: **No**.
- The expected rating is **3+ / Everyone**.

**Target audience:** 18 and over only, because it is a business app. It is not designed to appeal to children.

**News app:** No. **COVID-19 tracing:** No. **Government app:** No.

**Financial features:** My app doesn't provide any financial features. It records payments the restaurant takes; it does not move money.

**Health:** My app doesn't have any health features.

**Data safety:**

| Question | Answer |
|---|---|
| Does your app collect or share any of the required user data types? | **Yes** |
| Is all of the user data collected by your app encrypted in transit? | **Yes** (HTTPS only) |
| Do you provide a way for users to request that their data is deleted? | **Yes**. Users can write to hello@fastpos.in. Restaurants delete customer records from the Customers screen. |

Data **collected** (none of it is *shared* with third parties; none of it is used for ads):

| Data type | Collected for | Optional? |
|---|---|---|
| Personal info → Name | App functionality, Account management | Required for staff; optional for customers |
| Personal info → Email address | App functionality, Account management | Required for the owner |
| Personal info → Phone number | App functionality | Optional (customers) |
| Personal info → Other info (customer birthday: day and month only) | App functionality | Optional |
| Financial info → Purchase history (bills) | App functionality, Analytics | Required |
| Photos and videos → Photos (attendance photo, menu photo) | App functionality | Optional |
| App activity → App interactions | Analytics | Required |
| Device or other IDs (the tablet's device ID for table locks) | App functionality, Fraud prevention / security | Required |

Data is **processed ephemerally**: No, it is stored. **Collection is required**: as in the table.

**Foreground service permissions** (Play asks because the app targets Android 14+):
- Type: **Connected device** (`FOREGROUND_SERVICE_CONNECTED_DEVICE`).
- Use case: *Communicating with a connected device (e.g. printer)*.
- Description:
```
FastPOS prints restaurant bills and kitchen order tickets on a thermal printer
connected to the tablet by USB (OTG), Bluetooth or the local network. The owner
switches it on in Settings → Printers → "Print from this device". While it is on,
a foreground service with a visible notification ("FastPOS printing") waits for
new tickets and sends them to the printer.
```
- Impact if it is deferred or interrupted:
```
Kitchen tickets and bills would not print while the screen is off, so the
kitchen would not receive orders and customers would wait. The service must
run continuously during opening hours.
```
- **Video link (required):** record the tablet's screen for about 30 seconds with Android's built-in **Screen record**:
  1. Open FastPOS, then Settings → Printers → **Print from this device**.
  2. Show the "FastPOS printing" notification.
  3. Take a takeaway order and tap **Send to kitchen**.
  4. Show the ticket printing.

  Upload it to YouTube as **Unlisted** and paste the link.

**Permissions the app asks for, and why** (in case a reviewer asks):
- **Camera:** attendance photo, scanning coupons and staff QR codes, menu photo import.
- **Notifications:** the printing status notification.
- **Nearby devices (Bluetooth):** Bluetooth printers.
- **USB:** USB printers. Android asks once per printer.
