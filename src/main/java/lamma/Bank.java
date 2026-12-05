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

    public Map<String, Object> findUserByPhone(String phone) {
        List<Map<String, Object>> rows = db.queryForList(
                "SELECT u.*, w.wallet_id FROM `user` u " +
                "JOIN wallet w ON w.personal_user_id = u.user_id WHERE u.phone = ?", phone);
        if (rows.isEmpty()) {
            throw new IllegalArgumentException("No user with phone " + phone);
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
        // clear message here; without it MySQL would refuse it anyway (chk_transaction_not_self)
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

    // ---------------------------------------------------------------- shared wallet expenses

    // Saves the expense, then splits it equally between the members:
    // every member except me gets a payment request for their share.
    @Transactional
    public void addExpense(Long userId, Long sharedWalletId, String title, BigDecimal amount,
                           Long categoryId, String billingPeriod, String expenseDate) {
        db.update("INSERT INTO expense (shared_wallet_id, category_id, title, total_amount, " +
                  "split_method, billing_period, expense_date) VALUES (?, ?, ?, ?, 'equal', ?, ?)",
                sharedWalletId, categoryId, title, amount, billingPeriod, expenseDate);
        long expenseId = lastInsertId();

        List<Long> members = db.queryForList(
                "SELECT user_id FROM shared_wallet_member WHERE shared_wallet_id = ?",
                Long.class, sharedWalletId);
        BigDecimal share = amount.divide(BigDecimal.valueOf(members.size()), 2, RoundingMode.UP);

        for (Long memberId : members) {
            if (memberId.equals(userId)) {
                continue;
            }
            db.update("INSERT INTO payment_request (requester_id, payer_id, destination_wallet_id, " +
                      "expense_id, amount, description) VALUES (?, ?, ?, ?, ?, ?)",
                    userId, memberId, sharedWalletId, expenseId, share, "Your share of: " + title);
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
        // 1. read the lines and add up the total
        List<String[]> items = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO;
        for (String line : itemsText.split("\n")) {
            if (line.isBlank()) {
                continue;
            }
            String[] parts = line.split(",");
            if (parts.length != 3) {
                throw new IllegalArgumentException("Each item line must be: name, quantity, price");
            }
            int quantity = Integer.parseInt(parts[1].trim());
            BigDecimal unitPrice = new BigDecimal(parts[2].trim());
            total = total.add(unitPrice.multiply(BigDecimal.valueOf(quantity)));
            items.add(parts);
        }
        if (items.isEmpty()) {
            throw new IllegalArgumentException("A bill needs at least one item");
        }

        // 2. save the bill, then its items
        db.update("INSERT INTO bill (business_id, bill_code, total_amount) VALUES (?, ?, ?)",
                businessId, randomCode(Rules.BILL_CODE_LENGTH), total);
        long billId = lastInsertId();

        for (String[] parts : items) {
            db.update("INSERT INTO bill_item (bill_id, name, quantity, unit_price) VALUES (?, ?, ?, ?)",
                    billId, parts[0].trim(), Integer.parseInt(parts[1].trim()), new BigDecimal(parts[2].trim()));
        }
    }

    // Splitting a bill with friends: create a shared wallet for the bill.
    // Everyone who claimed an item becomes a member and puts their share into it.
    @Transactional
    public void startGroupCollection(Long userId, Long billId) {
        Map<String, Object> bill = db.queryForMap("SELECT * FROM bill WHERE bill_id = ? FOR UPDATE", billId);
        if (!bill.get("status").equals("open")) {
            throw new IllegalStateException("Only open bills can be split");
        }

        // 1. a new shared wallet, with me as the owner
        db.update("INSERT INTO wallet (name, wallet_type) VALUES (?, 'shared')", "Bill " + bill.get("bill_code"));
        long sharedWalletId = lastInsertId();
        db.update("INSERT INTO shared_wallet (shared_wallet_id, purpose, description) VALUES (?, 'bill_split', ?)",
                sharedWalletId, "Collecting money for bill " + bill.get("bill_code"));
        db.update("INSERT INTO shared_wallet_member (user_id, shared_wallet_id, member_role) VALUES (?, ?, 'owner')",
                userId, sharedWalletId);

        // 2. everyone else who claimed an item on this bill becomes a member (role: contributor)
        db.update("INSERT INTO shared_wallet_member (user_id, shared_wallet_id) " +
                  "SELECT DISTINCT s.user_id, ? FROM bill_item_selection s " +
                  "JOIN bill_item i ON i.item_id = s.item_id " +
                  "WHERE i.bill_id = ? AND s.user_id <> ?",
                sharedWalletId, billId, userId);

        // 3. link the bill to the wallet
        db.update("UPDATE bill SET status = 'collecting', shared_wallet_id = ? WHERE bill_id = ?",
                sharedWalletId, billId);
    }

    // How much I claimed on a bill (the sum of my claims on its items).
    public BigDecimal myBillShare(Long userId, Long billId) {
        return db.queryForObject(
                "SELECT COALESCE(SUM(s.allocated_amount), 0) FROM bill_item_selection s " +
                "JOIN bill_item i ON i.item_id = s.item_id WHERE i.bill_id = ? AND s.user_id = ?",
                BigDecimal.class, billId, userId);
    }

    // How much money went from one wallet into another (e.g. from me into a bill's shared wallet).
    public BigDecimal paidInto(Long fromWallet, Long toWallet) {
        return db.queryForObject(
                "SELECT COALESCE(SUM(amount), 0) FROM `transaction` " +
                "WHERE sender_wallet_id = ? AND receiver_wallet_id = ? AND status = 'completed'",
                BigDecimal.class, fromWallet, toWallet);
    }

    // "Pay my share" on a bill being collected: puts what I claimed into the bill's shared wallet,
    // minus what I already put in. The bill itself is still paid in one go at the end
    // ("Pay the bill from the shared wallet" -> payBill).
    @Transactional
    public void payMyShare(Long userId, Long myWalletId, Long billId) {
        Map<String, Object> bill = db.queryForMap("SELECT * FROM bill WHERE bill_id = ? FOR UPDATE", billId);
        if (!bill.get("status").equals("collecting")) {
            throw new IllegalStateException("Start a group collection first");
        }
        Long sharedWalletId = (Long) bill.get("shared_wallet_id");
        checkMember(userId, sharedWalletId);

        BigDecimal left = myBillShare(userId, billId).subtract(paidInto(myWalletId, sharedWalletId));
        if (left.signum() <= 0) {
            throw new IllegalStateException("You already paid your share");
        }
        transfer(myWalletId, sharedWalletId, left, "transfer", null);
    }

    // Pays the whole bill to the business.
    // If a group collection was started, the money comes from the group's shared wallet,
    // otherwise from my own wallet.
    @Transactional
    public void payBill(Long userId, Long myWalletId, Long billId) {
        Map<String, Object> bill = db.queryForMap("SELECT * FROM bill WHERE bill_id = ? FOR UPDATE", billId);
        if (bill.get("status").equals("paid")) {
            throw new IllegalStateException("This bill is already paid");
        }

        Long payFrom = myWalletId;
        if (bill.get("status").equals("collecting")) {
            payFrom = (Long) bill.get("shared_wallet_id");
            checkRole(userId, payFrom, Rules.ROLES_THAT_CAN_SPEND);
        }
        Long businessWallet = db.queryForObject(
                "SELECT wallet_id FROM business WHERE business_id = ?", Long.class, bill.get("business_id"));

        long transactionId = transfer(payFrom, businessWallet, (BigDecimal) bill.get("total_amount"),
                "bill_payment", null);

        db.update("UPDATE bill SET status = 'paid', transaction_id = ?, paid_at = NOW() WHERE bill_id = ?",
                transactionId, billId);
    }
}
