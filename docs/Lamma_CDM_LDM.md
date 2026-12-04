# Lamma: updated CDM and LDM

The diagrams are in `Lamma_CDM_LDM.drawio` (open it in draw.io: page **CDM** and page **LDM**).
Everything added for the new features is drawn in **green**. This file is the same model written as text.

New compared to the original diagram:
- USER gets `pin_hash`, `failed_pin_attempts`, `locked_until` (PIN sign-in with lockout).
- New entity PAYMENT_CARD with associations SAVES (to USER) and FUNDED_BY (to TRANSACTION).
- New entity SHARED_WALLET_INVITATION with associations INVITES_TO (to SHARED_WALLET),
  IS_INVITED and SENDS_INVITATION (both to USER).
- MEMBER_OF.member_role values are now `owner / spender / contributor` (were `owner / admin / member`).

---

## CDM

Cardinalities are written `(min,max)` next to each entity: how many times one occurrence of that
entity takes part in the association.

### Entities (identifier underlined in the diagram, first in each list)

| Entity | Attributes |
|---|---|
| USER | **user_id**, phone, first_name, last_name, *pin_hash*, *failed_pin_attempts*, *locked_until* |
| WALLET | **wallet_id**, name, balance, wallet_type, status |
| SHARED_WALLET (IS-A WALLET) | purpose, description, target_amount |
| BUSINESS | **business_id**, display_name, legal_name, industry, status |
| CATEGORY | **category_id**, name, kind, icon, color |
| TRANSACTION | **transaction_id**, reference_code, amount, transaction_type, status, created_at, completed_at |
| EXPENSE | **expense_id**, title, total_amount, split_method, billing_period, expense_date, notes, created_at, confirmed_at |
| PAYMENT_REQUEST | **request_id**, amount, description, status, qr_type, qr_token, due_date, created_at, responded_at, expires_at |
| BILL | **bill_id**, bill_code, external_bill_id, total_amount, status, created_at, paid_at |
| BILL_ITEM | **item_id**, name, quantity, unit_price |
| *PAYMENT_CARD* (new) | **card_id**, holder_name, brand, last_four, expiry_month, expiry_year, added_at |
| *SHARED_WALLET_INVITATION* (new) | **invitation_id**, member_role, status, created_at, responded_at |

### Associations

| Association | Side A | Side B | Attributes |
|---|---|---|---|
| HAS_PERSONAL_WALLET | USER (1,1) | WALLET (0,1) | |
| OWNS | USER (0,n) | BUSINESS (1,1) | |
| HAS_WALLET | BUSINESS (1,1) | WALLET (0,1) | |
| IS-A | SHARED_WALLET | WALLET | (specialisation) |
| MEMBER_OF | USER (0,n) | SHARED_WALLET (1,n) | member_role, joined_at |
| INTENDED_FOR | USER (0,n) | SHARED_WALLET (0,1) | |
| SENDS | WALLET (0,n) | TRANSACTION (0,1) | |
| RECEIVES | WALLET (0,n) | TRANSACTION (0,1) | |
| CLASSIFIED_AS | CATEGORY (0,n) | TRANSACTION (0,1) | |
| CLASSIFIED_AS | CATEGORY (0,n) | EXPENSE (0,1) | |
| HAS_EXPENSE | SHARED_WALLET (0,n) | EXPENSE (0,1) | |
| PAID_THROUGH | TRANSACTION (0,1) | EXPENSE (0,1) | |
| GENERATES | EXPENSE (0,n) | PAYMENT_REQUEST (0,1) | |
| SETTLED_BY | TRANSACTION (0,1) | PAYMENT_REQUEST (0,1) | |
| DESTINED_FOR | WALLET (0,n) | PAYMENT_REQUEST (1,1) | |
| CREATES | USER (0,n) | PAYMENT_REQUEST (1,1) | |
| RECEIVES | USER (0,n) | PAYMENT_REQUEST (0,1) | |
| ISSUES | BUSINESS (0,n) | BILL (1,1) | |
| COLLECTED_THROUGH | SHARED_WALLET (0,1) | BILL (0,1) | |
| PAID_THROUGH | TRANSACTION (0,1) | BILL (0,1) | |
| CONTAINS | BILL (1,n) | BILL_ITEM (1,1) | |
| SELECTS | USER (0,n) | BILL_ITEM (0,n) | allocated_amount |
| *SAVES* (new) | USER (0,n) | PAYMENT_CARD (1,1) | |
| *FUNDED_BY* (new) | PAYMENT_CARD (0,n) | TRANSACTION (0,1) | |
| *INVITES_TO* (new) | SHARED_WALLET (0,n) | SHARED_WALLET_INVITATION (1,1) | |
| *IS_INVITED* (new) | USER (0,n) | SHARED_WALLET_INVITATION (1,1) | |
| *SENDS_INVITATION* (new) | USER (0,n) | SHARED_WALLET_INVITATION (1,1) | |

Why the invitation is an entity and not an association like MEMBER_OF: it involves two different
users (who invites, who is invited) and the same person can be invited again after declining,
so each invitation needs its own identifier.

---

## LDM (relational schema)

`PK` primary key, `FK → TABLE` foreign key, `UQ` unique. Arrows in the diagram go from the primary key
to the foreign key that references it.

- **USER** (<u>user_id</u> PK, phone UQ, first_name, last_name, *pin_hash*, *failed_pin_attempts*, *locked_until* nullable)
- **WALLET** (<u>wallet_id</u> PK, personal_user_id FK → USER UQ nullable, name, balance, wallet_type, status)
- **SHARED_WALLET** (<u>shared_wallet_id</u> PK, FK → WALLET, gift_recipient_id FK → USER nullable, purpose, description, target_amount)
- **SHARED_WALLET_MEMBER** (<u>user_id</u> PK, FK → USER, <u>shared_wallet_id</u> PK, FK → SHARED_WALLET, member_role, joined_at)
- *SHARED_WALLET_INVITATION* (<u>invitation_id</u> PK, shared_wallet_id FK → SHARED_WALLET, invited_user_id FK → USER, invited_by_id FK → USER, member_role, status, created_at, responded_at nullable)
- **BUSINESS** (<u>business_id</u> PK, owner_user_id FK → USER, wallet_id FK → WALLET UQ not null, display_name, legal_name, industry, status)
- **CATEGORY** (<u>category_id</u> PK, name, kind, icon, color)
- *PAYMENT_CARD* (<u>card_id</u> PK, user_id FK → USER, holder_name, brand, last_four, expiry_month, expiry_year, added_at)
- **TRANSACTION** (<u>transaction_id</u> PK, sender_wallet_id FK → WALLET nullable, receiver_wallet_id FK → WALLET nullable, category_id FK → CATEGORY nullable, *card_id FK → PAYMENT_CARD nullable*, reference_code UQ, amount, transaction_type, status, created_at, completed_at)
- **EXPENSE** (<u>expense_id</u> PK, shared_wallet_id FK → SHARED_WALLET, category_id FK → CATEGORY, transaction_id FK → TRANSACTION UQ, title, total_amount, split_method, billing_period, expense_date, notes, created_at, confirmed_at)
- **PAYMENT_REQUEST** (<u>request_id</u> PK, requester_id FK → USER, payer_id FK → USER nullable, destination_wallet_id FK → WALLET, expense_id FK → EXPENSE, transaction_id FK → TRANSACTION UQ, amount, description, status, qr_type, qr_token UQ nullable, due_date, created_at, responded_at, expires_at)
- **BILL** (<u>bill_id</u> PK, business_id FK → BUSINESS, shared_wallet_id FK → SHARED_WALLET UQ, transaction_id FK → TRANSACTION UQ, bill_code UQ, external_bill_id, total_amount, status, created_at, paid_at)
- **BILL_ITEM** (<u>item_id</u> PK, bill_id FK → BILL, name, quantity, unit_price)
- **BILL_ITEM_SELECTION** (<u>user_id</u> PK, FK → USER, <u>item_id</u> PK, FK → BILL_ITEM, allocated_amount)

How each CDM association became a column or a table:
- (1,1)/(0,1) – (0,n) associations become a foreign key on the (x,1) side, e.g. SAVES → `payment_card.user_id`,
  FUNDED_BY → `transaction.card_id` (nullable because only card top-ups have one).
- The three invitation associations become the foreign keys `shared_wallet_id`, `invited_user_id` and `invited_by_id`.
- (0,n) – (0,n) / (1,n) associations with attributes become their own table: MEMBER_OF → SHARED_WALLET_MEMBER,
  SELECTS → BILL_ITEM_SELECTION.
- IS-A: SHARED_WALLET's primary key is also a foreign key to WALLET.

Small correction compared to the old LDM: `user.phone` is marked UQ, because the database has always had a
unique constraint on it (`uq_user_phone`).
