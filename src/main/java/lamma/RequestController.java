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

// Payment requests: ask someone for money, or create an open QR code anyone can pay.
@Controller
public class RequestController {

    private final JdbcTemplate db;
    private final Bank bank;

    public RequestController(JdbcTemplate db, Bank bank) {
        this.db = db;
        this.bank = bank;
    }

    @GetMapping("/requests")
    public String page(@SessionAttribute Long userId, Model model) {
        bank.expireOldRequests();
        // requests other people sent to me
        model.addAttribute("incoming", db.queryForList(
                "SELECT p.*, CONCAT(u.first_name, ' ', u.last_name) AS requester " +
                "FROM payment_request p JOIN `user` u ON u.user_id = p.requester_id " +
                "WHERE p.payer_id = ? ORDER BY p.created_at DESC", userId));
        // requests I created
        model.addAttribute("outgoing", db.queryForList(
                "SELECT p.*, CONCAT(u.first_name, ' ', u.last_name) AS payer " +
                "FROM payment_request p LEFT JOIN `user` u ON u.user_id = p.payer_id " +
                "WHERE p.requester_id = ? ORDER BY p.created_at DESC", userId));
        return "requests";
    }

    @PostMapping("/requests")
    public String create(@SessionAttribute Long userId, @SessionAttribute Long walletId,
                         @RequestParam(required = false) String phone, @RequestParam BigDecimal amount,
                         @RequestParam(required = false) String description, RedirectAttributes redirect) {
        if (phone == null || phone.isBlank()) {
            // Open request: no payer yet. Anyone with the QR code can pay it until it expires.
            String code = Bank.randomCode(Rules.QR_CODE_LENGTH);
            db.update("INSERT INTO payment_request (requester_id, destination_wallet_id, amount, description, " +
                      "qr_type, qr_token, expires_at) VALUES (?, ?, ?, ?, 'dynamic', ?, NOW() + INTERVAL ? HOUR)",
                    userId, walletId, amount, description, code, Rules.QR_REQUEST_VALID_HOURS);
            redirect.addFlashAttribute("success", "QR code " + code + " created");
        } else {
            Map<String, Object> payer = bank.findUserByPhone(phone);
            if (payer.get("user_id").equals(userId)) {
                throw new IllegalArgumentException("You cannot request money from yourself");
            }
            db.update("INSERT INTO payment_request (requester_id, payer_id, destination_wallet_id, amount, description) " +
                      "VALUES (?, ?, ?, ?, ?)", userId, payer.get("user_id"), walletId, amount, description);
            redirect.addFlashAttribute("success", "Request sent to " + payer.get("first_name") + " " + payer.get("last_name"));
        }
        return "redirect:/requests";
    }

    @PostMapping("/requests/{id}/pay")
    public String pay(@SessionAttribute Long userId, @SessionAttribute Long walletId, @PathVariable Long id,
                      RedirectAttributes redirect) {
        bank.payRequest(userId, walletId, id);
        redirect.addFlashAttribute("success", "Request paid");
        return "redirect:/requests";
    }

    @PostMapping("/requests/{id}/decline")
    public String decline(@SessionAttribute Long userId, @PathVariable Long id, RedirectAttributes redirect) {
        int changed = db.update("UPDATE payment_request SET status = 'declined', responded_at = NOW() " +
                  "WHERE request_id = ? AND payer_id = ? AND status = 'pending'", id, userId);
        if (changed > 0) {
            redirect.addFlashAttribute("info", "Request declined");
        }
        return "redirect:/requests";
    }

    // Pay an open request by typing its QR code.
    @PostMapping("/requests/pay-code")
    public String payByCode(@SessionAttribute Long userId, @SessionAttribute Long walletId, @RequestParam String code,
                            RedirectAttributes redirect) {
        List<Long> found = db.queryForList(
                "SELECT request_id FROM payment_request WHERE qr_token = ?", Long.class, code.trim().toUpperCase());
        if (found.isEmpty()) {
            throw new IllegalArgumentException("No request with code " + code);
        }
        bank.payRequest(userId, walletId, found.get(0));
        redirect.addFlashAttribute("success", "Request paid");
        return "redirect:/requests";
    }
}
