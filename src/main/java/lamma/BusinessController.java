package lamma;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.SessionAttribute;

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

    @GetMapping("/business")
    public String page(@SessionAttribute Long userId, Model model) {
        model.addAttribute("businesses", db.queryForList(
                "SELECT b.*, w.balance FROM business b JOIN wallet w ON w.wallet_id = b.wallet_id " +
                "WHERE b.owner_user_id = ? ORDER BY b.display_name", userId));
        model.addAttribute("bills", db.queryForList(
                "SELECT bl.*, b.display_name FROM bill bl JOIN business b ON b.business_id = bl.business_id " +
                "WHERE b.owner_user_id = ? ORDER BY bl.created_at DESC", userId));
        return "business";
    }

    @PostMapping("/business")
    public String create(@SessionAttribute Long userId, @RequestParam String displayName,
                         @RequestParam String legalName, @RequestParam(required = false) String industry) {
        bank.createBusiness(userId, displayName, legalName, industry);
        return "redirect:/business";
    }

    @PostMapping("/business/{id}/bills")
    public String createBill(@SessionAttribute Long userId, @PathVariable Long id, @RequestParam String items) {
        Integer owned = db.queryForObject(
                "SELECT COUNT(*) FROM business WHERE business_id = ? AND owner_user_id = ?", Integer.class, id, userId);
        if (owned == 0) {
            throw new IllegalStateException("This is not your business");
        }
        bank.createBill(id, items);
        return "redirect:/business";
    }

    // Move money from the business wallet to my personal wallet (only the owner can).
    // Type 'transfer', not 'withdrawal': the money stays in Lamma (see chk_transaction_endpoints).
    @PostMapping("/business/{id}/withdraw")
    public String withdraw(@SessionAttribute Long userId, @SessionAttribute Long walletId,
                           @PathVariable Long id, @RequestParam BigDecimal amount) {
        List<Long> businessWallet = db.queryForList(
                "SELECT wallet_id FROM business WHERE business_id = ? AND owner_user_id = ?", Long.class, id, userId);
        if (businessWallet.isEmpty()) {
            throw new IllegalStateException("This is not your business");
        }
        bank.transfer(businessWallet.get(0), walletId, amount, "transfer", null);
        return "redirect:/business";
    }

    // ---------------------------------------------------------------- customer side

    // The "Open bill" box in the menu: find the bill by its code.
    @GetMapping("/bill")
    public String findBill(@RequestParam String code) {
        List<Long> found = db.queryForList(
                "SELECT bill_id FROM bill WHERE bill_code = ?", Long.class, code.trim().toUpperCase());
        if (found.isEmpty()) {
            throw new IllegalArgumentException("No bill with code " + code);
        }
        return "redirect:/bills/" + found.get(0);
    }

    @GetMapping("/bills/{id}")
    public String viewBill(@SessionAttribute Long userId, @SessionAttribute Long walletId,
                           @PathVariable Long id, Model model) {
        Map<String, Object> bill = db.queryForMap(
                "SELECT bl.*, b.display_name, w.balance AS collected " +
                "FROM bill bl JOIN business b ON b.business_id = bl.business_id " +
                "LEFT JOIN wallet w ON w.wallet_id = bl.shared_wallet_id " +
                "WHERE bl.bill_id = ?", id);
        model.addAttribute("bill", bill);
        // for "Pay my share": what I claimed, and what I already put into the bill's shared wallet
        model.addAttribute("myShare", bank.myBillShare(userId, id));
        model.addAttribute("myPaid", bank.paidInto(walletId, (Long) bill.get("shared_wallet_id")));
        // each item, with how much has been claimed and by whom
        model.addAttribute("items", db.queryForList(
                "SELECT i.*, i.quantity * i.unit_price AS line_total, " +
                "       COALESCE(SUM(s.allocated_amount), 0) AS claimed, " +
                "       GROUP_CONCAT(u.first_name, ' (', s.allocated_amount, ')' SEPARATOR ', ') AS claimed_by " +
                "FROM bill_item i " +
                "LEFT JOIN bill_item_selection s ON s.item_id = i.item_id " +
                "LEFT JOIN `user` u ON u.user_id = s.user_id " +
                "WHERE i.bill_id = ? GROUP BY i.item_id", id));
        return "bill";
    }

    // Claim (part of) an item: "I had this, I'll pay this much of it".
    @PostMapping("/bills/{id}/claim")
    public String claim(@SessionAttribute Long userId, @PathVariable Long id,
                        @RequestParam Long itemId, @RequestParam BigDecimal amount) {
        String status = db.queryForObject("SELECT status FROM bill WHERE bill_id = ?", String.class, id);
        if (!status.equals("open")) {
            throw new IllegalStateException("Items can only be claimed while the bill is open");
        }
        // itemId comes from the page, so check it really is an item of THIS bill
        Integer onThisBill = db.queryForObject(
                "SELECT COUNT(*) FROM bill_item WHERE item_id = ? AND bill_id = ?", Integer.class, itemId, id);
        if (onThisBill == 0) {
            throw new IllegalArgumentException("This item is not on this bill");
        }
        // If I already claimed this item, change my amount instead of adding a second row.
        db.update("INSERT INTO bill_item_selection (user_id, item_id, allocated_amount) VALUES (?, ?, ?) " +
                  "ON DUPLICATE KEY UPDATE allocated_amount = ?", userId, itemId, amount, amount);
        return "redirect:/bills/" + id;
    }

    @PostMapping("/bills/{id}/collect")
    public String startGroupCollection(@SessionAttribute Long userId, @PathVariable Long id) {
        bank.startGroupCollection(userId, id);
        return "redirect:/bills/" + id;
    }

    @PostMapping("/bills/{id}/pay-share")
    public String payMyShare(@SessionAttribute Long userId, @SessionAttribute Long walletId, @PathVariable Long id) {
        bank.payMyShare(userId, walletId, id);
        return "redirect:/bills/" + id;
    }

    @PostMapping("/bills/{id}/pay")
    public String pay(@SessionAttribute Long userId, @SessionAttribute Long walletId, @PathVariable Long id) {
        bank.payBill(userId, walletId, id);
        return "redirect:/bills/" + id;
    }
}
