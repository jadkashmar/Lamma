package lamma;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.SessionAttribute;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

// Businesses issue bills. Customers open a bill by its code, claim items, and pay
// (alone, or together through a shared wallet).
@Controller
public class BusinessController {

    private final JdbcTemplate db;
    private final Bank bank;

    public BusinessController(JdbcTemplate db, Bank bank) {
        this.db = db;
        this.bank = bank;
    }

    // ---------------------------------------------------------------- business owner side
    // Managing businesses and issuing bills is only for business owners (see Bank.isBusinessAccount);
    // registering a business is open to every signed-in user.

    @GetMapping("/business")
    public String page(@SessionAttribute Long userId, @RequestParam(required = false) Long id,
                       @RequestParam(defaultValue = "false") boolean cancelled, Model model) {
        bank.checkBusinessAccount(userId);
        // the selector shows all my businesses; the page shows one: ?id=..., or the first one.
        // The id must be one of MY businesses (owner_user_id = session user), checked before reading its data.
        List<Map<String, Object>> businesses = bank.myBusinesses(userId);
        Map<String, Object> selected = businesses.get(0);
        if (id != null) {
            selected = businesses.stream()
                    .filter(b -> id.equals(((Number) b.get("business_id")).longValue()))
                    .findFirst()
                    .orElseThrow(() -> new IllegalStateException("This is not one of your businesses"));
        }
        model.addAttribute("businesses", businesses);
        model.addAttribute("selected", selected);
        // cancelled bills are hidden unless ?cancelled=true ("Show cancelled bills")
        model.addAttribute("showCancelled", cancelled);
        model.addAttribute("bills", db.queryForList(
                "SELECT * FROM bill WHERE business_id = ? AND (? OR status <> 'cancelled') ORDER BY created_at DESC",
                selected.get("business_id"), cancelled));
        // the selected business wallet's history (the same view and fragment as Home)
        model.addAttribute("history", db.queryForList(
                "SELECT * FROM v_wallet_activity WHERE wallet_id = ? ORDER BY created_at DESC LIMIT ?",
                selected.get("wallet_id"), Rules.HOME_HISTORY_ROWS));
        return "business";
    }

    // Register a business (Settings or My businesses): any signed-in user, for themselves (USER OWNS 0..n BUSINESS).
    // The owner is always the session's user, never a value from the form. No new user or personal wallet is made.
    @PostMapping("/business")
    public String create(@SessionAttribute Long userId, @RequestParam String displayName,
                         @RequestParam String legalName, @RequestParam(required = false) String industry,
                         RedirectAttributes redirect) {
        if (displayName.isBlank() || legalName.isBlank()) {
            throw new IllegalArgumentException("Enter the business name and legal name");
        }
        bank.createBusiness(userId, displayName.trim(), legalName.trim(),
                industry == null || industry.isBlank() ? null : industry.trim());
        redirect.addFlashAttribute("success", "Business " + displayName.trim() + " registered");
        return "redirect:/business";
    }

    @PostMapping("/business/{id}/bills")
    public String createBill(@SessionAttribute Long userId, @PathVariable Long id, @RequestParam String items) {
        Integer owned = db.queryForObject(
                "SELECT COUNT(*) FROM business WHERE business_id = ? AND owner_user_id = ? AND status = 'active'",
                Integer.class, id, userId);
        if (owned == 0) {
            throw new IllegalStateException("This is not one of your active businesses");
        }
        bank.createBill(id, items);
        return "redirect:/business?id=" + id;   // stay on the business the bill was issued for
    }

    // Edit an open bill from the merchant view (the same item dialog as Issue bill). Bank.updateBill checks it.
    @PostMapping("/bills/{id}/edit")
    public String editBill(@SessionAttribute Long userId, @PathVariable Long id, @RequestParam String items,
                           RedirectAttributes redirect) {
        bank.updateBill(userId, id, items);
        redirect.addFlashAttribute("success", "Bill updated");
        return "redirect:/bills/" + id + "?as=business";
    }

    // Cancel a bill (never deleted: bill.status = 'cancelled', items and links stay). Only the owner of the business,
    // only while nobody has paid or started a split. One UPDATE: it takes the bill row lock, like payBill and
    // startGroupCollection, so it cannot overlap with them. A cancelled bill is then refused everywhere
    // (payBill: open/collecting only, startGroupCollection: open only, claimItem/join/share: collecting only).
    @PostMapping("/bills/{id}/cancel")
    public String cancelBill(@SessionAttribute Long userId, @PathVariable Long id, RedirectAttributes redirect) {
        int changed = db.update(
                "UPDATE bill bl JOIN business b ON b.business_id = bl.business_id SET bl.status = 'cancelled' " +
                "WHERE bl.bill_id = ? AND b.owner_user_id = ? AND bl.status = 'open' AND bl.shared_wallet_id IS NULL",
                id, userId);
        if (changed == 0) {
            throw new IllegalStateException("Only an open bill of your business, not yet split or paid, can be cancelled");
        }
        redirect.addFlashAttribute("info", "Bill cancelled");
        return "redirect:/bills/" + id + "?as=business";
    }

    // ---------------------------------------------------------------- customer side

    // The "Open bill" dialog (round button in the menu): find the bill by its code.
    // If no bill has this code, ErrorHandler sends the message back as "billError" and the dialog opens again.
    @GetMapping("/bill")
    public String findBill(@RequestParam String code) {
        List<Long> found = db.queryForList(
                "SELECT bill_id FROM bill WHERE bill_code = ?", Long.class, code.trim().toUpperCase());
        if (found.isEmpty()) {
            throw new IllegalArgumentException("No bill with code " + code);
        }
        return "redirect:/bills/" + found.get(0);
    }

    // The bill page. It is also the page of the bill's collection wallet (SharedWalletController.view sends it here).
    // Open bill: items + "Pay full bill" / "Split with others". Collecting: everyone's items, shares, payments.
    // ?as=business (the link in My businesses): the merchant view of the same page, only for the owner of the
    // business that issued the bill. Without it (bill code, QR, Open bill) everyone, the owner too, is a customer.
    @GetMapping("/bills/{id}")
    public String viewBill(@SessionAttribute Long userId, @PathVariable Long id,
                           @RequestParam(required = false) String as, Model model) {
        Map<String, Object> bill = db.queryForMap(
                "SELECT bl.*, b.display_name, b.owner_user_id, b.wallet_id AS business_wallet_id, w.balance AS collected " +
                "FROM bill bl JOIN business b ON b.business_id = bl.business_id " +
                "LEFT JOIN wallet w ON w.wallet_id = bl.shared_wallet_id " +
                "WHERE bl.bill_id = ?", id);
        model.addAttribute("bill", bill);
        if ("business".equals(as)) {
            if (!bill.get("owner_user_id").equals(userId)) {
                throw new IllegalStateException("Only the business that issued this bill can manage it");
            }
            model.addAttribute("merchant", true);
            // the payment the business received (bill.transaction_id), and the business wallet's history
            model.addAttribute("received", db.queryForList(
                    "SELECT amount, reference_code, COALESCE(completed_at, created_at) AS received_at " +
                    "FROM `transaction` WHERE transaction_id = ?", bill.get("transaction_id")));
            model.addAttribute("businessHistory", db.queryForList(
                    "SELECT * FROM v_wallet_activity WHERE wallet_id = ? ORDER BY created_at DESC LIMIT ?",
                    bill.get("business_wallet_id"), Rules.HOME_HISTORY_ROWS));
        }
        // each item: my quantity, and how many are still free for me (quantity minus what the others chose).
        // A choice is stored as an amount (allocated_amount = quantity * unit_price), so quantity = amount / price.
        model.addAttribute("items", db.queryForList(
                "SELECT i.*, i.quantity * i.unit_price AS line_total, " +
                "       COALESCE(SUM(CASE WHEN s.user_id = ? THEN s.allocated_amount END), 0) AS my_amount, " +
                "       COALESCE(ROUND(SUM(CASE WHEN s.user_id = ? THEN s.allocated_amount END) / NULLIF(i.unit_price, 0)), 0) AS my_qty, " +
                "       i.quantity - COALESCE(ROUND(SUM(CASE WHEN s.user_id <> ? THEN s.allocated_amount END) / NULLIF(i.unit_price, 0)), 0) AS max_qty, " +
                "       GROUP_CONCAT(u.first_name, ' ×', ROUND(s.allocated_amount / NULLIF(i.unit_price, 0)) SEPARATOR ', ') AS chosen_by " +
                "FROM bill_item i LEFT JOIN bill_item_selection s ON s.item_id = i.item_id " +
                "LEFT JOIN `user` u ON u.user_id = s.user_id " +
                "WHERE i.bill_id = ? GROUP BY i.item_id ORDER BY i.item_id", userId, userId, userId, id));

        Object sharedWalletId = bill.get("shared_wallet_id");
        if (sharedWalletId != null) {
            // everyone in the split: what their items cost (Bank.billOwed) and what they paid in (Bank.billPaid)
            List<Map<String, Object>> people = db.queryForList(
                    "SELECT u.user_id, u.first_name, u.last_name, m.member_role, " +
                    "  (SELECT COALESCE(SUM(s.allocated_amount), 0) FROM bill_item_selection s " +
                    "     JOIN bill_item i ON i.item_id = s.item_id WHERE i.bill_id = ? AND s.user_id = u.user_id) AS owed, " +
                    "  (SELECT COALESCE(SUM(t.amount), 0) FROM `transaction` t JOIN wallet pw ON pw.wallet_id = t.sender_wallet_id " +
                    "     WHERE pw.personal_user_id = u.user_id AND t.receiver_wallet_id = m.shared_wallet_id " +
                    "       AND t.status = 'completed') AS paid " +
                    "FROM shared_wallet_member m JOIN `user` u ON u.user_id = m.user_id " +
                    "WHERE m.shared_wallet_id = ? ORDER BY m.joined_at", id, sharedWalletId);
            model.addAttribute("people", people);
            model.addAttribute("me", people.stream().filter(p -> p.get("user_id").equals(userId)).findFirst().orElse(null));
            model.addAttribute("history", db.queryForList(
                    "SELECT * FROM v_wallet_activity WHERE wallet_id = ? ORDER BY created_at DESC", sharedWalletId));
        }
        return "bill";
    }

    // Split with others: create (only once) the bill's collection wallet. Bank.startGroupCollection.
    @PostMapping("/bills/{id}/collect")
    public String startGroupCollection(@SessionAttribute Long userId, @PathVariable Long id, RedirectAttributes redirect) {
        bank.startGroupCollection(userId, id);
        redirect.addFlashAttribute("success", "Split started: choose your items, then share the bill code");
        return "redirect:/bills/" + id;
    }

    // Anyone with the bill code can join its split (or the starter invites them from the bill page).
    @PostMapping("/bills/{id}/join")
    public String join(@SessionAttribute Long userId, @PathVariable Long id, RedirectAttributes redirect) {
        Map<String, Object> bill = db.queryForMap("SELECT status, shared_wallet_id FROM bill WHERE bill_id = ?", id);
        if (!bill.get("status").equals("collecting")) {
            throw new IllegalStateException("This bill is not being split");
        }
        // member_role defaults to 'contributor'; IGNORE: joining twice changes nothing
        db.update("INSERT IGNORE INTO shared_wallet_member (user_id, shared_wallet_id) VALUES (?, ?)",
                userId, bill.get("shared_wallet_id"));
        redirect.addFlashAttribute("success", "You joined the split");
        return "redirect:/bills/" + id;
    }

    // Choose how many of an item I had. The amount is calculated on the server (Bank.claimItem).
    @PostMapping("/bills/{id}/claim")
    public String claim(@SessionAttribute Long userId, @PathVariable Long id,
                        @RequestParam Long itemId, @RequestParam int quantity) {
        bank.claimItem(userId, id, itemId, quantity);
        return "redirect:/bills/" + id;
    }

    // Pay my share: what my items cost minus what I already paid (Bank.payBillShare).
    @PostMapping("/bills/{id}/share")
    public String payShare(@SessionAttribute Long userId, @SessionAttribute Long walletId, @PathVariable Long id,
                           RedirectAttributes redirect) {
        BigDecimal paid = bank.payBillShare(userId, walletId, id);
        boolean settled = "paid".equals(db.queryForObject("SELECT status FROM bill WHERE bill_id = ?", String.class, id));
        redirect.addFlashAttribute("success", "You paid your share of $" + paid +
                (settled ? ". Everything is collected: the bill is paid" : ""));
        return "redirect:/bills/" + id;
    }

    // Open bill: pay it all from my wallet. Collecting bill: settle it from the collection wallet. Bank.payBill.
    @PostMapping("/bills/{id}/pay")
    public String pay(@SessionAttribute Long userId, @SessionAttribute Long walletId, @PathVariable Long id,
                      RedirectAttributes redirect) {
        bank.payBill(userId, walletId, id);
        redirect.addFlashAttribute("success", "The bill is paid");
        return "redirect:/bills/" + id;
    }
}
