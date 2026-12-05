# Lamma: Demo Guide

This guide explains **this** application: its files, its SQL, its rules, and how to change them live.
Every class, method, table and constraint named here exists in the code. Where a sentence says
"see `X.method`", open that file and search for the method name.

Contents
1. [Architecture](#1-architecture)
2. [Directory and file map](#2-directory-and-file-map)
3. [Database reference](#3-database-reference)
4. [End-to-end flows for every feature](#4-end-to-end-flows)
5. [Important SQL queries](#5-important-sql-queries)
6. [Where the business rules are](#6-where-the-business-rules-are)
7. [Common live modifications](#7-common-live-modifications)
8. [JDBC, prepared statements, transactions, locking, rollback](#8-jdbc-prepared-statements-transactions-locking-rollback)
9. [Questions the instructor may ask](#9-questions-the-instructor-may-ask)
10. [Practice exercises](#10-practice-exercises) and [solutions](#10b-solutions)
11. [Demonstration scenario](#11-demonstration-scenario)
12. [Resetting the demo database](#12-resetting-the-demo-database)

---

## 1. Architecture

```
Browser (HTML form, no JavaScript)
   │  POST /transfer  phone=0790000002&amount=15
   ▼
WebConfig  ── not signed in? → redirect to /login
   │
   ▼
Controller method (@PostMapping("/transfer") in AccountController)
   │  reads form fields (@RequestParam) and the signed-in user (@SessionAttribute)
   ▼
Bank (service)  ── methods that change several tables, each one database transaction
   │  JdbcTemplate: SQL strings with ? placeholders
   ▼
MySQL database "lamma"  ── tables, CHECK constraints, triggers, procedures, views
   │
   ▼
Controller returns "redirect:/"  →  browser asks GET /  →  home() loads data with SELECTs
   ▼
Thymeleaf template (templates/home.html) turns the data into HTML  →  browser shows it
```

The pieces:

| Layer | What it is here | Files |
|---|---|---|
| Pages | Server-rendered HTML (Thymeleaf templates) + one CSS file. **There is no JavaScript.** Every button is a `<form method="post">`. | `src/main/resources/templates/*.html`, `static/style.css` |
| Web layer | Spring MVC controllers. One method per URL. | `*Controller.java` |
| Business logic | `Bank`: every operation that writes more than one table, wrapped in `@Transactional`. Simple single-statement actions run their SQL directly in the controller. | `Bank.java` |
| Rules | Adjustable numbers and role lists. | `Rules.java` |
| Data access | Spring's `JdbcTemplate` (plain JDBC with less boilerplate). Rows come back as `Map<String, Object>` (column name → value). No ORM, no entity classes. | everywhere `db.` appears |
| Database | MySQL 8+/9. Integrity rules live in the database too (CHECKs, triggers, unique keys). | `lamma_schema.sql` |
| Errors | Any exception goes to `ErrorHandler.handle`, which redirects back to the previous page with the message shown in a red box. | `ErrorHandler.java`, `layout.html` (fragment `error`) |
| Sign-in state | The HTTP session stores two numbers: `userId` and `walletId` (the personal wallet). | `AccountController.login` |

**Post/Redirect/Get:** every `@PostMapping` method ends with `return "redirect:/somewhere"`. The browser then
loads that page with a GET. Refreshing the page therefore never repeats a payment.

**Why no JavaScript or REST API:** forms submit directly to controller methods, and the controller returns
the next page. To trace a feature you only need: the form's `action` → the `@PostMapping` with that path →
the `Bank` method it calls → the SQL.

---

## 2. Directory and file map

```
Lamma/
├── lamma_schema.sql            the whole database (run it to create/reset everything)
├── pom.xml                     Maven: Spring Boot 3.5, Java 17, 4 dependencies
├── README.md                   short how-to-run
├── DEMO_GUIDE.md               this file
├── docs/
│   ├── Lamma_CDM_LDM.drawio    updated CDM + LDM diagrams (open in draw.io)
│   └── Lamma_CDM_LDM.md        the same model as text
└── src/main/
    ├── java/lamma/
    │   ├── LammaApplication.java
    │   ├── WebConfig.java
    │   ├── ErrorHandler.java
    │   ├── Rules.java
    │   ├── Bank.java
    │   ├── AccountController.java
    │   ├── CardController.java
    │   ├── SharedWalletController.java
    │   ├── RequestController.java
    │   └── BusinessController.java
    └── resources/
        ├── application.properties
        ├── static/style.css
        └── templates/  layout.html, login.html, home.html, cards.html, shared-list.html,
                        shared-wallet.html, requests.html, business.html, bill.html
```

### Java files

| File | Purpose | Main methods |
|---|---|---|
| `LammaApplication.java` | Starts the embedded web server (Tomcat) on port 8080. | `main` |
| `WebConfig.java` | Before every request: if the session has no `userId`, redirect to `/login` (`/login`, `/register`, `/style.css`, `/app.js`, `/error` are allowed without signing in); refuse a money form whose `formToken` was already used (see 4.19). After every shown page: add `notifications` (`Bank.notifications`) and `myUserId` for the bell. | `addInterceptors` → `preHandle`, `postHandle` |
| `ErrorHandler.java` | Catches every exception thrown by a controller, takes the deepest cause's message (e.g. MySQL's "Check constraint ... is violated"), stores it as a flash attribute, redirects to the `Referer` page. The attribute is `error`, except for forms inside dialogs: `/register` → `registerError`, `/bill` → `billError`, `/transfer` → `sendError`, `/topup` → `addError`, `/cards` → `cardError` (the page shows the message inside that dialog and `app.js` opens it again). | `handle` |
| `Rules.java` | Business-rule constants: PIN length, lockout, phone number pattern, roles, QR validity, card number length, code lengths, history rows. | (constants only) |
| `Bank.java` | Multi-table operations, each `@Transactional`. Also helpers. | `cleanPhone`, `checkNewPhone`, `findUserByPhone`, `isBusinessAccount`, `checkBusinessAccount`, `myBusinesses`, `checkMember`, `checkRole`, `kindOf`, `checkWalletKind`, `randomCode`, `lastInsertId`, `transfer`, `topUp`, `luhnValid`, `expireOldRequests`, `payRequest`, `acceptInvitation`, `completeGift`, `addExpense`, `payExpense`, `registerBusinessAccount`, `createBusiness`, `createBill`, `startGroupCollection`, `billOwed`, `billPaid`, `claimItem`, `payBillShare`, `payBill`, `notifications` |
| `AccountController.java` | Sign in (PIN + lockout), create account (personal or business), sign out, Home page, add money, send money, Settings (name, phone number, PIN). | `pinAccepted`, `checkNewPin`, `loginPage`, `login`, `register`, `logout`, `home`, `topUp`, `transfer`, `settings`, `updateProfile`, `changePhone`, `changePin` |
| `CardController.java` | Cards page; save a card (Luhn + expiry checks, stores last 4 digits only); remove an unused card. | `page`, `add`, `remove` |
| `SharedWalletController.java` | Shared wallets (general and gift): list, create, view, contribute, take money out, give the gift, invite, accept/decline, change role, remove, leave, expenses. | `list`, `create`, `view`, `contribute`, `sendOut`, `giveGift`, `invite`, `accept`, `decline`, `changeRole`, `remove`, `leave`, `addExpense`, `payExpense` |
| `RequestController.java` | Payment requests to a person or as an open QR code; review a request from its QR code or typed code, pay, decline, cancel; the QR pictures (ZXing). | `page`, `create`, `pay`, `decline`, `cancel`, `qrImage` |
| `BusinessController.java` | Businesses and bills (owner side), opening a bill by code, paying it all, splitting it (start, join, choose items, pay my share, settle). | `page`, `create`, `createBill`, `findBill`, `viewBill`, `startGroupCollection`, `join`, `claim`, `payShare`, `pay` |

### Resource files

| File | Purpose |
|---|---|
| `application.properties` | MySQL URL/user/password, port 8080, session tracking by cookie. |
| `static/style.css` | All styling. Colour variables at the top, each written once as `light-dark(light value, dark value)` (`--primary`, `--hero`, ...); `<html data-theme="light/dark">` forces one side. Font sizes in `rem` so "Larger text" scales everything. Accessibility options in section 10; tablet/phone layout at the end. |
| `static/app.js` | The only JavaScript: applies saved appearance/accessibility preferences (localStorage), opens/closes dialogs (`data-open`, `data-close`), reopens a dialog that came back with an error, checks the two PINs match (`data-same-as`), shows fields for one choice only (`data-show-if`: business fields, gift fields), asks before removing a card (`data-confirm`), disables a submit button after one click, shows toasts (`showToast`), and keeps the read/unread state of notifications (`setUpNotifications`). |
| `templates/layout.html` | Shared fragments: `head`, `menu(page)` (sidebar with Home, Wallets, Requests, Settings, the round Open bill button and its dialog, the notification bell and its dialog, the toast area), `error` (red box), `form-token` (hidden token for money forms), `phone(number)` (shows XX XXX XXX), `history(rows)` (transaction list), and `icon-*` SVG icons. |
| `templates/login.html` | Two views: Sign in → `POST /login`, or (`/login?view=register`) Create account with Personal / Personal + Business choice → `POST /register`. |
| `templates/home.html` | Avatar header, balance card with Send money / Add money buttons, "waiting for you" notice, Your business (business accounts), recent activity, and the two dialogs: Send money → `POST /transfer`, Add money → `POST /topup`. |
| `templates/settings.html` | Profile → `POST /settings/profile`, Phone number → `POST /settings/phone`, PIN → `POST /settings/pin`, link to Cards, link to Business (business accounts), Appearance and Accessibility (browser only), Sign out. |
| `templates/cards.html` | Saved card pictures with Remove (unused cards) → `POST /cards/{id}/remove`; Add card tile opens the Add card dialog → `POST /cards`. |
| `templates/shared-list.html` | Wallets page: invitations (accept/decline), my personal and business wallets, gifts for me (read only), shared wallet tiles labelled general / gift / bill collection with their status, New shared wallet dialog (General or Gift) → `POST /shared`. |
| `templates/shared-wallet.html` | One general or gift wallet (4.9): balance card with action buttons that open dialogs (Put money in, Take money out, New expense, Invite, Give the gift, as allowed), Members/Contributors, Expenses (general), History. |
| `templates/requests.html` | Request money and Pay a QR code buttons (dialogs), the review card of one request (from a QR code), "Sent to me" (Pay by, Pay/Decline), "Sent by me" (Show QR, Cancel). |
| `templates/business.html` | Business accounts only: my businesses, Issue bill, Register another business (opens `layout :: business-dialog`), bills table. |
| `templates/bill.html` | The whole bill workflow (4.16): items; open → Pay the full bill / Split with others; collecting → Join, "You had" quantities, Your share, Pay the business, People in the split, Payments; paid → read only. |

How a template gets its data: the controller does `model.addAttribute("wallets", db.queryForList(...))`, and the
template does `th:each="w : ${wallets}"` and `th:text="${w.balance}"`. `w.balance` is the `balance` column
of that row.

---

## 3. Database reference

All of it is in `lamma_schema.sql`, in this order: drops → tables → triggers → procedures → views → seed data.

### Tables

| Table | Primary key | Foreign keys | Unique | CHECK constraints / notes |
|---|---|---|---|---|
| `user` | `user_id` | – | `uq_user_phone (phone)` | `pin_hash` = SHA-256 of phone+PIN; `failed_pin_attempts`, `locked_until` for lockout |
| `wallet` | `wallet_id` | `personal_user_id → user` | `uq_wallet_personal_user` | `chk_wallet_balance` (balance ≥ 0), `chk_wallet_personal_link` (personal ⇔ has a user). `wallet_type` ENUM personal/shared/business |
| `shared_wallet` | `shared_wallet_id` (also FK → wallet, IS-A) | `gift_recipient_id → user` | – | `chk_shared_wallet_target` (> 0), `chk_shared_wallet_gift` (recipient only when purpose = 'gift') |
| `shared_wallet_member` | (`user_id`, `shared_wallet_id`) | both FKs | – | `member_role` ENUM owner/spender/contributor |
| `shared_wallet_invitation` | `invitation_id` | `shared_wallet_id`, `invited_user_id → user`, `invited_by_id → user` | – | `chk_invitation_not_self`, `chk_invitation_answered` (pending ⇔ responded_at IS NULL) |
| `business` | `business_id` | `owner_user_id → user`, `wallet_id → wallet` | `uq_business_wallet` | status ENUM |
| `category` | `category_id` | – | `uq_category_name_kind` | `chk_category_color` ('#RRGGBB') |
| `payment_card` | `card_id` | `user_id → user` | – | `chk_card_month` (1–12), `chk_card_last4` (4 digits) |
| `transaction` | `transaction_id` | `sender_wallet_id`, `receiver_wallet_id → wallet`, `category_id → category`, `card_id → payment_card` | `uq_transaction_reference` | `chk_transaction_amount` (> 0), `chk_transaction_not_self`, `chk_transaction_endpoints` (see below), `chk_transaction_card` (card only on top_up), `chk_transaction_completed`, `chk_transaction_dates` |
| `expense` | `expense_id` | `shared_wallet_id`, `category_id`, `transaction_id` | `uq_expense_transaction` | `chk_expense_amount`, `chk_expense_dates` |
| `payment_request` | `request_id` | `requester_id`, `payer_id → user`, `destination_wallet_id → wallet`, `expense_id`, `transaction_id` | `uq_pr_transaction`, `uq_pr_qr_token` | `chk_pr_amount`, `chk_pr_not_self`, `chk_pr_qr_pair`, `chk_pr_open_is_qr`, `chk_pr_paid` (paid ⇔ has transaction), `chk_pr_responded`, `chk_pr_expires` |
| `bill` | `bill_id` | `business_id`, `shared_wallet_id`, `transaction_id` | `uq_bill_code`, `uq_bill_shared_wallet`, `uq_bill_transaction`, `uq_bill_external` | `chk_bill_amount`, `chk_bill_paid`, `chk_bill_dates` |
| `bill_item` | `item_id` | `bill_id → bill` (ON DELETE CASCADE) | – | `chk_bill_item_quantity`, `chk_bill_item_price` |
| `bill_item_selection` | (`user_id`, `item_id`) | both FKs | – | `chk_bis_amount` (> 0) |

`chk_transaction_endpoints` encodes where money comes from and goes to:
- `top_up`: money enters Lamma → only `receiver_wallet_id`.
- `withdrawal`, `expense_payment`: money leaves Lamma → only `sender_wallet_id`.
- everything else (`transfer`, `request_payment`, `bill_payment`): wallet to wallet → both.

### Relationships (how to read them)

- A user has exactly one personal wallet: `wallet.personal_user_id` (UNIQUE) → `user`.
- A wallet is a shared wallet if it has a row in `shared_wallet` with the same id (IS-A).
- Users ↔ shared wallets is many-to-many through `shared_wallet_member` (with the role).
- A business has one wallet of its own: `business.wallet_id` (UNIQUE).
- Every money movement is one `transaction` row with a sender and/or receiver wallet.
- An expense can generate payment requests (`payment_request.expense_id`) and is paid through one transaction.
- A bill has items; users claim items via `bill_item_selection`; a bill can be collected through one shared wallet.

### Triggers (rules a CHECK cannot express, because they look at other rows/tables)

| Trigger | Rule |
|---|---|
| `trg_wallet_type_immutable` | `wallet_type` cannot change after creation. |
| `trg_shared_wallet_type_ins` / `_upd` | A `shared_wallet` row must point to a wallet of type 'shared'. |
| `trg_business_wallet_type_ins` / `_upd` | A business must use a wallet of type 'business'. |
| `trg_swm_keep_last_member` | A shared wallet cannot lose its last member. |
| `trg_bill_item_keep_last` | A bill cannot lose its last item. |
| `trg_bis_allocation_ins` / `_upd` | The claims on an item cannot add up to more than quantity × unit_price. Both count only the **other** users' claims (`_ins`: `AND user_id <> NEW.user_id`), because `INSERT ... ON DUPLICATE KEY UPDATE` fires the INSERT trigger even when it changes my existing row. An older database gets this fix from `fix_allocation_trigger.sql` (see README). |

Triggers stop an action with `SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '...'`. That text is what the
user sees in the red error box (through `ErrorHandler`).

### Stored procedures

| Procedure | Called from | Why a procedure |
|---|---|---|
| `sp_register_user(phone, first, last, pin, OUT id)` | `AccountController.register` (personal accounts) | Creates the user **and** the personal wallet in one transaction (a user must always have a wallet). Hashes the PIN with `SHA2(CONCAT(p_phone, p_pin), 256)`. |
| `sp_create_shared_wallet(owner, name, purpose, description, target, gift, OUT id)` | `SharedWalletController.create` | Creates `wallet` + `shared_wallet` + the owner's `shared_wallet_member` row together. |

Both use `DECLARE EXIT HANDLER FOR SQLEXCEPTION BEGIN ROLLBACK; RESIGNAL; END;`: if any insert fails, undo
everything and pass the error on to Java.

### Views

| View | Purpose |
|---|---|
| `v_wallet_name` | A readable name for any wallet: the person's name, the business's name, or the wallet's own name. |
| `v_wallet_activity` | History: one row per wallet per transaction. The sender's row has a **negative** amount, the receiver's row a positive one. `other_side` is the other wallet's name or 'Outside Lamma'. Used by every history list. |

### Seed data

8 categories, and 3 users (all with PIN `123456`): `0790000001` Ahmad Saleh, `0790000002` Lina Haddad,
`0790000003` Omar Khalil. Their personal wallets are wallet 1, 2, 3.
These are older 10-digit numbers: they still sign in and receive money, but new accounts must use an
8-digit Lebanese mobile number (`Rules.PHONE_PATTERN`, e.g. `71 234 567`).

---

## 4. End-to-end flows

Format: **page/form → URL → controller method → Bank method → SQL → result**.

### 4.1 Create account (personal or business)
`login.html?view=register` → `POST /register` → `AccountController.register`
1. `Bank.cleanPhone` removes spaces/dashes ("71 234-567" → "71234567"); `Bank.checkNewPhone` checks it against `Rules.PHONE_PATTERN`: 8 digits starting with a Lebanese mobile prefix (03, 70, 71, 76, 78, 79, 81). The phone is a `VARCHAR`/`String`, so the 0 of 03 is kept.
2. `checkNewPin`: exactly `Rules.PIN_LENGTH` digits, and `pin` equals `pinConfirm` (the browser checks the same thing first, `app.js` `data-same-as`).
3. Business account: business name and legal name are required (and not longer than the columns) *before* anything is saved.
4. `SELECT COUNT(*) FROM user WHERE phone = ?` → "already has an account" (instead of the raw `uq_user_phone` error).
5. Personal: `CALL sp_register_user(?, ?, ?, ?, @new_user_id)` creates the `user` row (with `pin_hash`) and a `wallet` row (type personal).
6. Personal + Business (the form shows "Owner details" above the name fields): `Bank.registerBusinessAccount` (`@Transactional`) inserts the user and personal wallet (the same two INSERTs as the procedure), then `createBusiness` (business wallet + business), all in **one** transaction: if any insert fails, nothing is kept. The procedure cannot be used here because its own `START TRANSACTION ... COMMIT` would commit the user before the business exists (MySQL commits an open transaction when a new one starts).
7. Calls `login(...)` to sign straight in.
- **Account type** has no column: in the CDM a USER OWNS (0,n) BUSINESS, so a *business account* is a user who owns at least one business (`Bank.isBusinessAccount` → `SELECT COUNT(*) FROM business WHERE owner_user_id = ?`). `BusinessController.page` calls `Bank.checkBusinessAccount`, so a personal account opening `/business` directly gets "Only business accounts can manage businesses". Registering a business (4.16) is open to every signed-in user.
- Errors go to `registerError`, so they appear in the Create account view and never in the Sign in view.

### 4.2 Sign in with PIN and lockout
`login.html` → `POST /login` → `AccountController.login`
1. `bank.findUserByPhone(phone)` (cleans the phone first) → `SELECT u.*, w.wallet_id FROM user u JOIN wallet w ...`. No format check here, so older numbers still sign in. If there is no such user, the error is the same message as for a wrong PIN and for a locked account ("Invalid phone number or PIN. After 5 wrong PINs, sign-in is blocked for 5 minutes."), so the page does not tell anyone which phone numbers have an account.
2. `pinAccepted(userId, pin)` (also used by Settings). Locked? `SELECT COUNT(*) FROM user WHERE user_id = ? AND locked_until > NOW()` → refuse.
3. PIN correct? `SELECT COUNT(*) FROM user WHERE user_id = ? AND pin_hash = SHA2(CONCAT(phone, ?), 256)`. MySQL hashes the typed PIN the same way the procedure did and compares hashes.
4. Wrong: `UPDATE user SET failed_pin_attempts = failed_pin_attempts + 1`, then `UPDATE user SET failed_pin_attempts = 0, locked_until = NOW() + INTERVAL ? MINUTE WHERE user_id = ? AND failed_pin_attempts >= ?` (locks at `Rules.MAX_WRONG_PIN_ATTEMPTS` for `Rules.LOCK_MINUTES`).
5. Right: reset counter and lock, then `session.setAttribute("userId", ...)`, `("walletId", ...)` and an empty `usedFormTokens` set (4.19), then redirect to `/`.

### 4.3 Sign out
Sidebar "Sign out" link → `GET /logout` → `AccountController.logout` → `session.invalidate()`.

### 4.4 Home page
`GET /` → `AccountController.home`: loads `user`, balance, categories, the user's cards, the last
`Rules.HOME_HISTORY_ROWS` rows of `v_wallet_activity`, and two counts for the notice
(pending requests where I am `payer_id`, pending invitations for me). Template: `home.html`.

### 4.5 Add money (top-up), cash or card
`home.html` "Add money" button opens the `add-dialog` (`app.js`) → `POST /topup` (amount, cardId: empty = cash) → `AccountController.topUp`
1. If a card was picked, checks it belongs to me (`SELECT COUNT(*) FROM payment_card WHERE card_id = ? AND user_id = ?`).
2. `Bank.topUp` (`@Transactional`): calls `transfer(null, walletId, amount, "top_up", null)`, then sets `transaction.card_id`.
3. Flash `success` "Added $X to your wallet" (shown as a toast, 4.18), redirect to `/`: the page loads again with the new balance and history. On an error the flash is `addError` and the dialog opens again with the message.

### 4.6 Send money
`home.html` "Send money" button opens the `send-dialog` → `POST /transfer` → `AccountController.transfer`
1. `findUserByPhone` gives the receiver's wallet. My own phone → "You cannot send money to yourself" (the CHECK `chk_transaction_not_self` would also stop it).
2. `Bank.transfer(myWallet, theirWallet, amount, "transfer", categoryId)`:
   - amount must be > 0 and have at most 2 decimals (the column is `DECIMAL(14,2)`).
   - `UPDATE wallet SET balance = balance - ? WHERE wallet_id = ? AND balance >= ?`. If 0 rows changed → "Not enough balance" (rollback).
   - `UPDATE wallet SET balance = balance + ? WHERE wallet_id = ?`
   - `INSERT INTO transaction (...) VALUES (..., 'completed', NOW())` with reference `"TX" + randomCode(...)`.
3. Flash `success` "Sent $X to Name" (toast), redirect to `/`. Errors → `sendError`, shown inside the reopened dialog.
- Double submit: `app.js` disables the submit button right after the first click, the redirect after POST means a page refresh does not send the form again, and the server refuses a reused `formToken` (4.19).

### 4.6b Settings
`settings.html` → `AccountController.settings` loads only `first_name, last_name, phone` (never `pin_hash`), the number of cards and `isBusinessAccount`.
- Name: `POST /settings/profile` → `UPDATE user SET first_name = ?, last_name = ?`.
- PIN: `POST /settings/pin` → current PIN must match (`pinAccepted`: wrong PINs here count towards the same lockout as sign-in, so Settings cannot be used to guess a PIN), new PIN checked by `checkNewPin`, `UPDATE user SET pin_hash = SHA2(CONCAT(phone, ?), 256)`.
- Phone: `POST /settings/phone` → new number must pass `Bank.checkNewPhone`; current PIN must match (`pinAccepted`); the hash contains the phone, so it is recomputed: `UPDATE user SET phone = ?, pin_hash = SHA2(CONCAT(?, ?), 256)`.
- Appearance (Light / Dark / Same as my device) and Accessibility (Larger text, Increased contrast, Reduce motion) are saved in the browser's `localStorage` by `app.js`, not in the database: no table or column is needed for them. `app.js` runs in `<head>` and sets `<html data-theme=... data-text-size=...>` before the page is drawn, so the theme never flashes.

### 4.7 Cards
`cards.html` "Add card" tile opens `card-dialog` → `POST /cards` → `CardController.add` (errors → `cardError`, inside the reopened dialog): removes spaces/dashes; checks length (`Rules.CARD_NUMBER_MIN_DIGITS`/`MAX`),
digits only, `Bank.luhnValid`; expiry not in the past (`YearMonth`); brand from first digit (4 = visa, 5 = mastercard);
`INSERT INTO payment_card (..., last_four, ...)`. The full number is never stored. Toast "Card ending in 4242 saved".
- Remove: `POST /cards/{id}/remove` → `CardController.remove`: must be my card (`... WHERE card_id = ? AND user_id = ?`); a card used for a top-up (`SELECT COUNT(*) FROM transaction WHERE card_id = ?`) is **kept**, because `transaction.card_id` references it (FUNDED_BY, no ON DELETE rule) and removing it would break that history; otherwise the row is deleted. The page shows Remove only for unused cards (`times_used`).
- Card nicknames are not possible yet: `payment_card` has no nickname column (see the Phase 2 report).

### 4.8 Create a shared wallet (General or Gift)
**Three kinds of shared wallet, no new column:** the kind is read from `shared_wallet.purpose` by `Bank.kindOf`:
`'gift'` → gift wallet, `'bill_split'` → bill collection (made **only** by `Bank.startGroupCollection`, linked by
`bill.shared_wallet_id`), anything else (`'general'`, and older `'household'`, `'trip'`, `'savings'` rows) → general.
`Bank.checkWalletKind(walletId, "general", ...)` refuses an action in the wrong kind of wallet, or in a closed one.

Wallets → "New shared wallet" opens `wallet-dialog` (`shared-list.html`): General or Gift; the Gift details (recipient
phone, target) show only for Gift (`data-show-if`, `app.js`) → `POST /shared` → `SharedWalletController.create`:
purpose must be `general` or `gift` (anything else, e.g. `bill_split`, is refused); a gift needs a recipient who is
not me, a general wallet cannot have one (the database also has `chk_shared_wallet_gift`) →
`CALL sp_create_shared_wallet(...)`. Errors → `walletError`, shown in the reopened dialog.
- Gift recipient: is not a member, so cannot open the wallet or move its money. The Wallets page shows them a read-only "Gifts for you" tile (name, balance, who started it, collecting/given): `SharedWalletController.list`, `... WHERE s.gift_recipient_id = ?`.

### 4.9 View a shared wallet
`GET /shared/{id}` → `SharedWalletController.view`: `bank.checkMember` (also returns my role → `myRole` in the
template), wallet details, members, pending invitations, expenses, categories, history.
A **bill collection** redirects to its bill page (`/bills/{bill_id}`, 4.16): one page per bill.
`shared-wallet.html` is one template for general and gift wallets; `kind` and `myRole` decide what is shown:

| | General | Gift |
|---|---|---|
| Buttons (each opens a dialog) | Put money in, Take money out (owner/spender), New expense, Invite (owner) | Put money in, Invite (owner), Give the gift (owner) |
| Sections | Members (roles), Expenses, History | Contributors, History; recipient, target progress |
| Server checks (`checkWalletKind`) | `sendOut`, `addExpense`, `payExpense`, `changeRole`: general only | `giveGift`: gift only |

A closed wallet (gift given, bill paid: `wallet.status = 'closed'`) shows its history and no buttons.

### 4.10 Put money in (contribute)
"Put money in" → `POST /shared/{id}/contribute` → `SharedWalletController.contribute`:
`checkMember`, `checkWalletKind(id, "general", "gift")` (a bill collection only takes "Pay my share", 4.16) →
`bank.transfer(myWallet, sharedWallet, amount, "transfer", null)`.

### 4.11 Take money out (owner/spender, general wallets only)
"Take money out" → `POST /shared/{id}/send` → `SharedWalletController.sendOut`:
`bank.checkRole(userId, id, Rules.ROLES_THAT_CAN_SPEND)`, `checkWalletKind(id, "general")` → target = my wallet if
phone is empty, else that person's → `bank.transfer(sharedWallet, target, amount, "transfer", null)`.
Gift money leaves only through Give the gift; bill money only through paying the bill.

### 4.11b Give the gift (gift wallets, organiser)
"Give the gift" → `POST /shared/{id}/give` → `SharedWalletController.giveGift`: owner only, `checkWalletKind(id, "gift")`
→ `Bank.completeGift` (`@Transactional`): lock the wallet row, `transfer(gift wallet, recipient's personal wallet,
whole balance, "transfer", null)`, `UPDATE wallet SET status = 'closed'`. The recipient gets the "Money received"
notification. Completion status = `wallet.status` (no new column).

### 4.12 Invite, accept, decline
- Invite: "Invite" → `POST /shared/{id}/invite` → `SharedWalletController.invite`: `checkRole(..., ROLES_THAT_CAN_MANAGE_MEMBERS)`, role must be in `Rules.ROLES_THAT_CAN_BE_GIVEN` (gift wallets and bill collections: contributor only), person exists, is not the gift recipient, not already a member or invited → `INSERT INTO shared_wallet_invitation`.
- Accept: `shared-list.html` → `POST /invitations/{id}/accept` → `Bank.acceptInvitation` (`@Transactional`): lock the invitation row (`FOR UPDATE`), check it is pending, mark accepted, `INSERT INTO shared_wallet_member` with the offered role.
- Decline: `POST /invitations/{id}/decline` → `SharedWalletController.decline`: one `UPDATE ... SET status = 'declined'` limited to my own pending invitation.
- QR: the owner sees a "QR" button next to each pending invitation (link `/shared?invitation={id}`). It opens the Wallets page, where only the invited person sees Accept / Decline; nothing is accepted by opening it.

### 4.13 Change role, remove, leave
- `POST /shared/{id}/members/{memberId}/role` → `changeRole`: owner only; role must be in `ROLES_THAT_CAN_BE_GIVEN`; `UPDATE ... WHERE ... AND member_role <> 'owner'` (the owner's role can never change).
- `POST /shared/{id}/members/{memberId}/remove` → `remove`: owner only; `DELETE ... AND member_role <> 'owner'`.
- `POST /shared/{id}/leave` → `leave`: the owner cannot leave; others delete their own membership.

### 4.14 Expenses
- Add: "New expense" → `POST /shared/{id}/expenses` → `SharedWalletController.addExpense` → `Bank.addExpense`: insert `expense`; read members; one `payment_request` per member except me, destination = the shared wallet. Split "Equally" (`split_method 'equal'`): `share = amount / members` rounded **up** to cents. Split "Custom amount for each member" (`'exact'`): the dialog shows one amount per other member (`shareUser` / `shareAmount`); 0 = no request, negative refused, the shares cannot add up to more than the expense (the whole expense is rolled back), amounts for non-members are ignored; the rest is my part.
- Reimburse: each member pays their share request into the wallet (4.15). Cancel: the person who added it can cancel an unpaid share request ("Sent by me" → Cancel). The `expense` table has no status column, so an expense itself cannot be edited or cancelled.
- Pay: "Pay from wallet" → `POST /shared/{id}/expenses/{expenseId}/pay` → `checkRole(..., ROLES_THAT_CAN_SPEND)` → `Bank.payExpense`: lock the expense row, refuse if already paid, `transfer(sharedWallet, null, total, "expense_payment", category)` (money leaves Lamma), store `transaction_id` and `confirmed_at`.

### 4.15 Payment requests and QR codes
- Create: Requests → "Request money" opens `request-dialog` → `POST /requests` → `RequestController.create` (errors → `requestError`, in the dialog). Phone given → request to that person. Phone empty → open QR request: `qr_type 'dynamic'`, `qr_token = randomCode(Rules.QR_CODE_LENGTH)`, `expires_at` = now + `Rules.QR_REQUEST_VALID_HOURS`. Optional "Pay by" date → `expires_at` = that day 23:59:59 (not in the past); the "Pay by" column shows it. An unpaid request is not a transaction: only paying it creates one (`request_payment`).
- Pay: `POST /requests/{id}/pay` → `Bank.payRequest`: expire old ones, lock the request (`FOR UPDATE`), must be pending, must be for me (or open), `transfer(..., "request_payment", ...)` to the destination wallet, then status 'paid' with `transaction_id`.
- QR codes: "Show QR" in "Sent by me" opens `qr-show` (one dialog in `layout.html`, filled by `app.js` from the button's `data-qr-link` / `data-qr-code`). The picture is `GET /qr?text=link` → `RequestController.qrImage` (ZXing `QRCodeWriter` → PNG); nothing is stored. Open request → `/requests?code={qr_token}`; request to a person → `/requests?review={request_id}`. The same dialog shows bill QR codes (4.16) and invitation QR codes (4.12).
- Review first: `GET /requests?code=...` (also "Pay a QR code", where you type the code) or `?review=...` → `RequestController.page` shows that one request (from, amount, status, pay-by) with a Pay button (`data-confirm`, `formToken`) → `POST /requests/{id}/pay`. Opening the link pays nothing. `?code=` finds only open requests (or one I already paid); `?review=` only one sent to me or by me ("This request is not for you"). The requester sees no Pay button, and `Bank.payRequest` refuses "You cannot pay your own request". Signed out? `WebConfig` remembers the link and `AccountController.login` returns to it after signing in.
- Cancel: "Sent by me" → Cancel → `POST /requests/{id}/cancel` → one `UPDATE ... status = 'cancelled'` limited to my own pending request.
- Decline: `POST /requests/{id}/decline` → one `UPDATE` limited to my own pending request.
- Expiry: `Bank.expireOldRequests` runs at the start of `RequestController.page`, `AccountController.home` and `Bank.payRequest`.

### 4.16 Businesses and bills
- Who: managing (the page, issuing bills) is for owners only: `BusinessController.page` calls `Bank.checkBusinessAccount`, `createBill` checks `owner_user_id = ?` for that business. Registering a business is open to every signed-in user.
- Register a business: on Create account (Personal + Business), or later from Settings → Register a business (or My businesses → Register another business). Both open the same dialog (`layout :: business-dialog`, errors → `businessError`) → `POST /business` → `BusinessController.create` (owner = the session's `userId`; no new user or personal wallet) → `Bank.createBusiness` (`@Transactional`, both inserts or none): `INSERT INTO wallet (..., 'business')`, `LAST_INSERT_ID()`, `INSERT INTO business (..., 'active')`.
- Issue bill: `POST /business/{id}/bills` → `BusinessController.createBill` (checks I own the business and it is `active`) → `Bank.createBill`: parses lines `name, quantity, price`, totals them, inserts `bill` with `randomCode(Rules.BILL_CODE_LENGTH)`, then each `bill_item`.
- Bill QR: "QR" in the bills table (My businesses) and "Show QR" on the bill page → link `/bill?code={bill_code}`; it only opens the bill (review, then Pay or Join).
- Open bill: round receipt button at the bottom of the menu → `bill-dialog` (in `layout.html`) → `GET /bill?code=...` → `BusinessController.findBill` → redirect to `/bills/{id}` → `viewBill`. A wrong code comes back as `billError` and the dialog opens again on the same page.
- `bill.html` is the whole bill workflow, by `bill.status`: **open** → items, total, "Pay the full bill" and "Split with others"; **collecting** → the split; **paid** → read only (paid date, people, payments).

**Pay the full bill:** `POST /bills/{id}/pay` (the button shows the amount; `data-confirm` asks first) → `Bank.payBill`: lock the bill (`FOR UPDATE`); only `open`/`collecting` can be paid (`paid`, `cancelled` refused before any UPDATE); `transfer(myWallet, business wallet, total, "bill_payment")` ("Not enough balance" rolls back); `UPDATE bill SET status = 'paid', transaction_id, paid_at`. Paying again → "This bill is paid and cannot be paid".

**Split the bill** (tables: `bill`, `bill_item`, `bill_item_selection`, `shared_wallet` (purpose `bill_split`), `shared_wallet_member`, `transaction`):
1. Start: "Start splitting" → `POST /bills/{id}/collect` → `Bank.startGroupCollection`: lock the bill, must be `open` (so a bill never gets two collection wallets; `uq_bill_shared_wallet` too), `INSERT wallet ('shared')`, `INSERT shared_wallet (purpose 'bill_split')`, me as `owner` in `shared_wallet_member`, `UPDATE bill SET status = 'collecting', shared_wallet_id = ?`. (Not `CALL sp_create_shared_wallet`: it COMMITs on its own.)
2. Join: others open the bill by code → "Join the split" → `POST /bills/{id}/join` → `BusinessController.join`: bill must be collecting → `INSERT IGNORE INTO shared_wallet_member` (contributor). Or the starter uses "Invite" (`POST /shared/{wallet}/invite`, accepted on the Wallets page).
3. Choose items: each row has "You had [n] Save" → `POST /bills/{id}/claim` (itemId, quantity) → `Bank.claimItem` (`@Transactional`): the item must be on **this** bill and the bill `collecting` (`... FROM bill_item i JOIN bill bl ... WHERE i.item_id = ? AND i.bill_id = ? FOR UPDATE`, which also makes two people choosing the same item wait for each other), I must be a member, quantity ≥ 0; **the server calculates** `allocated_amount = quantity × unit_price` (quantity 0 deletes my row); others' choices + mine ≤ quantity × price ("Not enough Burger left: 0 not chosen yet"; triggers `trg_bis_allocation_ins/upd` also check it); `INSERT ... ON DUPLICATE KEY UPDATE`. After paying, my items cannot cost less than what I paid. The schema stores the amount, not the quantity, so the page shows quantity = `allocated_amount / unit_price`.
4. Pay my share: "Pay my share: $X" → `POST /bills/{id}/share` → `Bank.payBillShare`: lock the bill, must be collecting, I must be a member; owed = `Bank.billOwed` (`SUM(allocated_amount)` of my choices on this bill); paid = `Bank.billPaid` (`SUM(amount)` of my completed transactions into the collection wallet); due = owed − paid > 0 → `transfer(myWallet, collection wallet, due, "transfer")`. Nobody types an amount. Owed and paid are **derived** (no payment-status column): "People in the split" shows items cost, paid and *no items yet / not paid / partly paid / paid*.
5. Settle: shown to the owner (or a spender) once everything is collected → `POST /bills/{id}/pay` → `Bank.payBill` (collecting): `checkRole(ROLES_THAT_CAN_SPEND)`, collected (= collection wallet balance) must be ≥ total ("Collected $51.00 of $56.00: $5.00 is still missing"), `transfer(collection wallet, business wallet, total, "bill_payment")`, bill `paid`, collection wallet `closed`. The business is credited once (the bill row is locked and must still be collecting). The collection stays on the Wallets page (tile "bill collection", "Bill paid") as history.
- In a bill collection, `contribute`, `sendOut`, `addExpense` are refused by `checkWalletKind` (a direct POST gives "This cannot be done in a bill wallet"). There is no cancel or refund of a split in the schema/app.

### 4.18 Activity, notifications and toasts (three different things)
- **Activity** (Home → Recent activity, shared wallet History): real money movements, the rows of `transaction` through the view `v_wallet_activity`. No read/unread.
- **Notifications** (bell at the top of the menu, every page): `Bank.notifications(userId, walletId)` is one SQL `UNION ALL` of six SELECTs over existing rows, newest first (`Rules.NOTIFICATION_ROWS`). There is no notification table:
  1. `transaction`: money sent to my personal wallet (`transfer`) and bills paid to my business wallets (`bill_payment`), date `created_at`;
  2. `payment_request` where I am `payer_id` and status `pending` (also my share of an expense), date `created_at`;
  3. `payment_request` I created that are `paid`/`declined`, date `responded_at`;
  4. `shared_wallet_invitation` for me that are `pending`, date `created_at`;
  5. invitations I sent that were `accepted`/`declined`, date `responded_at`;
  6. gift wallets for me (`shared_wallet.gift_recipient_id`), date = the owner's `shared_wallet_member.joined_at`.
  `WebConfig.postHandle` puts the list on every page; `layout.html` shows it in `notifications-dialog`. Each row has a stable `id` such as `tx-15` or `request-declined-7`. **Read/unread is stored only in the browser**: `app.js` keeps `localStorage["lamma-read-<user id>"] = ["tx-15", ...]`, so two users on one computer have separate lists. Opening a notification only follows its link; it never pays, accepts or changes a row. Not available because the database keeps no history for them: when a request expired, when a member was removed, role changes.
- **Toasts**: a controller adds `redirect.addFlashAttribute("success", "Card saved")` (or `"info"`); `layout.html` puts it in `<template data-toast="success">`; `app.js` `showToast` shows it top-right (bottom on phones) in an `aria-live` area, removes success/info after 5 s (paused while hovered or focused), and has a close button. Form errors are **not** toasts: they stay in the form or dialog (`error`, `sendError`, ...).

### 4.19 No double submit on the server
Money forms (Send money, Add money, Request money, Put money in, Take money out, New expense) include
`<input th:replace="~{layout :: form-token}">`: a hidden `formToken` with a random value, new every time the page is drawn.
`WebConfig.preHandle` adds it to the session's `usedFormTokens` set; if it was already there, the request is refused
("This form was already sent..."), shown in the form's dialog. A second transfer of the same amount from a freshly opened
form has a new token, so it is allowed. Paying a request, a bill or an expense is protected by its status instead (`FOR UPDATE` + "already paid").

### 4.17 Errors
Any exception → `ErrorHandler.handle` → `redirect:` + Referer with flash attribute `error` → every page shows
`<p th:replace="~{layout :: error}">` → red box. Examples: "Not enough balance" (Java), "Check constraint
'chk_transaction_not_self' is violated." (MySQL CHECK), "allocations exceed the item total" (trigger).

---

## 5. Important SQL queries

| Where | SQL | Purpose |
|---|---|---|
| `Bank.findUserByPhone` | `SELECT u.*, w.wallet_id FROM user u JOIN wallet w ON w.personal_user_id = u.user_id WHERE u.phone = ?` | A user plus their personal wallet id. |
| `Bank.checkMember` | `SELECT member_role FROM shared_wallet_member WHERE user_id = ? AND shared_wallet_id = ?` | Membership check, returns the role. |
| `Bank.transfer` | `UPDATE wallet SET balance = balance - ? WHERE wallet_id = ? AND balance >= ?` | Debit only if there is enough money; check and change in one atomic statement. 0 rows changed = not enough. |
| `Bank.transfer` | `UPDATE wallet SET balance = balance + ? WHERE wallet_id = ?` | Credit. |
| `Bank.transfer` | `INSERT INTO transaction (...) VALUES (?, ?, ?, ?, ?, ?, 'completed', NOW())` | Record of the movement. |
| `Bank.lastInsertId` | `SELECT LAST_INSERT_ID()` | Id generated by the previous INSERT on the same connection. |
| `Bank.payRequest` and others | `SELECT * FROM payment_request WHERE request_id = ? FOR UPDATE` | Lock the row until commit so two payments of the same request cannot both pass the "pending" check. |
| `Bank.expireOldRequests` | `UPDATE payment_request SET status = 'expired' WHERE status = 'pending' AND expires_at < NOW()` | Expire QR requests. |
| `Bank.billPaid` | `SELECT COALESCE(SUM(t.amount), 0) FROM transaction t JOIN wallet w ON w.wallet_id = t.sender_wallet_id WHERE w.personal_user_id = ? AND t.receiver_wallet_id = ? AND t.status = 'completed'` | What I paid into a bill collection (derived, no payment-status column). |
| `AccountController.login` | `SELECT COUNT(*) FROM user WHERE user_id = ? AND pin_hash = SHA2(CONCAT(phone, ?), 256)` | PIN check without ever storing the PIN. |
| `AccountController.login` | `UPDATE user SET failed_pin_attempts = 0, locked_until = NOW() + INTERVAL ? MINUTE WHERE user_id = ?` | Lock the account. |
| `AccountController.home` | `SELECT * FROM v_wallet_activity WHERE wallet_id = ? ORDER BY created_at DESC LIMIT ?` | Recent history. |
| `SharedWalletController.list` | join `shared_wallet_member` → `shared_wallet` → `wallet`, `LEFT JOIN user` (gift recipient), `LEFT JOIN bill` (bill collections), `CASE s.purpose WHEN 'gift' THEN 'gift' WHEN 'bill_split' THEN 'bill' ELSE 'general' END AS kind` | My shared wallets with role, kind and status. |
| `SharedWalletController.view` | `SELECT w.*, s.*, CONCAT(g.first_name, ' ', g.last_name) AS gift_for FROM wallet w JOIN shared_wallet s ... LEFT JOIN user g ...` | Wallet + subtype + gift recipient name (LEFT JOIN because most wallets have none). |
| `BusinessController.viewBill` | `SELECT i.*, ..., SUM(CASE WHEN s.user_id = ? THEN s.allocated_amount END) AS my_amount, ... / NULLIF(i.unit_price, 0) AS my_qty, GROUP_CONCAT(u.first_name, ' ×', ...) AS chosen_by FROM bill_item i LEFT JOIN bill_item_selection s ... LEFT JOIN user u ... GROUP BY i.item_id` | Items with my quantity, what is still free and who chose what (`CASE` inside `SUM` = conditional sum). |
| `BusinessController.viewBill` | members of the collection wallet with two correlated subqueries: `owed` (sum of their selections) and `paid` (sum of their transactions into the wallet) | "People in the split" table. |
| `Bank.claimItem` | `INSERT INTO bill_item_selection ... ON DUPLICATE KEY UPDATE allocated_amount = ?` | Insert or replace my choice (PK is user_id + item_id); amount = quantity × unit_price, calculated on the server. |
| `RequestController.create` | `INSERT ... qr_token, expires_at) VALUES (..., NOW() + INTERVAL ? HOUR)` | Open QR request. |
| `v_wallet_activity` | two `SELECT`s joined with `UNION ALL` | Sender rows (negative) + receiver rows (positive). |

---

## 6. Where the business rules are

| Rule | Where to change it |
|---|---|
| PIN length | `Rules.PIN_LENGTH` **and** `pattern="[0-9]{6}"` / `maxlength="6"` in `login.html` (two forms) |
| Wrong PINs before lock / lock duration | `Rules.MAX_WRONG_PIN_ATTEMPTS`, `Rules.LOCK_MINUTES` |
| Who may take money out, pay expenses, pay a bill from a group wallet | `Rules.ROLES_THAT_CAN_SPEND` (+ the `th:if` conditions in `shared-wallet.html` that show those buttons) |
| Who may invite / change roles / remove | `Rules.ROLES_THAT_CAN_MANAGE_MEMBERS` (+ `th:if="${myRole == 'owner'}"` in `shared-wallet.html`) |
| Roles that can be given | `Rules.ROLES_THAT_CAN_BE_GIVEN` (+ `<option>`s in `shared-wallet.html`, + the ENUMs in `lamma_schema.sql`) |
| The owner cannot leave | `SharedWalletController.leave` |
| Owner's role cannot be changed / owner cannot be removed | `AND member_role <> 'owner'` in `changeRole` and `remove` |
| QR request validity | `Rules.QR_REQUEST_VALID_HOURS` |
| Card number length | `Rules.CARD_NUMBER_MIN_DIGITS` / `MAX_DIGITS`; Luhn in `Bank.luhnValid`; expiry in `CardController.add` |
| Card brand detection | `CardController.add` (`startsWith("4")` …) |
| Amount must be > 0 | `Bank.transfer` (Java) and `chk_transaction_amount` (DB) |
| No overdraft | `balance >= ?` in `Bank.transfer` and `chk_wallet_balance` (DB) |
| Expense split (equal, rounded up) | `Bank.addExpense` (`RoundingMode.UP`) |
| Only open bills can be split; items are chosen only while collecting, by members | `Bank.startGroupCollection`, `Bank.claimItem` |
| Claims ≤ item total | `Bank.claimItem` (Java check) and triggers `trg_bis_allocation_ins/upd` |
| What each kind of shared wallet allows | `Bank.checkWalletKind` calls in `SharedWalletController` |
| Shared wallet types that can be created | `SharedWalletController.create` (+ the radio buttons in `shared-list.html`) |
| Gift recipient only for gift wallets | `SharedWalletController.create` and `chk_shared_wallet_gift` |
| Length of generated codes | `Rules.TRANSACTION_REFERENCE_LENGTH`, `QR_CODE_LENGTH`, `BILL_CODE_LENGTH` |
| Rows on Home | `Rules.HOME_HISTORY_ROWS` |

After changing Java or templates: **restart the app**. After changing only data in MySQL: just reload the page.

---

## 7. Common live modifications

**A. "Lock accounts after 3 wrong PINs."** `Rules.java`: `MAX_WRONG_PIN_ATTEMPTS = 3`. Restart. Used in `AccountController.login`.

**B. "Contributors may also take money out."** `Rules.java`: `ROLES_THAT_CAN_SPEND = List.of("owner", "spender", "contributor")`.
In `shared-wallet.html` change the Take money out form's `th:if="${myRole == 'owner' or myRole == 'spender'}"` to show it to everyone
(remove the `th:if`), and the expense Pay button's `myRole != 'contributor'` condition.

**C. "Add a new expense category."** No code: `INSERT INTO category (name, kind, icon, color) VALUES ('Health', 'expense', 'heart', '#D81B60');`
Reload Home or a shared wallet page; the dropdowns read `SELECT * FROM category`.

**D. "Show the phone number on Home."** `home.html`, under the `<h1>` with the name: `<small th:text="${user.phone}"></small>`.
The data is already there (`AccountController.home` loads `SELECT * FROM user`).

**E. "Show another column in a table."** Add it to the controller's `SELECT`, then add `<th>` and `<td th:text="${row.column}">`.
Example: request creation time in `requests.html` → `<td th:text="${#temporals.format(r.created_at, 'd MMM HH:mm')}">` (column already selected by `p.*`).

**F. "Give someone money directly in the database."** `UPDATE wallet SET balance = balance + 50 WHERE wallet_id = 2;`
(no transaction row is created, so history will not show it; the proper way is a top-up).

**G. "Unlock a user."** `UPDATE user SET failed_pin_attempts = 0, locked_until = NULL WHERE phone = '0790000003';`

**H. "Change a user's PIN."** `UPDATE user SET pin_hash = SHA2(CONCAT(phone, '111111'), 256) WHERE phone = '0790000001';`

**I. "Change the main colour."** `style.css`, the `:root` block at the top: `--primary`, `--primary-hover`, `--primary-soft`, `--hero`.

**J. "Make QR codes valid for 2 hours."** `Rules.QR_REQUEST_VALID_HOURS = 2`. Existing requests keep their old `expires_at`.

---

## 8. JDBC, prepared statements, transactions, locking, rollback

### JDBC in this project
- Spring Boot reads `spring.datasource.*` from `application.properties` and creates a **connection pool** (HikariCP) and a `JdbcTemplate`. Each class receives it in its constructor (`public Bank(JdbcTemplate db)`), stored as `db`.
- `JdbcTemplate` is a thin layer over JDBC. `db.update(sql, args...)` = get a connection, `prepareStatement(sql)`, `setObject` for each `?`, `executeUpdate()`, close. It returns the number of changed rows (used in `Bank.transfer`).
- Reading:
  - `db.queryForList(sql, args)` → `List<Map<String, Object>>`, one map per row.
  - `db.queryForMap(sql, args)` → exactly one row (throws if 0 or more than 1).
  - `db.queryForObject(sql, Long.class, args)` → one value (e.g. `COUNT(*)`, `LAST_INSERT_ID()`).
  - `db.queryForList(sql, Long.class, args)` → a list of single values (e.g. `checkMember`).
- Java types you get back: `INT UNSIGNED` → `Long`, `DECIMAL` → `BigDecimal`, `DATETIME` → `LocalDateTime`, `ENUM`/`VARCHAR` → `String`, `TINYINT UNSIGNED` → `Integer`/`Short` (that is why `login` uses `((Number) ...).intValue()`).
- Money is always `BigDecimal`, never `double`, so 0.1 + 0.2 is exactly 0.30.

### Prepared statements (SQL injection)
Every value is passed as a `?` parameter, never concatenated into the SQL string:
```java
db.update("UPDATE wallet SET balance = balance + ? WHERE wallet_id = ?", amount, toWallet);
```
The driver sends the value separately from the SQL text, so typing `0790000001' OR '1'='1` in the phone field is just a
phone number that does not exist. Even numbers in `INTERVAL ? MINUTE` and `LIMIT ?` are parameters.

### Transactions
- Without `@Transactional`, each statement commits on its own (auto-commit). Fine for one-statement actions (decline, claim, invite).
- With `@Transactional` (all multi-table methods in `Bank`), Spring takes **one** connection, turns auto-commit off, runs every statement on it, then:
  - **commits** if the method returns normally;
  - **rolls back** if the method throws a `RuntimeException`. All our exceptions are runtime ones: `IllegalArgumentException`, `IllegalStateException`, and Spring's `DataAccessException` (wraps MySQL errors such as CHECK violations).
- Example: in `payBill`, if `transfer` throws "Not enough balance", the bill status update never happens, and nothing done before it is kept.
- Calls between `Bank` methods (`topUp` → `transfer`, `payRequest` → `transfer`): the inner method joins the outer transaction (same connection), so the whole thing commits or rolls back together.
- `@Transactional` works because controllers call `bank.something(...)` on the Spring-managed `Bank` object; Spring wraps it and starts/ends the transaction around the call.
- `LAST_INSERT_ID()` is per connection; inside `@Transactional` the INSERT and the `SELECT LAST_INSERT_ID()` use the same connection, so it is reliable (`Bank.lastInsertId` comment).
- The stored procedures manage their own transaction (`START TRANSACTION ... COMMIT`, and `ROLLBACK; RESIGNAL` in the exit handler).

### Locking
- **Row locks with `SELECT ... FOR UPDATE`** in `payRequest`, `acceptInvitation`, `payExpense`, `startGroupCollection`, `payBill`. The row stays locked until the transaction ends. A second request trying to pay the same thing waits, then sees status 'paid' and fails with "already paid".
- **Atomic conditional update** in `transfer`: `... WHERE wallet_id = ? AND balance >= ?` checks and changes in one statement. InnoDB locks the wallet row while updating, so two simultaneous payments cannot both spend the same money; the second one sees the new balance.
- The database is the last line of defence: `chk_wallet_balance` (balance ≥ 0) would reject a negative balance even if Java had a bug.

### Rollback, seen live
1. Ahmad has $20. Send $1000 → `transfer` throws → rollback → no transaction row, balance unchanged → "Not enough balance".
2. Pay the same request twice → second `payRequest` finds status 'paid' → exception → rollback.

---

## 9. Questions the instructor may ask

1. **Where is the SQL for sending money?** `Bank.transfer`: two `UPDATE wallet` statements and one `INSERT INTO transaction`.
2. **What stops a balance going negative?** `balance >= ?` in the debit `UPDATE` (0 rows changed → exception), and `chk_wallet_balance` in the table.
3. **What happens if the app crashes between the debit and the credit?** Both are in one `@Transactional` method; MySQL never commits half of it, so the debit is undone.
4. **How do you know who is signed in?** `AccountController.login` stores `userId` and `walletId` in the HTTP session; controllers read them with `@SessionAttribute`. `WebConfig` redirects to `/login` when `userId` is missing.
5. **How are PINs stored?** As `SHA2(CONCAT(phone, pin), 256)` in `user.pin_hash` (done by `sp_register_user`). The phone acts as a salt so equal PINs give different hashes. The PIN itself is never stored.
6. **How does lockout work?** `failed_pin_attempts` counts wrong PINs; at `Rules.MAX_WRONG_PIN_ATTEMPTS`, `locked_until` is set to now + `Rules.LOCK_MINUTES`. `login` refuses while `locked_until > NOW()`.
7. **How is SQL injection prevented?** All values are `?` parameters of prepared statements (`JdbcTemplate` methods).
8. **Why is `user` written with backticks?** `USER` and `TRANSACTION` are MySQL keywords (`USER()` is a function, `START TRANSACTION` a statement). Backticks make it clear they are table names.
9. **What is the difference between a CHECK constraint and a trigger here?** A CHECK sees only the row being written (e.g. `chk_transaction_amount`). A trigger can query other rows/tables (e.g. `trg_bis_allocation_ins` sums other users' claims).
10. **Why are user registration and shared wallet creation stored procedures?** Each must create several rows that must exist together (user + wallet; wallet + shared_wallet + owner). The procedure does it in one transaction.
11. **How is a shared wallet "a wallet"?** IS-A: `shared_wallet.shared_wallet_id` is both PK and FK to `wallet.wallet_id`; the balance lives in `wallet`. Trigger `trg_shared_wallet_type_ins` ensures the wallet's type is 'shared'.
12. **Where do roles get checked?** `Bank.checkRole(userId, walletId, Rules.ROLES_THAT_CAN_...)` at the top of the controller method; the template only hides buttons, the Java check is the real protection.
13. **Can a contributor take money out by sending the POST manually?** No: `sendOut` calls `checkRole(..., ROLES_THAT_CAN_SPEND)` → "Only owner or spender members can do this".
14. **How is an expense split?** `Bank.addExpense`: total / number of members, rounded up to cents; every member except the creator gets a `payment_request` to the shared wallet.
15. **What does `FOR UPDATE` do in `payRequest`?** Locks that request row until commit, so two simultaneous payments cannot both see 'pending'.
16. **What is `LAST_INSERT_ID()` and why is it safe?** The auto-increment id from the last INSERT on this connection; inside `@Transactional` all statements share one connection.
17. **What does `v_wallet_activity` return?** One row per wallet per transaction; negative for the sender, positive for the receiver; `other_side` names the other party.
18. **How does a QR request expire?** `expires_at` is set at creation; `Bank.expireOldRequests` marks pending ones past `expires_at` as 'expired' whenever requests are loaded or paid.
19. **Why can't you pay your own QR code?** `Bank.payRequest` refuses it ("You cannot pay your own request"), and underneath `chk_pr_not_self` (`payer_id <> requester_id`) would fail. Opening a QR link never pays: it shows the request with a Pay button.
20. **How is a bill split with friends?** `Bank.startGroupCollection` creates a `bill_split` shared wallet and sets the bill to 'collecting'; others join (`BusinessController.join`) or are invited; each chooses quantities (`Bank.claimItem`, amount = quantity × unit price on the server); each pays owed − paid (`Bank.payBillShare`); the owner settles with `Bank.payBill` once the total is collected, and the wallet closes.
21. **What prevents claiming more than an item has?** The check in `Bank.claimItem` (others' choices + mine ≤ quantity × price, with the item row locked `FOR UPDATE`) and, underneath, the triggers `trg_bis_allocation_ins` / `_upd`.
22. **How are errors shown to the user?** `ErrorHandler.handle` → flash attribute `error` → `layout :: error` fragment on every page.
23. **What is stored about cards?** Brand, last four digits, holder name, expiry. Never the full number (`CardController.add`).
24. **What is the Luhn check?** `Bank.luhnValid`: from the right, double every second digit (subtract 9 if > 9); the sum must be a multiple of 10.
25. **Why does every POST end in `redirect:`?** Post/Redirect/Get: refreshing the page reloads the GET, not the payment.
26. **Where would you add a new page?** A `@GetMapping` method returning the template name, a new `templates/x.html` including `layout :: head` and `layout :: menu('x')`, and a link in `layout.html`'s menu.
27. **How does Thymeleaf get `${w.balance}`?** `w` is a `Map` row from `queryForList`; `w.balance` reads the key `balance`.
28. **What happens to the DB if a CHECK fails in the middle of `Bank.addExpense`?** The `DataAccessException` is a runtime exception, so Spring rolls back the expense and any requests already inserted.
29. **Which transaction types exist and which wallets do they need?** See `chk_transaction_endpoints` (section 3).
30. **Why `BigDecimal` and not `double`?** Exact decimal money arithmetic; MySQL `DECIMAL(14,2)` maps to it.

---

## 10. Practice exercises

Do them on a copy of the database (reset afterwards, section 12). Solutions are in [10b](#10b-solutions).

### Easy (configuration, templates, simple SQL)
- **E1.** Lock accounts after 3 wrong PINs instead of 5.
- **E2.** Make the lock last 10 minutes.
- **E3.** Make open QR requests valid for 2 hours.
- **E4.** Show only 5 transactions on Home.
- **E5.** Change the app's blue to green.
- **E6.** Rename the "Requests" menu link to "Payments".
- **E7.** Change the text under the balance on Home.
- **E8.** Add a "Health" expense category.
- **E9.** Change the "Not enough balance" message to "Insufficient funds".
- **E10.** Show the user's phone number under their name on Home.
- **E11.** Make bill codes 8 characters long.
- **E12.** Change Lina's PIN to 222222 using SQL only.
- **E13.** Unlock a locked user using SQL only.

### Medium (Java + SQL + template together)
- **M1.** Let contributors take money out of shared wallets.
- **M2.** Reject any transfer below 1.00.
- **M3.** Allow only the owner to add expenses.
- **M4.** Round expense shares down instead of up.
- **M5.** Show how many members each wallet has on the Wallets page tiles.
- **M6.** Show the transaction status in every history list.
- **M7.** Refuse PINs made of one repeated digit (e.g. 111111).
- **M8.** Limit card top-ups to 500 per top-up (cash unlimited).
- **M9.** Add a database rule: wallet names need at least 3 characters.
- **M10.** Show the lock's remaining minutes in the "Too many wrong PINs" message.
- **M11.** Let the person who created a request cancel it while it is pending.
- **M12.** Show the shared wallet's total paid expenses under its balance.

### Hard (transactions, triggers, new SQL)
- **H1.** Limit each user to sending 200 per day with Send money.
- **H2.** Charge a 0.50 fee on every Send money, in the same transaction.
- **H3.** Let the owner hand ownership to another member.
- **H4.** Add a database trigger that rejects any single transaction above 10,000.
- **H5.** Block all money movement out of wallets whose status is 'frozen'.
- **H6.** Reverse (refund) a completed transfer.
- **H7.** Add a "Spending by category" page for the signed-in user.
- **H8.** Add a new role 'viewer' that can see a shared wallet but not put money in.
- **H9.** When a member is removed, also cancel their pending expense requests to that wallet.

---

## 10b. Solutions

Restart the app after Java/template changes. Run SQL in MySQL Workbench on database `lamma`.

**E1.** `Rules.java`: `public static final int MAX_WRONG_PIN_ATTEMPTS = 3;`

**E2.** `Rules.java`: `public static final int LOCK_MINUTES = 10;`

**E3.** `Rules.java`: `public static final int QR_REQUEST_VALID_HOURS = 2;`

**E4.** `Rules.java`: `public static final int HOME_HISTORY_ROWS = 5;` (used as `LIMIT ?` in `AccountController.home`).

**E5.** `style.css`, `:root`: `--primary: #16a34a; --primary-hover: #15803d; --primary-soft: #e3f4ea; --hero: #166534;`

**E6.** `layout.html`, fragment `menu`: change the text after `icon-cash` from `Requests` to `Payments`.

**E7.** `home.html`: edit `<small>Available balance · simulated money</small>`.

**E8.** SQL: `INSERT INTO category (name, kind, icon, color) VALUES ('Health', 'expense', 'heart', '#D81B60');` Also add it to the seed `INSERT INTO category` in `lamma_schema.sql` so it survives a reset.

**E9.** `Bank.transfer`: `throw new IllegalStateException("Insufficient funds");`

**E10.** `home.html`, after `<h1 th:text="${user.first_name + ' ' + user.last_name}"></h1>`: `<small th:text="${user.phone}"></small>`

**E11.** `Rules.java`: `BILL_CODE_LENGTH = 8;` (`bill.bill_code` is `VARCHAR(32)`, enough).

**E12.** `UPDATE user SET pin_hash = SHA2(CONCAT(phone, '222222'), 256) WHERE phone = '0790000002';`

**E13.** `UPDATE user SET failed_pin_attempts = 0, locked_until = NULL WHERE phone = '0790000003';`

**M1.** `Rules.ROLES_THAT_CAN_SPEND = List.of("owner", "spender", "contributor");` then in `shared-wallet.html` remove
`th:if="${myRole == 'owner' or myRole == 'spender'}"` from the "Take money out" form and change the expense button
condition `myRole != 'contributor'` to `true` (or remove that part: `th:if="${e.transaction_id == null}"`).

**M2.** `Rules.java`: `public static final BigDecimal MIN_TRANSFER_AMOUNT = new BigDecimal("1.00");` (add `import java.math.BigDecimal;`).
`AccountController.transfer`, first line:
```java
if (amount.compareTo(Rules.MIN_TRANSFER_AMOUNT) < 0) {
    throw new IllegalArgumentException("The minimum transfer is " + Rules.MIN_TRANSFER_AMOUNT);
}
```
(Put it in `Bank.transfer` instead to apply it to every kind of money movement.)

**M3.** `SharedWalletController.addExpense`: replace `bank.checkMember(userId, id);` with
`bank.checkRole(userId, id, Rules.ROLES_THAT_CAN_MANAGE_MEMBERS);` and in `shared-wallet.html` add
`th:if="${myRole == 'owner'}"` to the "New expense" `<form>`.

**M4.** `Bank.addExpense`: `RoundingMode.UP` → `RoundingMode.DOWN`.

**M5.** `SharedWalletController.list`, add to the SELECT list:
`(SELECT COUNT(*) FROM shared_wallet_member x WHERE x.shared_wallet_id = s.shared_wallet_id) AS member_count`
and in `shared-list.html` inside the tile: `<small th:text="${w.member_count + ' members'}"></small>`.

**M6.** In `lamma_schema.sql`, view `v_wallet_activity`: add `t.status` after `t.created_at` in **both** SELECTs
(the UNION needs the same columns), then run only the `DROP VIEW IF EXISTS v_wallet_activity; CREATE VIEW ...` part.
In `layout.html` fragment `history`, add `<span class="badge" th:classappend="${t.status}" th:text="${t.status}"></span>` inside `.what`.

**M7.** `AccountController.register`, after the length check:
```java
boolean allSame = true;
for (int i = 1; i < pin.length(); i++) {
    if (pin.charAt(i) != pin.charAt(0)) {
        allSame = false;
    }
}
if (allSame) {
    throw new IllegalArgumentException("Choose a PIN that is not one repeated digit");
}
```

**M8.** `Rules.java`: `public static final BigDecimal MAX_CARD_TOP_UP = new BigDecimal("500");`
`AccountController.topUp`, inside `if (cardId != null) { ... }`:
```java
if (amount.compareTo(Rules.MAX_CARD_TOP_UP) > 0) {
    throw new IllegalArgumentException("Card top-ups are limited to " + Rules.MAX_CARD_TOP_UP);
}
```

**M9.** SQL: `ALTER TABLE wallet ADD CONSTRAINT chk_wallet_name CHECK (CHAR_LENGTH(name) >= 3);`
Add the same line inside `CREATE TABLE wallet` in `lamma_schema.sql`. Creating a shared wallet called "AB" now shows
"Check constraint 'chk_wallet_name' is violated." No Java change.

**M10.** `AccountController.login`, replace the locked check with a query that returns the minutes left
(a list, because there is no row when the user is not locked):
```java
List<Integer> minutesLeft = db.queryForList(
        "SELECT TIMESTAMPDIFF(MINUTE, NOW(), locked_until) + 1 FROM `user` WHERE user_id = ? AND locked_until > NOW()",
        Integer.class, userId);
if (!minutesLeft.isEmpty()) {
    throw new IllegalStateException("Too many wrong PINs. Try again in " + minutesLeft.get(0) + " minutes.");
}
```
(add `import java.util.List;`).

**M11.** `RequestController`, new method:
```java
@PostMapping("/requests/{id}/cancel")
public String cancel(@SessionAttribute Long userId, @PathVariable Long id) {
    db.update("UPDATE payment_request SET status = 'cancelled', responded_at = NOW() " +
              "WHERE request_id = ? AND requester_id = ? AND status = 'pending'", id, userId);
    return "redirect:/requests";
}
```
`requests.html`, "Sent by me" table: add a `<td>` with
`<form th:if="${r.status == 'pending'}" method="post" th:action="@{/requests/{id}/cancel(id=${r.request_id})}"><button class="small secondary">Cancel</button></form>`
(and a matching empty `<th>`). `'cancelled'` already exists in the status ENUM.

**M12.** `SharedWalletController.view`:
```java
model.addAttribute("paidExpenses", db.queryForObject(
        "SELECT COALESCE(SUM(total_amount), 0) FROM expense WHERE shared_wallet_id = ? AND transaction_id IS NOT NULL",
        BigDecimal.class, id));
```
`shared-wallet.html`, in the hero: `<small th:text="${'Paid expenses $' + paidExpenses}"></small>`.

**H1.** `Rules.java`: `public static final BigDecimal DAILY_SEND_LIMIT = new BigDecimal("200");`
`AccountController.transfer`, before `bank.transfer(...)`:
```java
BigDecimal sentToday = db.queryForObject(
        "SELECT COALESCE(SUM(amount), 0) FROM `transaction` " +
        "WHERE sender_wallet_id = ? AND transaction_type = 'transfer' AND created_at >= CURDATE()",
        BigDecimal.class, walletId);
if (sentToday.add(amount).compareTo(Rules.DAILY_SEND_LIMIT) > 0) {
    throw new IllegalStateException("Daily limit is " + Rules.DAILY_SEND_LIMIT + ", already sent " + sentToday);
}
```
Note: contributions to shared wallets are also type 'transfer', so they count too. For a race-free version, move this into
a `@Transactional` Bank method and lock the wallet first (`SELECT balance FROM wallet WHERE wallet_id = ? FOR UPDATE`).

**H2.** `Bank.java`, new method:
```java
// Send money plus a fixed fee that leaves Lamma. Both succeed or neither.
@Transactional
public void sendWithFee(Long fromWallet, Long toWallet, BigDecimal amount, Long categoryId) {
    transfer(fromWallet, toWallet, amount, "transfer", categoryId);
    transfer(fromWallet, null, Rules.TRANSFER_FEE, "withdrawal", null);
}
```
`Rules.java`: `public static final BigDecimal TRANSFER_FEE = new BigDecimal("0.50");`
`AccountController.transfer`: call `bank.sendWithFee(walletId, receiverWallet, amount, categoryId);`.
If the user can pay the amount but not the fee, the second `transfer` throws and the first is rolled back.
('withdrawal' has only a sender, which matches `chk_transaction_endpoints`.)

**H3.** `Bank.java`:
```java
// The owner becomes a spender and the chosen member becomes the owner, together.
@Transactional
public void transferOwnership(Long ownerId, Long walletId, Long newOwnerId) {
    checkRole(ownerId, walletId, Rules.ROLES_THAT_CAN_MANAGE_MEMBERS);
    checkMember(newOwnerId, walletId);
    db.update("UPDATE shared_wallet_member SET member_role = 'spender' WHERE user_id = ? AND shared_wallet_id = ?",
            ownerId, walletId);
    db.update("UPDATE shared_wallet_member SET member_role = 'owner' WHERE user_id = ? AND shared_wallet_id = ?",
            newOwnerId, walletId);
}
```
`SharedWalletController`: `@PostMapping("/shared/{id}/members/{memberId}/owner")` calling it, then `redirect:/shared/{id}`.
`shared-wallet.html`: one more small form per member row (inside the owner-only `<td>`), posting to that URL.

**H4.** Run in MySQL (and add to the triggers section of `lamma_schema.sql`, inside the `DELIMITER $$` block):
```sql
DELIMITER $$
CREATE TRIGGER trg_transaction_max_amount
BEFORE INSERT ON `transaction`
FOR EACH ROW
BEGIN
  IF NEW.amount > 10000 THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'A single transaction cannot exceed 10000';
  END IF;
END$$
DELIMITER ;
```
Try a top-up of 20000: `Bank.transfer` has already changed the balance when the INSERT fails, but the exception rolls
the whole `@Transactional` method back, so the balance is restored. This is a good live demonstration of rollback.

**H5.** `Bank.transfer`, debit statement: `"UPDATE wallet SET balance = balance - ? WHERE wallet_id = ? AND balance >= ? AND status = 'active'"`
and the message `"Not enough balance, or the wallet is not active"`. Freeze one: `UPDATE wallet SET status = 'frozen' WHERE wallet_id = 4;`

**H6.** `Bank.java`:
```java
// Sends the money back and marks the original transaction as reversed.
@Transactional
public void reverseTransfer(Long transactionId) {
    Map<String, Object> original = db.queryForMap(
            "SELECT * FROM `transaction` WHERE transaction_id = ? FOR UPDATE", transactionId);
    if (!original.get("status").equals("completed") || !original.get("transaction_type").equals("transfer")) {
        throw new IllegalStateException("Only completed transfers can be reversed");
    }
    transfer((Long) original.get("receiver_wallet_id"), (Long) original.get("sender_wallet_id"),
            (BigDecimal) original.get("amount"), "transfer", null);
    db.update("UPDATE `transaction` SET status = 'reversed' WHERE transaction_id = ?", transactionId);
}
```
Call it from a new `@PostMapping`. If the receiver has already spent the money, `transfer` throws and nothing changes.

**H7.** `AccountController`:
```java
@GetMapping("/spending")
public String spending(@SessionAttribute Long walletId, Model model) {
    model.addAttribute("rows", db.queryForList(
            "SELECT COALESCE(category, 'No category') AS category, -SUM(amount) AS total " +
            "FROM v_wallet_activity WHERE wallet_id = ? AND amount < 0 " +
            "GROUP BY category ORDER BY total DESC", walletId));
    return "spending";
}
```
New `templates/spending.html` (copy `cards.html`'s head/menu lines) with a table over `${rows}`; add a link in `layout.html`'s menu.

**H8.**
1. SQL (and `lamma_schema.sql`): `ALTER TABLE shared_wallet_member MODIFY member_role ENUM('owner','spender','contributor','viewer') NOT NULL DEFAULT 'contributor';`
   and `ALTER TABLE shared_wallet_invitation MODIFY member_role ENUM('spender','contributor','viewer') NOT NULL DEFAULT 'contributor';`
2. `Rules.java`: `ROLES_THAT_CAN_BE_GIVEN = List.of("spender", "contributor", "viewer");` and a new
   `ROLES_THAT_CAN_PUT_MONEY_IN = List.of("owner", "spender", "contributor");`
3. `SharedWalletController.contribute` and `addExpense`: replace `bank.checkMember(userId, id)` with `bank.checkRole(userId, id, Rules.ROLES_THAT_CAN_PUT_MONEY_IN)`.
4. `shared-wallet.html`: add `<option value="viewer">` to both role selects; hide "Put money in" and "New expense" with `th:if="${myRole != 'viewer'}"`.

**H9.** `SharedWalletController.remove`: wrap in a `@Transactional` Bank method:
```java
@Transactional
public void removeMember(Long walletId, Long memberId) {
    db.update("DELETE FROM shared_wallet_member WHERE user_id = ? AND shared_wallet_id = ? AND member_role <> 'owner'",
            memberId, walletId);
    db.update("UPDATE payment_request SET status = 'cancelled', responded_at = NOW() " +
              "WHERE payer_id = ? AND destination_wallet_id = ? AND status = 'pending'", memberId, walletId);
}
```
and call `bank.removeMember(id, memberId)` after the `checkRole` line.

---

## 11. Demonstration scenario

All people and businesses are fictional. Every balance below was produced by running these steps against the app.
Category choices are made by name in the dropdowns.

**Setup:** reset the database (section 12), start the app, open http://localhost:8080.
Use a second browser (or a private window) for the second user, so both stay signed in.

| # | Who | Action | Result |
|---|---|---|---|
| 1 | Ahmad (0790000001 / 123456) | Cards → add "Ahmad Saleh", `4242 4242 4242 4242`, expiry 2029-05 | Visa •••• 4242 shown |
| 2 | Ahmad | Home → Add money 100, source Visa •••• 4242 | Ahmad $100.00 |
| 3 | Ahmad | Send money to 0790000002, 15, category Shopping | Ahmad $85.00, Lina $15.00 |
| 4 | Ahmad | Wallets → New shared wallet → General, "Apartment", "Rent and bills" | Ahmad is owner |
| 5 | Ahmad | Apartment → Invite 0790000002 as Spender, 0790000003 as Contributor | Both listed as "invited" |
| 6 | Lina (0790000002) | Home shows "1 invitation(s) waiting"; Wallets → Accept | Lina is spender |
| 7 | Omar (0790000003) | Wallets → Accept; Home → Add money 50 (Cash) | Omar $50.00 |
| 8 | Ahmad | Apartment → Put money in 60 | Ahmad $25.00, Apartment $60.00 |
| 9 | Ahmad | New expense "Electricity", 45, Transport/Bills, Monthly, a date | Lina and Omar each get a request of $15.00 |
| 10 | Lina, Omar | Requests → Pay | Lina $0.00, Omar $35.00, Apartment $90.00 |
| 11 | Lina (spender) | Apartment → Expenses → Pay from wallet | Apartment $45.00, expense "paid" |
| 12 | Omar (contributor) | Apartment: no "Take money out" button | Roles enforced (a forced POST gives "Only owner or spender members can do this") |
| 13 | Omar | Requests → Request money, phone empty, 5, "Coffee" | QR code shown in "Sent by me" |
| 14 | Ahmad | Requests → Pay a QR code with Omar's code → check the request → Pay | Ahmad $20.00, Omar $40.00 |
| 15 | Ahmad | Settings → Register a business "Blue Cafe", "Blue Cafe LLC", Restaurant; Issue bill `Burger, 2, 4.50` / `Juice, 2, 2.00` | Bill total $13.00, code shown |
| 16 | Lina | Open bill (round receipt button in the menu) with the code → Split with others → Start splitting | Bill "collecting"; wallet "Bill <code>", Lina owner |
| 17 | Omar | Open the bill → Join the split | Omar contributor |
| 18 | Lina, Omar | You had: Burger 1, Juice 1 (Save each) | Each owes $6.50; a third Burger is refused |
| 19 | Lina | Home → Add money 20 (Cash); bill → Pay my share: $6.50 | |
| 20 | Omar | Bill → Pay my share: $6.50 | Collected $13.00, both "paid" |
| 21 | Lina | Bill → Pay $13.00 to Blue Cafe | Bill paid; Blue Cafe $13.00; collection closed |
| 22 | Ahmad | Send money 1000 to Lina | "Not enough balance" (rollback) |

Final balances: Ahmad $20.00, Lina $13.50, Omar $33.50, Apartment $45.00, Blue Cafe $13.00, bill wallet $0.00.

Things to show in MySQL during the demo:
```sql
SELECT * FROM v_wallet_activity WHERE wallet_id = 4 ORDER BY created_at;   -- Apartment history
SELECT user_id, member_role FROM shared_wallet_member WHERE shared_wallet_id = 4;
SELECT request_id, payer_id, amount, status, qr_token FROM payment_request;
SELECT transaction_id, transaction_type, sender_wallet_id, receiver_wallet_id, card_id, amount FROM `transaction`;
SELECT phone, LEFT(pin_hash, 16) AS pin_hash_start, failed_pin_attempts, locked_until FROM `user`;
```
Lockout demo: sign in as Omar with a wrong PIN 5 times → locked; unlock with
`UPDATE user SET failed_pin_attempts = 0, locked_until = NULL WHERE phone = '0790000003';`

---

## 12. Resetting the demo database

`lamma_schema.sql` deletes **everything** in the `lamma` database (views, tables, procedures) and recreates it with
only the categories and the 3 demo users. Use it on your demo machine only.

1. (Optional) keep a copy of the current data:
   `mysqldump -u root -p lamma > lamma_backup.sql`
2. Reset, either way:
   - **MySQL Workbench:** File → Open SQL Script → `lamma_schema.sql` → run all (lightning icon).
   - **Command line:** `mysql -u root -p < lamma_schema.sql`
3. Check:
   ```sql
   SELECT user_id, phone, first_name FROM lamma.user;   -- 3 rows
   SELECT COUNT(*) FROM lamma.`transaction`;             -- 0
   ```
4. In the browser, **Sign out** and sign in again (the session still holds old ids). The app does not need a restart.

To restore the backup instead: `mysql -u root -p lamma < lamma_backup.sql`.
