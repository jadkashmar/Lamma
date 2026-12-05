package lamma;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

// All operations that change more than one table live here.
// @Transactional means: run every SQL statement in the method as ONE database transaction.
// If anything fails half way, MySQL rolls everything back, so money is never lost or created.
@Service
public class Bank {

    private final JdbcTemplate db;

    public Bank(JdbcTemplate db) {
        this.db = db;
    }

    // ---------------------------------------------------------------- helpers

    // Every phone number typed by a user goes through here first: "71 234-567" -> "71234567".
    public static String cleanPhone(String phone) {
        return phone.replaceAll("[ -]", "");
    }

    // For a NEW phone number (create account, change phone): must be a Lebanese mobile number.
    public static void checkNewPhone(String cleanPhone) {
        if (!cleanPhone.matches(Rules.PHONE_PATTERN)) {
            throw new IllegalArgumentException("Enter an 8-digit Lebanese mobile number, e.g. 71 234 567");
        }
    }

    // Finds the account that uses this phone number (send money, requests, invitations, gifts).
    // Any stored number is found, also older ones that do not match Rules.PHONE_PATTERN.
    public Map<String, Object> findUserByPhone(String phone) {
        phone = cleanPhone(phone);
        List<Map<String, Object>> rows = db.queryForList(
                "SELECT u.*, w.wallet_id FROM `user` u " +
                "JOIN wallet w ON w.personal_user_id = u.user_id WHERE u.phone = ?", phone);
        if (rows.isEmpty()) {
            if (!phone.matches(Rules.PHONE_PATTERN)) {
                throw new IllegalArgumentException("Enter an 8-digit Lebanese mobile number, e.g. 71 234 567");
            }
            throw new IllegalArgumentException("No Lamma account uses the phone number " + phone);
        }
        return rows.get(0);
    }

    // Returns my role in the shared wallet: 'owner', 'spender' or 'contributor'.
    public String checkMember(Long userId, Long sharedWalletId) {
        List<String> roles = db.queryForList(
                "SELECT member_role FROM shared_wallet_member WHERE user_id = ? AND shared_wallet_id = ?",
                String.class, userId, sharedWalletId);
        if (roles.isEmpty()) {
            throw new IllegalStateException("You are not a member of this shared wallet");
        }
        return roles.get(0);
    }

    // Stops the action unless my role is one of the allowed roles.
    // Example: checkRole(userId, walletId, Rules.ROLES_THAT_CAN_SPEND)
    public void checkRole(Long userId, Long sharedWalletId, List<String> allowedRoles) {
        String myRole = checkMember(userId, sharedWalletId);
        if (!allowedRoles.contains(myRole)) {
            throw new IllegalStateException("Only " + String.join(" or ", allowedRoles) + " members can do this");
        }
    }

    // The three kinds of shared wallet, read from the existing column shared_wallet.purpose (no new attribute):
    //   'gift'       -> gift wallet (has gift_recipient_id, INTENDED_FOR)
    //   'bill_split' -> bill collection (made only by startGroupCollection; bill.shared_wallet_id, COLLECTED_THROUGH)
    //   anything else ('general', and older 'household', 'trip', 'savings') -> general wallet
    public static String kindOf(String purpose) {
        return switch (purpose) {
            case "gift" -> "gift";
            case "bill_split" -> "bill";
            default -> "general";
        };
    }

    // Stops the action unless the wallet is one of the allowed kinds and still active
    // (a gift that was given or a bill that was paid closes its wallet: wallet.status = 'closed').
    // Example: checkWalletKind(walletId, "general")  -> expenses and taking money out.
    public String checkWalletKind(Long sharedWalletId, String... allowedKinds) {
        Map<String, Object> wallet = db.queryForMap(
                "SELECT s.purpose, w.status FROM shared_wallet s JOIN wallet w ON w.wallet_id = s.shared_wallet_id " +
                "WHERE s.shared_wallet_id = ?", sharedWalletId);
        String kind = kindOf((String) wallet.get("purpose"));
        if (!List.of(allowedKinds).contains(kind)) {
            throw new IllegalStateException("This cannot be done in a " + kind + " wallet");
        }
        if (!wallet.get("status").equals("active")) {
            throw new IllegalStateException("This wallet is closed");
        }
        return kind;
    }

    // ---------------------------------------------------------------- account types
    // There is no account_type column. In the CDM a USER OWNS (0,n) BUSINESS, so a
    // "business account" is simply a user who owns at least one business (business.owner_user_id).
    public boolean isBusinessAccount(Long userId) {
        Integer owned = db.queryForObject(
                "SELECT COUNT(*) FROM business WHERE owner_user_id = ?", Integer.class, userId);
        return owned > 0;
    }

    // Stops the action unless I have a business account. Checked on the server for every business page,
    // so hiding a button is not the only protection.
    public void checkBusinessAccount(Long userId) {
        if (!isBusinessAccount(userId)) {
            throw new IllegalStateException("Only business accounts can manage businesses");
        }
    }

    // My businesses with their wallet balance (used by Home, Wallets and the Business page).
    public List<Map<String, Object>> myBusinesses(Long userId) {
        return db.queryForList(
                "SELECT b.*, w.balance FROM business b JOIN wallet w ON w.wallet_id = b.wallet_id " +
                "WHERE b.owner_user_id = ? ORDER BY b.display_name", userId);
    }

    // Random code like "7F3A9C" for bills, QR codes and transaction references.
    public static String randomCode(int length) {
        return UUID.randomUUID().toString().replace("-", "").substring(0, length).toUpperCase();
    }

    // The id MySQL generated for the last INSERT.
    // Only reliable inside a @Transactional method (all statements share one connection).
    private long lastInsertId() {
        return db.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    // ---------------------------------------------------------------- money

    // Moves money from one wallet to another and records it in the transaction table.
    // fromWallet is null for a top-up, toWallet is null when money leaves Lamma.
    // Returns the new transaction_id.
    @Transactional
    public long transfer(Long fromWallet, Long toWallet, BigDecimal amount, String type, Long categoryId) {
        if (amount == null || amount.signum() <= 0) {
            throw new IllegalArgumentException("Amount must be more than 0");
        }
        // balance is DECIMAL(14,2): refuse 0.005 instead of letting MySQL round it
        if (amount.stripTrailingZeros().scale() > 2) {
            throw new IllegalArgumentException("Amount can have at most 2 decimals");
        }
        if (fromWallet != null) {
            int changed = db.update(
                    "UPDATE wallet SET balance = balance - ? WHERE wallet_id = ? AND balance >= ?",
                    amount, fromWallet, amount);
            if (changed == 0) {
                throw new IllegalStateException("Not enough balance");
            }
        }
        if (toWallet != null) {
            db.update("UPDATE wallet SET balance = balance + ? WHERE wallet_id = ?", amount, toWallet);
        }
        db.update("INSERT INTO `transaction` (sender_wallet_id, receiver_wallet_id, category_id, " +
                  "reference_code, amount, transaction_type, status, completed_at) " +
                  "VALUES (?, ?, ?, ?, ?, ?, 'completed', NOW())",
                fromWallet, toWallet, categoryId, "TX" + randomCode(Rules.TRANSACTION_REFERENCE_LENGTH), amount, type);
        return lastInsertId();
    }

    // Money coming in from outside Lamma: cash, or one of my saved cards (cardId).
    @Transactional
    public void topUp(Long walletId, BigDecimal amount, Long cardId) {
        long transactionId = transfer(null, walletId, amount, "top_up", null);
        if (cardId != null) {
            db.update("UPDATE `transaction` SET card_id = ? WHERE transaction_id = ?", cardId, transactionId);
        }
    }

    // Luhn check: the last digit of every real card number is a checksum of the others.
    // From the right, double every second digit (minus 9 if it gets above 9); the sum must end in 0.
    public static boolean luhnValid(String number) {
        int sum = 0;
        boolean doubleIt = false;
        for (int i = number.length() - 1; i >= 0; i--) {
            int digit = number.charAt(i) - '0';
            if (doubleIt) {
                digit = digit * 2;
                if (digit > 9) {
                    digit = digit - 9;
                }
            }
            sum = sum + digit;
            doubleIt = !doubleIt;
        }
        return sum % 10 == 0;
    }

    // ---------------------------------------------------------------- notifications (the bell, layout.html)
    // There is no notification table. Each notification is an existing row, read from the table where the
    // event is already recorded. Each SELECT is one kind of event and gives the same 5 columns:
    //   id           stable name of the event, e.g. 'tx-15'; app.js remembers in the browser which ids were read
    //   title, message   what the bell shows
    //   happened_at  a real date column of that row (nothing is invented)
    //   link         the page that shows the record
    // Reading a notification never changes the database.
    public List<Map<String, Object>> notifications(Long userId, Long walletId) {
        return db.queryForList(
                // 1. money sent to my personal wallet, and bills paid to one of my businesses
                "SELECT CONCAT('tx-', t.transaction_id) AS id, " +
                "       IF(t.transaction_type = 'transfer', 'Money received', 'Bill paid') AS title, " +
                "       CONCAT(s.display_name, IF(t.transaction_type = 'transfer', ' sent you $', ' paid a bill of $'), " +
                "              t.amount) AS message, " +
                "       t.created_at AS happened_at, IF(t.transaction_type = 'transfer', '/', '/business') AS link " +
                "FROM `transaction` t JOIN v_wallet_name s ON s.wallet_id = t.sender_wallet_id " +
                "WHERE (t.transaction_type = 'transfer' AND t.receiver_wallet_id = ?) " +
                "   OR (t.transaction_type = 'bill_payment' " +
                "       AND t.receiver_wallet_id IN (SELECT wallet_id FROM business WHERE owner_user_id = ?)) " +
                "UNION ALL " +
                // 2. payment requests waiting for me to pay (also my share of a shared-wallet expense)
                "SELECT CONCAT('request-', p.request_id), 'Payment request', " +
                "       CONCAT(u.first_name, ' ', u.last_name, ' asks you for $', p.amount, " +
                "              IFNULL(CONCAT(': ', p.description), '')), " +
                "       p.created_at, '/requests' " +
                "FROM payment_request p JOIN `user` u ON u.user_id = p.requester_id " +
                "WHERE p.payer_id = ? AND p.status = 'pending' " +
                "UNION ALL " +
                // 3. my requests that were paid or declined (responded_at = when that happened)
                "SELECT CONCAT('request-', p.status, '-', p.request_id), CONCAT('Request ', p.status), " +
                "       CONCAT(u.first_name, ' ', u.last_name, ' ', p.status, ' your request for $', p.amount), " +
                "       p.responded_at, '/requests' " +
                "FROM payment_request p JOIN `user` u ON u.user_id = p.payer_id " +
                "WHERE p.requester_id = ? AND p.status IN ('paid', 'declined') " +
                "UNION ALL " +
                // 4. invitations to a shared wallet waiting for my answer
                "SELECT CONCAT('invitation-', i.invitation_id), 'Wallet invitation', " +
                "       CONCAT(u.first_name, ' ', u.last_name, ' invited you to ', w.name, ' as ', i.member_role), " +
                "       i.created_at, '/shared' " +
                "FROM shared_wallet_invitation i JOIN `user` u ON u.user_id = i.invited_by_id " +
                "JOIN wallet w ON w.wallet_id = i.shared_wallet_id " +
                "WHERE i.invited_user_id = ? AND i.status = 'pending' " +
                "UNION ALL " +
                // 5. people who accepted (joined) or declined my invitations
                "SELECT CONCAT('invitation-', i.status, '-', i.invitation_id), CONCAT('Invitation ', i.status), " +
                "       CONCAT(u.first_name, ' ', u.last_name, ' ', i.status, ' your invitation to ', w.name), " +
                "       i.responded_at, CONCAT('/shared/', i.shared_wallet_id) " +
                "FROM shared_wallet_invitation i JOIN `user` u ON u.user_id = i.invited_user_id " +
                "JOIN wallet w ON w.wallet_id = i.shared_wallet_id " +
                "WHERE i.invited_by_id = ? AND i.status IN ('accepted', 'declined') " +
                "UNION ALL " +
                // 6. gift wallets made for me (INTENDED_FOR); the owner's joined_at is when the wallet was created
                "SELECT CONCAT('gift-', s.shared_wallet_id), 'Gift wallet', " +
                "       CONCAT(u.first_name, ' ', u.last_name, ' started the gift wallet ', w.name, ' for you'), " +
                "       m.joined_at, '/shared' " +
                "FROM shared_wallet s JOIN wallet w ON w.wallet_id = s.shared_wallet_id " +
                "JOIN shared_wallet_member m ON m.shared_wallet_id = s.shared_wallet_id AND m.member_role = 'owner' " +
                "JOIN `user` u ON u.user_id = m.user_id " +
                "WHERE s.gift_recipient_id = ? " +
                "ORDER BY happened_at DESC LIMIT ?",
                walletId, userId, userId, userId, userId, userId, userId, Rules.NOTIFICATION_ROWS);
    }

    // ---------------------------------------------------------------- payment requests

    // Requests whose QR code is past its expiry time become 'expired'.
    public void expireOldRequests() {
        db.update("UPDATE payment_request SET status = 'expired' " +
                  "WHERE status = 'pending' AND expires_at < NOW()");
    }

    @Transactional
    public void payRequest(Long userId, Long myWalletId, Long requestId) {
        expireOldRequests();
        Map<String, Object> request = db.queryForMap(
                "SELECT * FROM payment_request WHERE request_id = ? FOR UPDATE", requestId);

        if (!request.get("status").equals("pending")) {
            throw new IllegalStateException("This request is already " + request.get("status"));
        }
        Long payerId = (Long) request.get("payer_id");
        if (payerId != null && !payerId.equals(userId)) {
            throw new IllegalStateException("This request is for someone else");
        }
        if (request.get("requester_id").equals(userId)) {
            throw new IllegalStateException("You cannot pay your own request");
        }

        long transactionId = transfer(myWalletId, (Long) request.get("destination_wallet_id"),
                (BigDecimal) request.get("amount"), "request_payment", null);

        db.update("UPDATE payment_request SET status = 'paid', payer_id = ?, transaction_id = ?, " +
                  "responded_at = NOW() WHERE request_id = ?", userId, transactionId, requestId);
    }

    // ---------------------------------------------------------------- shared wallet invitations

    // Accepting an invitation makes me a member with the role I was offered.
    @Transactional
    public void acceptInvitation(Long userId, Long invitationId) {
        Map<String, Object> invitation = db.queryForMap(
                "SELECT * FROM shared_wallet_invitation WHERE invitation_id = ? AND invited_user_id = ? FOR UPDATE",
                invitationId, userId);
        if (!invitation.get("status").equals("pending")) {
            throw new IllegalStateException("This invitation is already " + invitation.get("status"));
        }
        db.update("UPDATE shared_wallet_invitation SET status = 'accepted', responded_at = NOW() " +
                  "WHERE invitation_id = ?", invitationId);
        db.update("INSERT INTO shared_wallet_member (user_id, shared_wallet_id, member_role) VALUES (?, ?, ?)",
                userId, invitation.get("shared_wallet_id"), invitation.get("member_role"));
    }

    // Gift wallet: the organiser gives the gift. Everything collected goes to the recipient's personal wallet
    // and the wallet is closed (wallet.status = 'closed'), so it keeps its history but takes no more money.
    @Transactional
    public BigDecimal completeGift(Long sharedWalletId) {
        Map<String, Object> gift = db.queryForMap(
                "SELECT w.balance, s.gift_recipient_id FROM wallet w " +
                "JOIN shared_wallet s ON s.shared_wallet_id = w.wallet_id WHERE w.wallet_id = ? FOR UPDATE",
                sharedWalletId);
        BigDecimal balance = (BigDecimal) gift.get("balance");
        if (gift.get("gift_recipient_id") == null) {
            throw new IllegalStateException("This gift has no recipient");
        }
        if (balance.signum() <= 0) {
            throw new IllegalStateException("Nothing has been collected yet");
        }
        Long recipientWallet = db.queryForObject(
                "SELECT wallet_id FROM wallet WHERE personal_user_id = ?", Long.class, gift.get("gift_recipient_id"));
        transfer(sharedWalletId, recipientWallet, balance, "transfer", null);
        db.update("UPDATE wallet SET status = 'closed' WHERE wallet_id = ?", sharedWalletId);
        return balance;
    }

    // ---------------------------------------------------------------- shared wallet expenses

    // Saves the expense, then splits it between the members: every member except me gets a payment request
    // for their share. shares == null: equal split ('equal'); otherwise the amount typed for each member ('exact').
    @Transactional
    public void addExpense(Long userId, Long sharedWalletId, String title, BigDecimal amount,
                           Long categoryId, String billingPeriod, String expenseDate, Map<Long, BigDecimal> shares) {
        db.update("INSERT INTO expense (shared_wallet_id, category_id, title, total_amount, " +
                  "split_method, billing_period, expense_date) VALUES (?, ?, ?, ?, ?, ?, ?)",
                sharedWalletId, categoryId, title, amount, shares == null ? "equal" : "exact", billingPeriod, expenseDate);
        long expenseId = lastInsertId();

        List<Long> members = db.queryForList(
                "SELECT user_id FROM shared_wallet_member WHERE shared_wallet_id = ?",
                Long.class, sharedWalletId);
        BigDecimal equalShare = amount.divide(BigDecimal.valueOf(members.size()), 2, RoundingMode.UP);
        BigDecimal requested = BigDecimal.ZERO;

        for (Long memberId : members) {
            BigDecimal share = shares == null ? equalShare : shares.getOrDefault(memberId, BigDecimal.ZERO);
            if (memberId.equals(userId) || share.signum() == 0) {
                continue;
            }
            if (share.signum() < 0) {
                throw new IllegalArgumentException("A share cannot be negative");
            }
            requested = requested.add(share);
            db.update("INSERT INTO payment_request (requester_id, payer_id, destination_wallet_id, " +
                      "expense_id, amount, description) VALUES (?, ?, ?, ?, ?, ?)",
                    userId, memberId, sharedWalletId, expenseId, share, "Your share of: " + title);
        }
        if (shares != null && requested.compareTo(amount) > 0) {
            throw new IllegalArgumentException("The shares add up to $" + requested + ", more than the expense ($" + amount + ")");
        }
    }

    // Pays the expense out of the shared wallet (the money leaves Lamma, e.g. to the landlord).
    @Transactional
    public void payExpense(Long sharedWalletId, Long expenseId) {
        Map<String, Object> expense = db.queryForMap(
                "SELECT * FROM expense WHERE expense_id = ? AND shared_wallet_id = ? FOR UPDATE",
                expenseId, sharedWalletId);
        if (expense.get("transaction_id") != null) {
            throw new IllegalStateException("This expense is already paid");
        }

        long transactionId = transfer(sharedWalletId, null, (BigDecimal) expense.get("total_amount"),
                "expense_payment", (Long) expense.get("category_id"));

        db.update("UPDATE expense SET transaction_id = ?, confirmed_at = NOW() WHERE expense_id = ?",
                transactionId, expenseId);
    }

    // ---------------------------------------------------------------- businesses and bills

    // Create account -> Business: user + personal wallet + business + business wallet, all or nothing.
    // Personal accounts use sp_register_user, but it cannot be used here: it runs its own
    // START TRANSACTION ... COMMIT, and MySQL commits any open transaction when a new one starts,
    // so a failure while creating the business could no longer undo the user.
    // The first two INSERTs are the same as in sp_register_user; here they run inside this method's transaction.
    @Transactional
    public void registerBusinessAccount(String phone, String firstName, String lastName, String pin,
                                        String businessName, String legalName, String industry) {
        db.update("INSERT INTO `user` (phone, first_name, last_name, pin_hash) " +
                  "VALUES (?, ?, ?, SHA2(CONCAT(?, ?), 256))", phone, firstName, lastName, phone, pin);
        long userId = lastInsertId();
        db.update("INSERT INTO wallet (personal_user_id, name, wallet_type) VALUES (?, 'Personal wallet', 'personal')",
                userId);
        createBusiness(userId, businessName, legalName, industry);
    }

    // A business always gets its own wallet.
    @Transactional
    public void createBusiness(Long ownerId, String displayName, String legalName, String industry) {
        db.update("INSERT INTO wallet (name, wallet_type) VALUES (?, 'business')", displayName);
        long walletId = lastInsertId();

        db.update("INSERT INTO business (owner_user_id, wallet_id, display_name, legal_name, industry, status) " +
                  "VALUES (?, ?, ?, ?, ?, 'active')", ownerId, walletId, displayName, legalName, industry);
    }

    // itemsText has one item per line:  name, quantity, unit price
    // e.g.  Burger, 2, 4.50
    @Transactional
    public void createBill(Long businessId, String itemsText) {
        List<String[]> items = parseBillItems(itemsText);
        db.update("INSERT INTO bill (business_id, bill_code, total_amount) VALUES (?, ?, ?)",
                businessId, randomCode(Rules.BILL_CODE_LENGTH), billTotal(items));
        insertBillItems(lastInsertId(), items);
    }

    // Edit an open bill (owner of its business only): new items and total, same bill_id and bill_code (so the
    // QR code still works). Only before anyone splits or pays it: the bill row is locked, like payBill and
    // startGroupCollection do, so it cannot happen at the same time as them.
    // The new items go in before the old ones are deleted: trg_bill_item_keep_last needs at least one item.
    @Transactional
    public void updateBill(Long userId, Long billId, String itemsText) {
        Map<String, Object> bill = db.queryForMap(
                "SELECT bl.status, bl.shared_wallet_id, b.owner_user_id FROM bill bl " +
                "JOIN business b ON b.business_id = bl.business_id WHERE bl.bill_id = ? FOR UPDATE", billId);
        if (!bill.get("owner_user_id").equals(userId) || !bill.get("status").equals("open")
                || bill.get("shared_wallet_id") != null) {
            throw new IllegalStateException("Only an open bill of your business, not yet split or paid, can be edited");
        }
        List<String[]> items = parseBillItems(itemsText);
        List<Long> oldItems = db.queryForList("SELECT item_id FROM bill_item WHERE bill_id = ?", Long.class, billId);
        insertBillItems(billId, items);
        for (Long itemId : oldItems) {
            db.update("DELETE FROM bill_item WHERE item_id = ?", itemId);
        }
        db.update("UPDATE bill SET total_amount = ? WHERE bill_id = ?", billTotal(items), billId);
    }

    // Reads the lines "name, quantity, price" (refuses a wrong line or no line at all).
    private List<String[]> parseBillItems(String itemsText) {
        List<String[]> items = new ArrayList<>();
        for (String line : itemsText.split("\n")) {
            if (line.isBlank()) {
                continue;
            }
            String[] parts = line.split(",");
            if (parts.length != 3) {
                throw new IllegalArgumentException("Each item line must be: name, quantity, price");
            }
            Integer.parseInt(parts[1].trim());
            new BigDecimal(parts[2].trim());
            items.add(parts);
        }
        if (items.isEmpty()) {
            throw new IllegalArgumentException("A bill needs at least one item");
        }
        return items;
    }

    // The total is always added up here, from the quantities and unit prices (never sent by the page).
    private BigDecimal billTotal(List<String[]> items) {
        BigDecimal total = BigDecimal.ZERO;
        for (String[] parts : items) {
            total = total.add(new BigDecimal(parts[2].trim()).multiply(BigDecimal.valueOf(Integer.parseInt(parts[1].trim()))));
        }
        return total;
    }

    private void insertBillItems(long billId, List<String[]> items) {
        for (String[] parts : items) {
            db.update("INSERT INTO bill_item (bill_id, name, quantity, unit_price) VALUES (?, ?, ?, ?)",
                    billId, parts[0].trim(), Integer.parseInt(parts[1].trim()), new BigDecimal(parts[2].trim()));
        }
    }

    // Split the bill (step 1 of splitting): create the bill's collection wallet, with me as the owner,
    // and link it to the bill (bill.shared_wallet_id, COLLECTED_THROUGH). Others then join from the bill page
    // (or are invited), choose their items (claimItem) and pay their share (payBillShare).
    // Only an 'open' bill can be split, so a bill never gets a second collection wallet
    // (the schema also has uq_bill_shared_wallet).
    // Why not CALL sp_create_shared_wallet? The procedure COMMITs on its own, which would end
    // this transaction half way (and release the FOR UPDATE lock on the bill).
    @Transactional
    public void startGroupCollection(Long userId, Long billId) {
        Map<String, Object> bill = db.queryForMap("SELECT * FROM bill WHERE bill_id = ? FOR UPDATE", billId);
        if (!bill.get("status").equals("open")) {
            throw new IllegalStateException("Only open bills can be split");
        }
        db.update("INSERT INTO wallet (name, wallet_type) VALUES (?, 'shared')", "Bill " + bill.get("bill_code"));
        long sharedWalletId = lastInsertId();
        db.update("INSERT INTO shared_wallet (shared_wallet_id, purpose, description) VALUES (?, 'bill_split', ?)",
                sharedWalletId, "Collecting money for bill " + bill.get("bill_code"));
        db.update("INSERT INTO shared_wallet_member (user_id, shared_wallet_id, member_role) VALUES (?, ?, 'owner')",
                userId, sharedWalletId);
        db.update("UPDATE bill SET status = 'collecting', shared_wallet_id = ? WHERE bill_id = ?",
                sharedWalletId, billId);
    }

    // What I owe for a bill: the sum of my item selections (bill_item_selection.allocated_amount).
    public BigDecimal billOwed(Long userId, Long billId) {
        return db.queryForObject(
                "SELECT COALESCE(SUM(s.allocated_amount), 0) FROM bill_item_selection s " +
                "JOIN bill_item i ON i.item_id = s.item_id WHERE i.bill_id = ? AND s.user_id = ?",
                BigDecimal.class, billId, userId);
    }

    // What I already paid into the bill's collection wallet: my completed transactions into it.
    public BigDecimal billPaid(Long userId, Long sharedWalletId) {
        return db.queryForObject(
                "SELECT COALESCE(SUM(t.amount), 0) FROM `transaction` t " +
                "JOIN wallet w ON w.wallet_id = t.sender_wallet_id " +
                "WHERE w.personal_user_id = ? AND t.receiver_wallet_id = ? AND t.status = 'completed'",
                BigDecimal.class, userId, sharedWalletId);
    }

    // Choose how many of an item I had (step 2 of splitting). The amount is calculated here from the stored
    // unit price: allocated_amount = quantity * unit_price. Quantity 0 removes my choice.
    // FOR UPDATE locks the item and its bill, so two people choosing the same item wait for each other.
    @Transactional
    public void claimItem(Long userId, Long billId, Long itemId, int quantity) {
        List<Map<String, Object>> rows = db.queryForList(
                "SELECT i.name, i.quantity, i.unit_price, bl.status, bl.shared_wallet_id FROM bill_item i " +
                "JOIN bill bl ON bl.bill_id = i.bill_id WHERE i.item_id = ? AND i.bill_id = ? FOR UPDATE",
                itemId, billId);
        if (rows.isEmpty()) {
            throw new IllegalArgumentException("This item is not on this bill");
        }
        Map<String, Object> item = rows.get(0);
        if (!item.get("status").equals("collecting")) {
            throw new IllegalStateException("Items are chosen only while the bill is being split");
        }
        Long sharedWalletId = (Long) item.get("shared_wallet_id");
        checkMember(userId, sharedWalletId);
        if (quantity < 0) {
            throw new IllegalArgumentException("The quantity cannot be negative");
        }
        BigDecimal unitPrice = (BigDecimal) item.get("unit_price");
        BigDecimal amount = unitPrice.multiply(BigDecimal.valueOf(quantity));

        if (amount.signum() == 0) {
            db.update("DELETE FROM bill_item_selection WHERE user_id = ? AND item_id = ?", userId, itemId);
        } else {
            BigDecimal others = db.queryForObject(
                    "SELECT COALESCE(SUM(allocated_amount), 0) FROM bill_item_selection WHERE item_id = ? AND user_id <> ?",
                    BigDecimal.class, itemId, userId);
            BigDecimal itemTotal = unitPrice.multiply(BigDecimal.valueOf(((Number) item.get("quantity")).longValue()));
            if (others.add(amount).compareTo(itemTotal) > 0) {
                throw new IllegalStateException("Not enough " + item.get("name") + " left: " +
                        itemTotal.subtract(others).divide(unitPrice, 0, RoundingMode.DOWN) + " not chosen yet");
            }
            // (the triggers trg_bis_allocation_ins/upd also refuse more than the item total)
            db.update("INSERT INTO bill_item_selection (user_id, item_id, allocated_amount) VALUES (?, ?, ?) " +
                      "ON DUPLICATE KEY UPDATE allocated_amount = ?", userId, itemId, amount, amount);
        }
        // My items can never cost less than what I already paid in (that money could not come back out).
        BigDecimal paid = billPaid(userId, sharedWalletId);
        if (billOwed(userId, billId).compareTo(paid) < 0) {
            throw new IllegalStateException("You already paid $" + paid + ": your items cannot cost less than that");
        }
    }

    // Pay my share (step 3 of splitting): what my items cost minus what I already paid,
    // from my personal wallet into the bill's collection wallet. The amount is never typed by the user.
    @Transactional
    public BigDecimal payBillShare(Long userId, Long myWalletId, Long billId) {
        Map<String, Object> bill = db.queryForMap("SELECT * FROM bill WHERE bill_id = ? FOR UPDATE", billId);
        if (!bill.get("status").equals("collecting")) {
            throw new IllegalStateException("This bill is not being split");
        }
        Long sharedWalletId = (Long) bill.get("shared_wallet_id");
        checkMember(userId, sharedWalletId);
        BigDecimal owed = billOwed(userId, billId);
        if (owed.signum() == 0) {
            throw new IllegalStateException("Choose your items first");
        }
        BigDecimal due = owed.subtract(billPaid(userId, sharedWalletId));
        if (due.signum() <= 0) {
            throw new IllegalStateException("Your share is already paid");
        }
        transfer(myWalletId, sharedWalletId, due, "transfer", null);

        // The last share: every item is fully chosen and the collection holds the whole total -> settle the bill
        // now (same transaction, the bill row is still locked), so nobody has to come back and press a button.
        BigDecimal total = (BigDecimal) bill.get("total_amount");
        BigDecimal allocated = db.queryForObject(
                "SELECT COALESCE(SUM(s.allocated_amount), 0) FROM bill_item_selection s " +
                "JOIN bill_item i ON i.item_id = s.item_id WHERE i.bill_id = ?", BigDecimal.class, billId);
        BigDecimal collected = db.queryForObject(
                "SELECT balance FROM wallet WHERE wallet_id = ?", BigDecimal.class, sharedWalletId);
        if (allocated.compareTo(total) == 0 && collected.compareTo(total) >= 0) {
            settleCollection(bill);
        }
        return due;
    }

    // Pays the whole bill to the business (bill_payment transaction into the business wallet).
    // Open bill: from my own wallet ("Pay full bill").
    // Collecting bill (step 4 of splitting): settled from the collection wallet (settleCollection). Normally that
    // happens by itself with the last share (payBillShare); this is the manual way for a collection that is
    // already complete: by its owner or a spender, or by the owner of the business that is being paid.
    @Transactional
    public void payBill(Long userId, Long myWalletId, Long billId) {
        Map<String, Object> bill = db.queryForMap("SELECT * FROM bill WHERE bill_id = ? FOR UPDATE", billId);
        // bill.status is 'open', 'collecting', 'paid' or 'cancelled': only the first two can be paid.
        // This check comes before any UPDATE, so a refused payment changes nothing.
        String status = (String) bill.get("status");
        if (!status.equals("open") && !status.equals("collecting")) {
            throw new IllegalStateException("This bill is " + status + " and cannot be paid");
        }
        if (status.equals("collecting")) {
            Long ownerId = db.queryForObject(
                    "SELECT owner_user_id FROM business WHERE business_id = ?", Long.class, bill.get("business_id"));
            if (!userId.equals(ownerId)) {
                checkRole(userId, (Long) bill.get("shared_wallet_id"), Rules.ROLES_THAT_CAN_SPEND);
            }
            settleCollection(bill);
            return;
        }
        long transactionId = transfer(myWalletId, businessWalletOf(bill), (BigDecimal) bill.get("total_amount"),
                "bill_payment", null);
        db.update("UPDATE bill SET status = 'paid', transaction_id = ?, paid_at = NOW() WHERE bill_id = ?",
                transactionId, bill.get("bill_id"));
    }

    // Settle a split bill: the whole total from the collection wallet to the business wallet, bill 'paid',
    // collection wallet 'closed' (kept as history). Called only inside payBill / payBillShare, whose transaction
    // holds the bill row lock (FOR UPDATE) and has checked it is 'collecting': the business is credited once.
    private void settleCollection(Map<String, Object> bill) {
        Long collection = (Long) bill.get("shared_wallet_id");
        BigDecimal total = (BigDecimal) bill.get("total_amount");
        BigDecimal collected = db.queryForObject(
                "SELECT balance FROM wallet WHERE wallet_id = ?", BigDecimal.class, collection);
        if (collected.compareTo(total) < 0) {
            throw new IllegalStateException("Collected $" + collected + " of $" + total + ": $" +
                    total.subtract(collected) + " is still missing");
        }
        long transactionId = transfer(collection, businessWalletOf(bill), total, "bill_payment", null);
        db.update("UPDATE bill SET status = 'paid', transaction_id = ?, paid_at = NOW() WHERE bill_id = ?",
                transactionId, bill.get("bill_id"));
        db.update("UPDATE wallet SET status = 'closed' WHERE wallet_id = ?", collection);
    }

    private Long businessWalletOf(Map<String, Object> bill) {
        return db.queryForObject("SELECT wallet_id FROM business WHERE business_id = ?", Long.class, bill.get("business_id"));
    }
}
