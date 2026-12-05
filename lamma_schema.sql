-- =====================================================================
--  Lamma: money management & transfers
--  Physical schema (DDL) for MySQL 8.0.16+  (CHECK constraints need 8.0.16)
--  Engine: InnoDB, charset utf8mb4
--
--  Tables follow the LDM, plus three additions from the old app:
--  PIN sign-in (user.pin_hash), SHARED_WALLET_INVITATION and PAYMENT_CARD. `user` and `transaction` are quoted
--  with backticks because both are SQL keywords.
-- =====================================================================

CREATE DATABASE IF NOT EXISTS lamma
  DEFAULT CHARACTER SET utf8mb4
  DEFAULT COLLATE utf8mb4_unicode_ci;   -- also works on MariaDB / XAMPP
USE lamma;

-- Re-runnable: drop in reverse dependency order.
DROP VIEW IF EXISTS v_wallet_activity;
DROP VIEW IF EXISTS v_wallet_name;
SET FOREIGN_KEY_CHECKS = 0;
DROP TABLE IF EXISTS bill_item_selection;
DROP TABLE IF EXISTS bill_item;
DROP TABLE IF EXISTS bill;
DROP TABLE IF EXISTS payment_request;
DROP TABLE IF EXISTS expense;
DROP TABLE IF EXISTS `transaction`;
DROP TABLE IF EXISTS payment_card;
DROP TABLE IF EXISTS category;
DROP TABLE IF EXISTS business;
DROP TABLE IF EXISTS shared_wallet_invitation;
DROP TABLE IF EXISTS shared_wallet_member;
DROP TABLE IF EXISTS shared_wallet;
DROP TABLE IF EXISTS wallet;
DROP TABLE IF EXISTS `user`;
SET FOREIGN_KEY_CHECKS = 1;

DROP PROCEDURE IF EXISTS sp_register_user;
DROP PROCEDURE IF EXISTS sp_create_shared_wallet;


-- ---------------------------------------------------------------------
-- USER
-- ---------------------------------------------------------------------
CREATE TABLE `user` (
  user_id     INT UNSIGNED  NOT NULL AUTO_INCREMENT,
  phone       VARCHAR(20)   NOT NULL,
  first_name  VARCHAR(50)   NOT NULL,
  last_name   VARCHAR(50)   NOT NULL,
  pin_hash    CHAR(64)      NOT NULL,             -- SHA-256 of phone + 6-digit PIN, never the PIN itself
  failed_pin_attempts TINYINT UNSIGNED NOT NULL DEFAULT 0,
  locked_until        DATETIME NULL,              -- set after 5 wrong PINs in a row

  CONSTRAINT pk_user        PRIMARY KEY (user_id),
  CONSTRAINT uq_user_phone  UNIQUE (phone)
) ENGINE = InnoDB;


-- ---------------------------------------------------------------------
-- WALLET  (supertype; wallet_type says which role it plays)
--   personal -> personal_user_id is set   (HAS_PERSONAL_WALLET)
--   business -> referenced by BUSINESS.wallet_id   (HAS_WALLET)
--   shared   -> has a row in SHARED_WALLET   (IS-A)
-- ---------------------------------------------------------------------
CREATE TABLE wallet (
  wallet_id         INT UNSIGNED   NOT NULL AUTO_INCREMENT,
  personal_user_id  INT UNSIGNED   NULL,
  name              VARCHAR(50)    NOT NULL,
  balance           DECIMAL(14,2)  NOT NULL DEFAULT 0.00,
  wallet_type       ENUM('personal','shared','business') NOT NULL,
  status            ENUM('active','frozen','closed')     NOT NULL DEFAULT 'active',

  CONSTRAINT pk_wallet               PRIMARY KEY (wallet_id),
  CONSTRAINT uq_wallet_personal_user UNIQUE (personal_user_id),
  CONSTRAINT fk_wallet_personal_user FOREIGN KEY (personal_user_id)
      REFERENCES `user` (user_id),
  CONSTRAINT chk_wallet_balance      CHECK (balance >= 0),
  -- a personal wallet must name its user; other wallets must not
  CONSTRAINT chk_wallet_personal_link CHECK (
         (wallet_type =  'personal' AND personal_user_id IS NOT NULL)
      OR (wallet_type <> 'personal' AND personal_user_id IS NULL))
) ENGINE = InnoDB;


-- ---------------------------------------------------------------------
-- SHARED_WALLET  (subtype of WALLET)
-- ---------------------------------------------------------------------
CREATE TABLE shared_wallet (
  shared_wallet_id   INT UNSIGNED   NOT NULL,
  gift_recipient_id  INT UNSIGNED   NULL,            -- INTENDED_FOR
  purpose            ENUM('general','household','trip','gift','savings','bill_split')
                                    NOT NULL DEFAULT 'general',
  description        VARCHAR(255)   NULL,
  target_amount      DECIMAL(14,2)  NULL,

  CONSTRAINT pk_shared_wallet        PRIMARY KEY (shared_wallet_id),
  CONSTRAINT fk_shared_wallet_wallet FOREIGN KEY (shared_wallet_id)
      REFERENCES wallet (wallet_id) ON DELETE CASCADE,
  CONSTRAINT fk_shared_wallet_gift   FOREIGN KEY (gift_recipient_id)
      REFERENCES `user` (user_id),
  CONSTRAINT chk_shared_wallet_target CHECK (target_amount IS NULL OR target_amount > 0),
  CONSTRAINT chk_shared_wallet_gift   CHECK (gift_recipient_id IS NULL OR purpose = 'gift')
) ENGINE = InnoDB;


-- ---------------------------------------------------------------------
-- SHARED_WALLET_MEMBER  (MEMBER_OF, M:N)
--   owner       : everything, including inviting and managing members
--   spender     : can also take money out of the wallet
--   contributor : can put money in and add expenses
-- ---------------------------------------------------------------------
CREATE TABLE shared_wallet_member (
  user_id           INT UNSIGNED  NOT NULL,
  shared_wallet_id  INT UNSIGNED  NOT NULL,
  member_role       ENUM('owner','spender','contributor') NOT NULL DEFAULT 'contributor',
  joined_at         DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,

  CONSTRAINT pk_shared_wallet_member PRIMARY KEY (user_id, shared_wallet_id),
  CONSTRAINT fk_swm_user   FOREIGN KEY (user_id)
      REFERENCES `user` (user_id),
  CONSTRAINT fk_swm_wallet FOREIGN KEY (shared_wallet_id)
      REFERENCES shared_wallet (shared_wallet_id) ON DELETE CASCADE,
  INDEX ix_swm_wallet (shared_wallet_id)
) ENGINE = InnoDB;


-- ---------------------------------------------------------------------
-- SHARED_WALLET_INVITATION
--   A member (the owner) invites a user by phone. The user accepts
--   (and becomes a member with the offered role) or declines.
-- ---------------------------------------------------------------------
CREATE TABLE shared_wallet_invitation (
  invitation_id     INT UNSIGNED  NOT NULL AUTO_INCREMENT,
  shared_wallet_id  INT UNSIGNED  NOT NULL,             -- INVITES_TO
  invited_user_id   INT UNSIGNED  NOT NULL,             -- IS_INVITED
  invited_by_id     INT UNSIGNED  NOT NULL,             -- SENDS_INVITATION
  member_role       ENUM('spender','contributor') NOT NULL DEFAULT 'contributor',
  status            ENUM('pending','accepted','declined') NOT NULL DEFAULT 'pending',
  created_at        DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
  responded_at      DATETIME      NULL,

  CONSTRAINT pk_invitation        PRIMARY KEY (invitation_id),
  CONSTRAINT fk_invitation_wallet FOREIGN KEY (shared_wallet_id)
      REFERENCES shared_wallet (shared_wallet_id) ON DELETE CASCADE,
  CONSTRAINT fk_invitation_user   FOREIGN KEY (invited_user_id)
      REFERENCES `user` (user_id),
  CONSTRAINT fk_invitation_by     FOREIGN KEY (invited_by_id)
      REFERENCES `user` (user_id),
  INDEX ix_invitation_user (invited_user_id, status),
  CONSTRAINT chk_invitation_not_self CHECK (invited_user_id <> invited_by_id),
  CONSTRAINT chk_invitation_answered CHECK (
      (status =  'pending' AND responded_at IS NULL)
   OR (status <> 'pending' AND responded_at IS NOT NULL))
) ENGINE = InnoDB;


-- ---------------------------------------------------------------------
-- BUSINESS
-- ---------------------------------------------------------------------
CREATE TABLE business (
  business_id    INT UNSIGNED  NOT NULL AUTO_INCREMENT,
  owner_user_id  INT UNSIGNED  NOT NULL,             -- OWNS
  wallet_id      INT UNSIGNED  NOT NULL,             -- HAS_WALLET
  display_name   VARCHAR(100)  NOT NULL,
  legal_name     VARCHAR(150)  NOT NULL,
  industry       VARCHAR(50)   NULL,
  status         ENUM('pending','active','suspended','closed') NOT NULL DEFAULT 'pending',

  CONSTRAINT pk_business        PRIMARY KEY (business_id),
  CONSTRAINT uq_business_wallet UNIQUE (wallet_id),
  CONSTRAINT fk_business_owner  FOREIGN KEY (owner_user_id)
      REFERENCES `user` (user_id),
  CONSTRAINT fk_business_wallet FOREIGN KEY (wallet_id)
      REFERENCES wallet (wallet_id)
) ENGINE = InnoDB;


-- ---------------------------------------------------------------------
-- CATEGORY
-- ---------------------------------------------------------------------
CREATE TABLE category (
  category_id  INT UNSIGNED  NOT NULL AUTO_INCREMENT,
  name         VARCHAR(50)   NOT NULL,
  kind         ENUM('income','expense') NOT NULL,
  icon         VARCHAR(50)   NULL,
  color        CHAR(7)       NULL,                    -- hex, e.g. '#1E88E5'

  CONSTRAINT pk_category           PRIMARY KEY (category_id),
  CONSTRAINT uq_category_name_kind UNIQUE (name, kind),
  CONSTRAINT chk_category_color    CHECK (color IS NULL OR (CHAR_LENGTH(color) = 7 AND LEFT(color, 1) = '#'))
) ENGINE = InnoDB;


-- ---------------------------------------------------------------------
-- PAYMENT_CARD  (a user's saved bank cards, used to top up)
--   Only safe details are kept: the last 4 digits, never the full number.
-- ---------------------------------------------------------------------
CREATE TABLE payment_card (
  card_id       INT UNSIGNED      NOT NULL AUTO_INCREMENT,
  user_id       INT UNSIGNED      NOT NULL,           -- SAVES
  holder_name   VARCHAR(100)      NOT NULL,
  brand         ENUM('visa','mastercard','other') NOT NULL,
  last_four     CHAR(4)           NOT NULL,
  expiry_month  TINYINT UNSIGNED  NOT NULL,
  expiry_year   SMALLINT UNSIGNED NOT NULL,
  added_at      DATETIME          NOT NULL DEFAULT CURRENT_TIMESTAMP,

  CONSTRAINT pk_payment_card   PRIMARY KEY (card_id),
  CONSTRAINT fk_card_user      FOREIGN KEY (user_id)
      REFERENCES `user` (user_id),
  CONSTRAINT chk_card_month    CHECK (expiry_month BETWEEN 1 AND 12),
  CONSTRAINT chk_card_last4    CHECK (last_four REGEXP '^[0-9]{4}$')
) ENGINE = InnoDB;


-- ---------------------------------------------------------------------
-- TRANSACTION  (every money movement)
--   top_up                     : money enters from outside  -> receiver only
--   withdrawal, expense_payment: money leaves to outside    -> sender only
--   all others                 : wallet to wallet           -> both
-- ---------------------------------------------------------------------
CREATE TABLE `transaction` (
  transaction_id      INT UNSIGNED   NOT NULL AUTO_INCREMENT,
  sender_wallet_id    INT UNSIGNED   NULL,           -- SENDS
  receiver_wallet_id  INT UNSIGNED   NULL,           -- RECEIVES
  category_id         INT UNSIGNED   NULL,           -- CLASSIFIED_AS
  card_id             INT UNSIGNED   NULL,           -- FUNDED_BY (card top-ups only)
  reference_code      VARCHAR(32)    NOT NULL,
  amount              DECIMAL(14,2)  NOT NULL,
  transaction_type    ENUM('transfer','top_up','withdrawal',
                           'request_payment','expense_payment','bill_payment') NOT NULL,
  status              ENUM('pending','completed','failed','reversed') NOT NULL DEFAULT 'pending',
  created_at          DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP,
  completed_at        DATETIME       NULL,

  CONSTRAINT pk_transaction           PRIMARY KEY (transaction_id),
  CONSTRAINT uq_transaction_reference UNIQUE (reference_code),
  INDEX ix_transaction_sender   (sender_wallet_id, created_at),
  INDEX ix_transaction_receiver (receiver_wallet_id, created_at),
  CONSTRAINT fk_transaction_sender   FOREIGN KEY (sender_wallet_id)
      REFERENCES wallet (wallet_id),
  CONSTRAINT fk_transaction_receiver FOREIGN KEY (receiver_wallet_id)
      REFERENCES wallet (wallet_id),
  CONSTRAINT fk_transaction_category FOREIGN KEY (category_id)
      REFERENCES category (category_id) ON DELETE SET NULL,
  CONSTRAINT fk_transaction_card     FOREIGN KEY (card_id)
      REFERENCES payment_card (card_id),

  CONSTRAINT chk_transaction_amount CHECK (amount > 0),
  CONSTRAINT chk_transaction_not_self CHECK (
      sender_wallet_id IS NULL OR receiver_wallet_id IS NULL
      OR sender_wallet_id <> receiver_wallet_id),
  CONSTRAINT chk_transaction_endpoints CHECK (
         (transaction_type = 'top_up'
            AND sender_wallet_id IS NULL     AND receiver_wallet_id IS NOT NULL)
      OR (transaction_type IN ('withdrawal','expense_payment')
            AND sender_wallet_id IS NOT NULL AND receiver_wallet_id IS NULL)
      OR (transaction_type NOT IN ('top_up','withdrawal','expense_payment')
            AND sender_wallet_id IS NOT NULL AND receiver_wallet_id IS NOT NULL)),
  CONSTRAINT chk_transaction_card CHECK (card_id IS NULL OR transaction_type = 'top_up'),
  CONSTRAINT chk_transaction_completed CHECK (
      status NOT IN ('completed','reversed') OR completed_at IS NOT NULL),
  CONSTRAINT chk_transaction_dates CHECK (
      completed_at IS NULL OR completed_at >= created_at)
) ENGINE = InnoDB;


-- ---------------------------------------------------------------------
-- EXPENSE
-- ---------------------------------------------------------------------
CREATE TABLE expense (
  expense_id        INT UNSIGNED   NOT NULL AUTO_INCREMENT,
  shared_wallet_id  INT UNSIGNED   NULL,             -- HAS_EXPENSE
  category_id       INT UNSIGNED   NULL,             -- CLASSIFIED_AS
  transaction_id    INT UNSIGNED   NULL,             -- PAID_THROUGH
  title             VARCHAR(100)   NOT NULL,
  total_amount      DECIMAL(14,2)  NOT NULL,
  split_method      ENUM('equal','exact','percentage') NOT NULL DEFAULT 'equal',
  billing_period    ENUM('one_time','weekly','monthly','yearly') NOT NULL DEFAULT 'one_time',
  expense_date      DATE           NOT NULL,
  notes             VARCHAR(500)   NULL,
  created_at        DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP,
  confirmed_at      DATETIME       NULL,

  CONSTRAINT pk_expense             PRIMARY KEY (expense_id),
  CONSTRAINT uq_expense_transaction UNIQUE (transaction_id),
  CONSTRAINT fk_expense_shared_wallet FOREIGN KEY (shared_wallet_id)
      REFERENCES shared_wallet (shared_wallet_id),
  CONSTRAINT fk_expense_category      FOREIGN KEY (category_id)
      REFERENCES category (category_id) ON DELETE SET NULL,
  CONSTRAINT fk_expense_transaction   FOREIGN KEY (transaction_id)
      REFERENCES `transaction` (transaction_id),
  CONSTRAINT chk_expense_amount CHECK (total_amount > 0),
  CONSTRAINT chk_expense_dates  CHECK (confirmed_at IS NULL OR confirmed_at >= created_at)
) ENGINE = InnoDB;


-- ---------------------------------------------------------------------
-- PAYMENT_REQUEST
--   payer_id NULL  -> open request, anyone who scans the QR can pay
-- ---------------------------------------------------------------------
CREATE TABLE payment_request (
  request_id             INT UNSIGNED   NOT NULL AUTO_INCREMENT,
  requester_id           INT UNSIGNED   NOT NULL,    -- CREATES
  payer_id               INT UNSIGNED   NULL,        -- RECEIVES
  destination_wallet_id  INT UNSIGNED   NOT NULL,    -- DESTINED_FOR
  expense_id             INT UNSIGNED   NULL,        -- GENERATES
  transaction_id         INT UNSIGNED   NULL,        -- SETTLED_BY
  amount                 DECIMAL(14,2)  NOT NULL,
  description            VARCHAR(255)   NULL,
  status                 ENUM('pending','paid','declined','cancelled','expired') NOT NULL DEFAULT 'pending',
  qr_type                ENUM('static','dynamic') NULL,
  qr_token               VARCHAR(64)    NULL,
  due_date               DATE           NULL,
  created_at             DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP,
  responded_at           DATETIME       NULL,
  expires_at             DATETIME       NULL,

  CONSTRAINT pk_payment_request PRIMARY KEY (request_id),
  CONSTRAINT uq_pr_transaction  UNIQUE (transaction_id),
  CONSTRAINT uq_pr_qr_token     UNIQUE (qr_token),
  CONSTRAINT fk_pr_requester   FOREIGN KEY (requester_id)
      REFERENCES `user` (user_id),
  CONSTRAINT fk_pr_payer       FOREIGN KEY (payer_id)
      REFERENCES `user` (user_id),
  CONSTRAINT fk_pr_destination FOREIGN KEY (destination_wallet_id)
      REFERENCES wallet (wallet_id),
  CONSTRAINT fk_pr_expense     FOREIGN KEY (expense_id)
      REFERENCES expense (expense_id),
  CONSTRAINT fk_pr_transaction FOREIGN KEY (transaction_id)
      REFERENCES `transaction` (transaction_id),

  CONSTRAINT chk_pr_amount     CHECK (amount > 0),
  CONSTRAINT chk_pr_not_self   CHECK (payer_id IS NULL OR payer_id <> requester_id),
  -- qr_type and qr_token come together
  CONSTRAINT chk_pr_qr_pair    CHECK ((qr_type IS NULL AND qr_token IS NULL)
                                   OR (qr_type IS NOT NULL AND qr_token IS NOT NULL)),
  -- an open request (no payer) only makes sense as a QR code
  CONSTRAINT chk_pr_open_is_qr CHECK (payer_id IS NOT NULL OR qr_token IS NOT NULL),
  -- paid <=> settled by a transaction
  CONSTRAINT chk_pr_paid       CHECK ((status =  'paid' AND transaction_id IS NOT NULL)
                                   OR (status <> 'paid' AND transaction_id IS NULL)),
  CONSTRAINT chk_pr_responded  CHECK (responded_at IS NULL OR responded_at >= created_at),
  CONSTRAINT chk_pr_expires    CHECK (expires_at   IS NULL OR expires_at   >  created_at)
) ENGINE = InnoDB;


-- ---------------------------------------------------------------------
-- BILL
-- ---------------------------------------------------------------------
CREATE TABLE bill (
  bill_id           INT UNSIGNED   NOT NULL AUTO_INCREMENT,
  business_id       INT UNSIGNED   NOT NULL,         -- ISSUES
  shared_wallet_id  INT UNSIGNED   NULL,             -- COLLECTED_THROUGH
  transaction_id    INT UNSIGNED   NULL,             -- PAID_THROUGH
  bill_code         VARCHAR(32)    NOT NULL,
  external_bill_id  VARCHAR(64)    NULL,             -- the business's own POS/invoice id
  total_amount      DECIMAL(14,2)  NOT NULL,
  status            ENUM('open','collecting','paid','cancelled') NOT NULL DEFAULT 'open',
  created_at        DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP,
  paid_at           DATETIME       NULL,

  CONSTRAINT pk_bill               PRIMARY KEY (bill_id),
  CONSTRAINT uq_bill_code          UNIQUE (bill_code),
  CONSTRAINT uq_bill_shared_wallet UNIQUE (shared_wallet_id),
  CONSTRAINT uq_bill_transaction   UNIQUE (transaction_id),
  CONSTRAINT uq_bill_external      UNIQUE (business_id, external_bill_id),
  CONSTRAINT fk_bill_business      FOREIGN KEY (business_id)
      REFERENCES business (business_id),
  CONSTRAINT fk_bill_shared_wallet FOREIGN KEY (shared_wallet_id)
      REFERENCES shared_wallet (shared_wallet_id),
  CONSTRAINT fk_bill_transaction   FOREIGN KEY (transaction_id)
      REFERENCES `transaction` (transaction_id),

  CONSTRAINT chk_bill_amount CHECK (total_amount > 0),
  CONSTRAINT chk_bill_paid   CHECK (status <> 'paid'
                                    OR (transaction_id IS NOT NULL AND paid_at IS NOT NULL)),
  CONSTRAINT chk_bill_dates  CHECK (paid_at IS NULL OR paid_at >= created_at)
) ENGINE = InnoDB;


-- ---------------------------------------------------------------------
-- BILL_ITEM
-- ---------------------------------------------------------------------
CREATE TABLE bill_item (
  item_id     INT UNSIGNED   NOT NULL AUTO_INCREMENT,
  bill_id     INT UNSIGNED   NOT NULL,               -- CONTAINS
  name        VARCHAR(100)   NOT NULL,
  quantity    INT UNSIGNED   NOT NULL DEFAULT 1,
  unit_price  DECIMAL(14,2)  NOT NULL,

  CONSTRAINT pk_bill_item      PRIMARY KEY (item_id),
  CONSTRAINT fk_bill_item_bill FOREIGN KEY (bill_id)
      REFERENCES bill (bill_id) ON DELETE CASCADE,
  CONSTRAINT chk_bill_item_quantity CHECK (quantity > 0),
  CONSTRAINT chk_bill_item_price    CHECK (unit_price >= 0)
) ENGINE = InnoDB;


-- ---------------------------------------------------------------------
-- BILL_ITEM_SELECTION  (SELECTS, M:N between USER and BILL_ITEM)
-- ---------------------------------------------------------------------
CREATE TABLE bill_item_selection (
  user_id           INT UNSIGNED   NOT NULL,
  item_id           INT UNSIGNED   NOT NULL,
  allocated_amount  DECIMAL(14,2)  NOT NULL,

  CONSTRAINT pk_bill_item_selection PRIMARY KEY (user_id, item_id),
  CONSTRAINT fk_bis_user FOREIGN KEY (user_id)
      REFERENCES `user` (user_id),
  CONSTRAINT fk_bis_item FOREIGN KEY (item_id)
      REFERENCES bill_item (item_id) ON DELETE CASCADE,
  INDEX ix_bis_item (item_id),
  CONSTRAINT chk_bis_amount CHECK (allocated_amount > 0)
) ENGINE = InnoDB;


-- =====================================================================
--  Business rules that CHECK constraints cannot express
--  (CHECKs cannot look at other rows or other tables)
-- =====================================================================
DELIMITER $$

-- A wallet keeps the role it was created with.
CREATE TRIGGER trg_wallet_type_immutable
BEFORE UPDATE ON wallet
FOR EACH ROW
BEGIN
  IF NEW.wallet_type <> OLD.wallet_type THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'wallet_type cannot be changed';
  END IF;
END$$

-- IS-A: only a wallet of type 'shared' can have a SHARED_WALLET row.
CREATE TRIGGER trg_shared_wallet_type_ins
BEFORE INSERT ON shared_wallet
FOR EACH ROW
BEGIN
  IF (SELECT wallet_type FROM wallet WHERE wallet_id = NEW.shared_wallet_id) <> 'shared' THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'shared_wallet must reference a wallet of type shared';
  END IF;
END$$

CREATE TRIGGER trg_shared_wallet_type_upd
BEFORE UPDATE ON shared_wallet
FOR EACH ROW
BEGIN
  IF (SELECT wallet_type FROM wallet WHERE wallet_id = NEW.shared_wallet_id) <> 'shared' THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'shared_wallet must reference a wallet of type shared';
  END IF;
END$$

-- HAS_WALLET: a business can only use a wallet of type 'business'.
CREATE TRIGGER trg_business_wallet_type_ins
BEFORE INSERT ON business
FOR EACH ROW
BEGIN
  IF (SELECT wallet_type FROM wallet WHERE wallet_id = NEW.wallet_id) <> 'business' THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'business must reference a wallet of type business';
  END IF;
END$$

CREATE TRIGGER trg_business_wallet_type_upd
BEFORE UPDATE ON business
FOR EACH ROW
BEGIN
  IF (SELECT wallet_type FROM wallet WHERE wallet_id = NEW.wallet_id) <> 'business' THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'business must reference a wallet of type business';
  END IF;
END$$

-- MEMBER_OF (1,n): a shared wallet cannot lose its last member.
-- (Deleting the whole wallet still works: cascaded deletes do not fire triggers in MySQL.)
CREATE TRIGGER trg_swm_keep_last_member
BEFORE DELETE ON shared_wallet_member
FOR EACH ROW
BEGIN
  IF (SELECT COUNT(*) FROM shared_wallet_member
       WHERE shared_wallet_id = OLD.shared_wallet_id) <= 1 THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'a shared wallet must keep at least one member';
  END IF;
END$$

-- CONTAINS (1,n): a bill cannot lose its last item.
CREATE TRIGGER trg_bill_item_keep_last
BEFORE DELETE ON bill_item
FOR EACH ROW
BEGIN
  IF (SELECT COUNT(*) FROM bill_item WHERE bill_id = OLD.bill_id) <= 1 THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'a bill must keep at least one item';
  END IF;
END$$

-- SELECTS: users cannot claim more than an item is worth (quantity * unit_price).
CREATE TRIGGER trg_bis_allocation_ins
BEFORE INSERT ON bill_item_selection
FOR EACH ROW
BEGIN
  DECLARE v_item_total DECIMAL(14,2);
  DECLARE v_allocated  DECIMAL(14,2);

  SELECT quantity * unit_price INTO v_item_total
    FROM bill_item WHERE item_id = NEW.item_id;

  -- everyone else's share: INSERT ... ON DUPLICATE KEY UPDATE also fires this trigger, so the user's own
  -- existing row (primary key user_id + item_id) must not be counted, or changing a claim is wrongly refused
  SELECT COALESCE(SUM(allocated_amount), 0) INTO v_allocated
    FROM bill_item_selection WHERE item_id = NEW.item_id AND user_id <> NEW.user_id;

  IF v_allocated + NEW.allocated_amount > v_item_total THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'allocations exceed the item total';
  END IF;
END$$

CREATE TRIGGER trg_bis_allocation_upd
BEFORE UPDATE ON bill_item_selection
FOR EACH ROW
BEGIN
  DECLARE v_item_total DECIMAL(14,2);
  DECLARE v_allocated  DECIMAL(14,2);

  SELECT quantity * unit_price INTO v_item_total
    FROM bill_item WHERE item_id = NEW.item_id;

  -- everyone else's share, excluding the row being updated
  SELECT COALESCE(SUM(allocated_amount), 0) INTO v_allocated
    FROM bill_item_selection
   WHERE item_id = NEW.item_id
     AND NOT (user_id = OLD.user_id AND item_id = OLD.item_id);

  IF v_allocated + NEW.allocated_amount > v_item_total THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'allocations exceed the item total';
  END IF;
END$$


-- =====================================================================
--  Creation procedures for the mandatory (1,1) / (1,n) sides.
--  MySQL has no deferred constraints, so "a user always has a personal
--  wallet" and "a shared wallet has at least one member" are guaranteed
--  by creating both rows in one transaction here.
-- =====================================================================

-- HAS_PERSONAL_WALLET (1,1): user + personal wallet, atomically.
CREATE PROCEDURE sp_register_user(
  IN  p_phone       VARCHAR(20),
  IN  p_first_name  VARCHAR(50),
  IN  p_last_name   VARCHAR(50),
  IN  p_pin         CHAR(6),
  OUT p_user_id     INT UNSIGNED)
BEGIN
  DECLARE EXIT HANDLER FOR SQLEXCEPTION
  BEGIN
    ROLLBACK;
    RESIGNAL;
  END;

  START TRANSACTION;
    -- only the hash of the PIN is stored (the phone makes equal PINs hash differently)
    INSERT INTO `user` (phone, first_name, last_name, pin_hash)
    VALUES (p_phone, p_first_name, p_last_name, SHA2(CONCAT(p_phone, p_pin), 256));
    SET p_user_id = LAST_INSERT_ID();

    INSERT INTO wallet (personal_user_id, name, wallet_type)
    VALUES (p_user_id, 'Personal wallet', 'personal');
  COMMIT;
END$$

-- IS-A + MEMBER_OF (1,n): wallet + shared_wallet + owner membership, atomically.
CREATE PROCEDURE sp_create_shared_wallet(
  IN  p_owner_id           INT UNSIGNED,
  IN  p_name               VARCHAR(50),
  IN  p_purpose            VARCHAR(20),
  IN  p_description        VARCHAR(255),
  IN  p_target_amount      DECIMAL(14,2),
  IN  p_gift_recipient_id  INT UNSIGNED,
  OUT p_wallet_id          INT UNSIGNED)
BEGIN
  DECLARE EXIT HANDLER FOR SQLEXCEPTION
  BEGIN
    ROLLBACK;
    RESIGNAL;
  END;

  START TRANSACTION;
    INSERT INTO wallet (name, wallet_type)
    VALUES (p_name, 'shared');
    SET p_wallet_id = LAST_INSERT_ID();

    INSERT INTO shared_wallet (shared_wallet_id, gift_recipient_id, purpose, description, target_amount)
    VALUES (p_wallet_id, p_gift_recipient_id, COALESCE(p_purpose, 'general'), p_description, p_target_amount);

    INSERT INTO shared_wallet_member (user_id, shared_wallet_id, member_role)
    VALUES (p_owner_id, p_wallet_id, 'owner');
  COMMIT;
END$$

DELIMITER ;


-- =====================================================================
--  Views used by the app
-- =====================================================================

-- A readable name for every wallet: the person, the business, or the wallet's own name.
CREATE VIEW v_wallet_name AS
SELECT w.wallet_id,
       COALESCE(CONCAT(u.first_name, ' ', u.last_name), b.display_name, w.name) AS display_name
FROM wallet w
LEFT JOIN `user`   u ON u.user_id   = w.personal_user_id
LEFT JOIN business b ON b.wallet_id = w.wallet_id;

-- Wallet history: one row per wallet per transaction.
-- Money going out is negative, money coming in is positive.
CREATE VIEW v_wallet_activity AS
SELECT t.sender_wallet_id AS wallet_id,
       t.transaction_id, t.reference_code, t.transaction_type, t.created_at,
       -t.amount AS amount,
       COALESCE(other.display_name, 'Outside Lamma') AS other_side,
       c.name AS category
FROM `transaction` t
LEFT JOIN v_wallet_name other ON other.wallet_id = t.receiver_wallet_id
LEFT JOIN category c          ON c.category_id   = t.category_id
WHERE t.sender_wallet_id IS NOT NULL
UNION ALL
SELECT t.receiver_wallet_id,
       t.transaction_id, t.reference_code, t.transaction_type, t.created_at,
       t.amount,
       COALESCE(other.display_name, 'Outside Lamma'),
       c.name
FROM `transaction` t
LEFT JOIN v_wallet_name other ON other.wallet_id = t.sender_wallet_id
LEFT JOIN category c          ON c.category_id   = t.category_id
WHERE t.receiver_wallet_id IS NOT NULL;


-- =====================================================================
--  Starting data
-- =====================================================================
INSERT INTO category (name, kind, icon, color) VALUES
  ('Food',          'expense', 'food',     '#E53935'),
  ('Transport',     'expense', 'car',      '#1E88E5'),
  ('Shopping',      'expense', 'bag',      '#8E24AA'),
  ('Bills',         'expense', 'receipt',  '#F4511E'),
  ('Rent',          'expense', 'home',     '#6D4C41'),
  ('Entertainment', 'expense', 'ticket',   '#00897B'),
  ('Salary',        'income',  'money',    '#43A047'),
  ('Gift',          'income',  'gift',     '#FDD835');

-- Demo users (log in with these phone numbers, PIN 123456).
CALL sp_register_user('0790000001', 'Ahmad', 'Saleh',  '123456', @id);
CALL sp_register_user('0790000002', 'Lina',  'Haddad', '123456', @id);
CALL sp_register_user('0790000003', 'Omar',  'Khalil', '123456', @id);
