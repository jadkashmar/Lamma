# Lamma

Money management and transfers app for the Database Systems course.
Java (Spring Boot) backend, plain HTML + CSS pages, MySQL database.

> **This version** combines the base app with Member 3's page design (light theme only, dialogs without
> JavaScript), four bug fixes (changing a bill claim, "this item is not on this bill", "you cannot pay your own
> request", amounts with at most 2 decimals), "Pay my share" on bills and "Withdraw" for business owners.
> An existing `lamma` database only needs `fix_allocation_trigger.sql` run once (a new one gets it from
> `lamma_schema.sql`). The original version is kept in git as branch `original-version`.

## Run it

1. **Create the database.** Open `lamma_schema.sql` in MySQL Workbench and run all of it
   (or `mysql -u root -p < lamma_schema.sql`). It creates the `lamma` database, all tables,
   triggers, procedures, views, categories and three demo users.
2. **Set your MySQL password** in `src/main/resources/application.properties`.
3. **Start the app:** `mvn spring-boot:run` (or run `LammaApplication` from IntelliJ).
4. Open http://localhost:8080 and sign in with a demo phone number and the PIN `123456`:
   `0790000001` (Ahmad), `0790000002` (Lina), `0790000003` (Omar).
   A test card number that passes the card check: `4242 4242 4242 4242`.

**For the demo:** read [`DEMO_GUIDE.md`](DEMO_GUIDE.md): architecture, every feature traced to its code,
the SQL, the business rules, likely questions, practice exercises and a step-by-step demo scenario.
The CDM/LDM diagrams are in [`docs/`](docs/) (`Lamma_CDM_LDM.drawio` opens in draw.io).

## Where things are

| File | What it does |
|---|---|
| `lamma_schema.sql` | The whole database: tables, constraints, triggers, procedures, views, starting data |
| `src/main/java/lamma/Rules.java` | Business rules you can change: PIN length, lockout, which roles can do what, QR validity, code lengths |
| `src/main/java/lamma/Bank.java` | Every operation that changes several tables at once (transfers, paying requests, bills...). Each one is a single database transaction. |
| `src/main/java/lamma/AccountController.java` | Sign in with PIN, register, Home page, add money, send money |
| `src/main/java/lamma/CardController.java` | Saved bank cards (only brand + last 4 digits are stored) |
| `src/main/java/lamma/SharedWalletController.java` | Shared wallets, invitations, roles, money in/out, expenses |
| `src/main/java/lamma/RequestController.java` | Payment requests and QR codes |
| `src/main/java/lamma/BusinessController.java` | Businesses, bills, claiming items, paying bills |
| `src/main/java/lamma/WebConfig.java` | Sends you to the login page if you are not logged in |
| `src/main/java/lamma/ErrorHandler.java` | Shows any error (including MySQL constraint errors) at the top of the page |
| `src/main/resources/templates/layout.html` | Pieces every page uses: sidebar menu, error box, history list, icons |
| `src/main/resources/templates/*.html` | The pages |
| `src/main/resources/static/style.css` | The styling (light theme only, blue and white; dialogs use the HTML `popover` attribute, no JavaScript) |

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
- **Add a menu link:** add an `<a>` in the `menu` part of `layout.html`; pages pass their name, e.g. `menu('cards')`, to highlight their link.
- **Change a colour:** edit the variables at the top of `style.css` (`--primary`, `--hero`, ...).
- **Change who may do something in a shared wallet:** change the role lists in `Rules.java` (`ROLES_THAT_CAN_SPEND`, `ROLES_THAT_CAN_MANAGE_MEMBERS`), and the matching `th:if` in `shared-wallet.html` that shows the button.
- **Change a limit (wrong PINs, lock minutes, QR hours...):** change the number in `Rules.java` and restart.

## Features (and the tables they use)

- Register / sign in with phone + 6-digit PIN, locked for 5 minutes after 5 wrong PINs: `user` (`pin_hash`, `failed_pin_attempts`, `locked_until`), `wallet` (procedure `sp_register_user`)
- Home: add money (cash or a saved card), send money with a category, history: `wallet`, `transaction`, `category`, `payment_card`, view `v_wallet_activity`
- Cards: save a card (Luhn check, expiry check): `payment_card`
- Shared wallets: create (optionally a gift for someone), contribute: `shared_wallet`, `shared_wallet_member` (procedure `sp_create_shared_wallet`)
- Invitations: the owner invites by phone with a role; the person accepts or declines: `shared_wallet_invitation`
- Roles: owner (everything), spender (can also take money out and pay expenses), contributor (puts money in, adds expenses). The owner changes roles and removes members; others can leave: `shared_wallet_member.member_role`
- Take money out of a shared wallet, to yourself or to someone's phone (owner/spender): `transaction`
- Expenses in a shared wallet: split equally into payment requests, pay from the wallet: `expense`, `payment_request`
- Payment requests: to a person, or an open QR code valid for 24 hours: `payment_request`
- Businesses: create (gets its own wallet), issue bills with items, withdraw the business wallet's money to the owner's personal wallet: `business`, `bill`, `bill_item`, `transaction`
- Bills: open by code, claim items, pay alone or collect through a shared wallet (each person pays their claimed share with "Pay my share"): `bill_item_selection`, `bill`
