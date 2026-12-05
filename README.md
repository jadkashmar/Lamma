# Lamma

Money management and transfers app for the Database Systems course.
Java (Spring Boot) backend, plain HTML + CSS pages, MySQL database.

## Run it

1. **Create the database.** Open `lamma_schema.sql` in MySQL Workbench and run all of it
   (or `mysql -u root -p < lamma_schema.sql`). It creates the `lamma` database, all tables,
   triggers, procedures, views, categories and three demo users.
   **Already created the database before?** Run only `fix_allocation_trigger.sql` once
   (`mysql -u root -p < fix_allocation_trigger.sql`, or open it in Workbench and run all). It replaces one trigger
   so that changing your own bill item choice works; it does not touch any data.
2. **Set your MySQL password** in `src/main/resources/application.properties`.
3. **Start the app:** `mvn spring-boot:run` (or run `LammaApplication` from IntelliJ).
4. Open http://localhost:8080 and sign in with a demo phone number and the PIN `123456`:
   `0790000001` (Ahmad), `0790000002` (Lina), `0790000003` (Omar). These are personal accounts with older 10-digit numbers: they still sign in and receive money, but new accounts need an 8-digit Lebanese mobile number, e.g. `71 234 567`.
   To try the business side, choose **Create an account → Personal + Business** (it creates the user and their first business), or sign in and use **Settings → Register a business**.
   A test card number that passes the card check: `4242 4242 4242 4242`.

**For the demo:** read [`DEMO_GUIDE.md`](DEMO_GUIDE.md): architecture, every feature traced to its code,
the SQL, the business rules, likely questions, practice exercises and a step-by-step demo scenario.
The CDM/LDM diagrams are in [`docs/`](docs/) (`Lamma_CDM_LDM.drawio` opens in draw.io).

## Where things are

| File | What it does |
|---|---|
| `lamma_schema.sql` | The whole database: tables, constraints, triggers, procedures, views, starting data |
| `src/main/java/lamma/Rules.java` | Business rules you can change: PIN length, lockout, phone number format, which roles can do what, QR validity, code lengths |
| `src/main/java/lamma/Bank.java` | Every operation that changes several tables at once (transfers, paying requests, bills...). Each one is a single database transaction. Also `isBusinessAccount` / `checkBusinessAccount`. |
| `src/main/java/lamma/AccountController.java` | Sign in with PIN, create a personal or business account, Home page, add money, send money, Settings (name, phone, PIN) |
| `src/main/java/lamma/CardController.java` | Saved bank cards (only brand + last 4 digits are stored); add in a dialog, remove a card never used for a top-up |
| `src/main/java/lamma/SharedWalletController.java` | Wallets page, shared wallets, invitations, roles, money in/out, expenses |
| `src/main/java/lamma/RequestController.java` | Payment requests and QR codes |
| `src/main/java/lamma/BusinessController.java` | Businesses (business accounts only), bills, paying or splitting a bill |
| `src/main/java/lamma/WebConfig.java` | Sends you to the login page if you are not logged in; refuses a money form sent twice (`formToken`); adds the notifications to every page |
| `src/main/java/lamma/ErrorHandler.java` | Shows any error (including MySQL constraint errors) on the page, or inside the dialog the form came from |
| `src/main/resources/templates/layout.html` | Pieces every page uses: menu (Home, Wallets, Requests, Settings), Open bill button + dialog, notification bell + dialog, toast area, error box, history list, icons |
| `src/main/resources/templates/*.html` | The pages (`login.html` has the Sign in and Create account views, `settings.html` is Settings) |
| `src/main/resources/static/style.css` | The styling (same colours as the old app). Light and dark colours are both in the variables at the top. |
| `src/main/resources/static/app.js` | The little JavaScript: theme and accessibility preferences, dialogs, PIN confirmation, no double submit, toasts, notification read/unread (saved in the browser) |

## How a request flows

Browser form → `@PostMapping` method in a controller → SQL through `JdbcTemplate` (`db.update(...)`,
`db.queryForList(...)`) → redirect back to a page → `@GetMapping` method loads data with `SELECT`s and puts it
in the `Model` → the HTML template shows it with `th:text` / `th:each`.

Rows come back as `Map<String, Object>`, so in a template `${user.first_name}` is simply the
`first_name` column of that row.

## Common changes

- **Show another column on a page:** add it to the `SELECT` in the controller, then add a `<td th:text="${row.column_name}">` in the template.
- **Add a field to a form:** add the `<input name="x">` in the template, then a `@RequestParam String x` parameter in the controller method and use it in the SQL.
- **Add a new page:** add a `@GetMapping("/something")` method that returns `"something"`, and create `templates/something.html` (copy an existing page for the menu).
- **Add a menu link:** add an `<a>` in the `menu` part of `layout.html`; pages pass their name, e.g. `menu('settings')`, to highlight their link.
- **Change a colour:** edit the variables at the top of `style.css` (`--primary`, `--hero`, ...). Each is `light-dark(light mode colour, dark mode colour)`.
- **Put a form in a dialog:** a `<dialog id="x">` with the form inside, and a `<button type="button" data-open="x">` to open it (see `home.html`).
- **Change who may do something in a shared wallet:** change the role lists in `Rules.java` (`ROLES_THAT_CAN_SPEND`, `ROLES_THAT_CAN_MANAGE_MEMBERS`), and the matching `th:if` in `shared-wallet.html` that shows the button.
- **Change a limit (wrong PINs, lock minutes, QR hours...):** change the number in `Rules.java` and restart.

## Features (and the tables they use)

- Create account / sign in with phone + 6-digit PIN, locked for 5 minutes after 5 wrong PINs: `user` (`pin_hash`, `failed_pin_attempts`, `locked_until`), `wallet` (procedure `sp_register_user`)
- Personal or business account: a business account is a user who owns a business (`business.owner_user_id`); only they can open the Business pages
- Home: balance, Send money and Add money dialogs (cash or a saved card), history: `wallet`, `transaction`, `category`, `payment_card`, view `v_wallet_activity`
- Settings: name, phone number and PIN (`user`), cards, business, appearance and accessibility (saved in the browser, not the database)
- Cards: save a card (Luhn check, expiry check), remove a card that was never used to add money: `payment_card`
- Notifications (bell): money received, requests, invitations and gifts, built from existing rows (no notification table); read/unread is kept in the browser per user: `transaction`, `payment_request`, `shared_wallet_invitation`, `shared_wallet`
- Toasts: short "it worked" messages after an action; errors stay in the form
- Shared wallets: create a General wallet or a Gift for someone (who sees it read-only under "Gifts for you" and receives it when the organiser gives it); each kind shows only its own actions (`shared_wallet.purpose`): `shared_wallet`, `shared_wallet_member` (procedure `sp_create_shared_wallet`)
- Invitations: the owner invites by phone with a role; the person accepts or declines: `shared_wallet_invitation`
- Roles: owner (everything), spender (can also take money out and pay expenses), contributor (puts money in, adds expenses). The owner changes roles and removes members; others can leave: `shared_wallet_member.member_role`
- Take money out of a shared wallet, to yourself or to someone's phone (owner/spender): `transaction`
- Expenses in a shared wallet: split equally or by a custom amount per member into payment requests, pay from the wallet: `expense`, `payment_request`
- Payment requests: to a person, or an open QR code valid for 24 hours, with an optional pay-by date; the requester can cancel a pending one: `payment_request`
- QR codes (ZXing, drawn on demand, never stored) for requests, bills and invitations: the link opens the request, bill or invitation to check first; paying, joining or accepting is still a button
- Businesses (business accounts): create (gets its own wallet), issue bills with items: `business`, `bill`, `bill_item`
- Bills: open by code, pay the full bill, or split it: join, choose how many of each item you had, pay your share, then the starter pays the business from the bill's collection wallet: `bill`, `bill_item`, `bill_item_selection`, `shared_wallet` (`bill_split`)
