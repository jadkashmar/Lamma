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
    public String page(@SessionAttribute Long userId, Model model) {
        bank.checkBusinessAccount(userId);
        model.addAttribute("businesses", bank.myBusinesses(userId));
        model.addAttribute("bills", db.queryForList(
                "SELECT bl.*, b.display_name FROM bill bl JOIN business b ON b.business_id = bl.business_id " +
                "WHERE b.owner_user_id = ? ORDER BY bl.created_at DESC", userId));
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
        return "redirect:/business";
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

    @GetMapping("/bills/{id}")
    public String viewBill(@PathVariable Long id, Model model) {
        model.addAttribute("bill", db.queryForMap(
                "SELECT bl.*, b.display_name, w.balance AS collected " +
                "FROM bill bl JOIN business b ON b.business_id = bl.business_id " +
                "LEFT JOIN wallet w ON w.wallet_id = bl.shared_wallet_id " +
                "WHERE bl.bill_id = ?", id));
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
    // Anyone signed in who has the bill (its code) may claim; the item must belong to THIS bill
    // (bill_item.bill_id, the CONTAINS relationship), and the bill must still be open.
    @PostMapping("/bills/{id}/claim")
    public String claim(@SessionAttribute Long userId, @PathVariable Long id,
                        @RequestParam Long itemId, @RequestParam BigDecimal amount) {
        List<String> status = db.queryForList(
                "SELECT bl.status FROM bill_item i JOIN bill bl ON bl.bill_id = i.bill_id " +
                "WHERE i.item_id = ? AND i.bill_id = ?", String.class, itemId, id);
        if (status.isEmpty()) {
            throw new IllegalArgumentException("This item is not on this bill");
        }
        if (!status.get(0).equals("open")) {
            throw new IllegalStateException("Items can only be claimed while the bill is open");
        }
        if (amount.signum() <= 0 || amount.stripTrailingZeros().scale() > 2) {
            throw new IllegalArgumentException("Enter an amount above 0 with at most 2 decimals");
        }
        // (the trigger trg_bis_allocation_ins/upd stops claims above the item's total)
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

    @PostMapping("/bills/{id}/pay")
    public String pay(@SessionAttribute Long userId, @SessionAttribute Long walletId, @PathVariable Long id,
                      RedirectAttributes redirect) {
        bank.payBill(userId, walletId, id);
        redirect.addFlashAttribute("success", "The bill is paid");
        return "redirect:/bills/" + id;
    }
}
