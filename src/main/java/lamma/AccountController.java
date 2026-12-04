package lamma;

import jakarta.servlet.http.HttpSession;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.SessionAttribute;

import java.math.BigDecimal;
import java.util.Map;

// Sign in, register, and the Home page (balance, send money, add money, history).
@Controller
public class AccountController {

    private final JdbcTemplate db;
    private final Bank bank;

    public AccountController(JdbcTemplate db, Bank bank) {
        this.db = db;
        this.bank = bank;
    }

    @GetMapping("/login")
    public String loginPage() {
        return "login";
    }

    // Sign in with phone number + PIN.
    // After Rules.MAX_WRONG_PIN_ATTEMPTS wrong PINs in a row the account is locked for Rules.LOCK_MINUTES.
    @PostMapping("/login")
    public String login(@RequestParam String phone, @RequestParam String pin, HttpSession session) {
        Map<String, Object> user = bank.findUserByPhone(phone);
        Long userId = (Long) user.get("user_id");

        Integer locked = db.queryForObject(
                "SELECT COUNT(*) FROM `user` WHERE user_id = ? AND locked_until > NOW()", Integer.class, userId);
        if (locked > 0) {
            throw new IllegalStateException("Too many wrong PINs. Try again in a few minutes.");
        }

        // MySQL hashes the PIN the same way sp_register_user did, and compares the hashes.
        Integer correct = db.queryForObject(
                "SELECT COUNT(*) FROM `user` WHERE user_id = ? AND pin_hash = SHA2(CONCAT(phone, ?), 256)",
                Integer.class, userId, pin);
        if (correct == 0) {
            int attempts = ((Number) user.get("failed_pin_attempts")).intValue() + 1;
            if (attempts >= Rules.MAX_WRONG_PIN_ATTEMPTS) {
                // lock the account and start counting again from 0 after the lock
                db.update("UPDATE `user` SET failed_pin_attempts = 0, locked_until = NOW() + INTERVAL ? MINUTE " +
                          "WHERE user_id = ?", Rules.LOCK_MINUTES, userId);
                throw new IllegalStateException("Wrong PIN " + attempts + " times. Your account is locked for "
                        + Rules.LOCK_MINUTES + " minutes.");
            }
            db.update("UPDATE `user` SET failed_pin_attempts = ? WHERE user_id = ?", attempts, userId);
            int triesLeft = Rules.MAX_WRONG_PIN_ATTEMPTS - attempts;
            throw new IllegalArgumentException("Wrong PIN. " + triesLeft + " tries left.");
        }

        db.update("UPDATE `user` SET failed_pin_attempts = 0, locked_until = NULL WHERE user_id = ?", userId);
        session.setAttribute("userId", userId);
        session.setAttribute("walletId", user.get("wallet_id"));
        return "redirect:/";
    }

    @PostMapping("/register")
    public String register(@RequestParam String phone, @RequestParam String firstName,
                           @RequestParam String lastName, @RequestParam String pin, HttpSession session) {
        if (pin.length() != Rules.PIN_LENGTH || !pin.matches("[0-9]+")) {
            throw new IllegalArgumentException("The PIN must be exactly " + Rules.PIN_LENGTH + " digits");
        }
        // The stored procedure creates the user AND their personal wallet together.
        db.update("CALL sp_register_user(?, ?, ?, ?, @new_user_id)", phone, firstName, lastName, pin);
        return login(phone, pin, session);
    }

    @GetMapping("/logout")
    public String logout(HttpSession session) {
        session.invalidate();
        return "redirect:/login";
    }

    @GetMapping("/")
    public String home(@SessionAttribute Long userId, @SessionAttribute Long walletId, Model model) {
        model.addAttribute("user", db.queryForMap("SELECT * FROM `user` WHERE user_id = ?", userId));
        model.addAttribute("balance", db.queryForObject(
                "SELECT balance FROM wallet WHERE wallet_id = ?", BigDecimal.class, walletId));
        model.addAttribute("categories", db.queryForList("SELECT * FROM category ORDER BY name"));
        model.addAttribute("cards", db.queryForList("SELECT * FROM payment_card WHERE user_id = ?", userId));
        model.addAttribute("history", db.queryForList(
                "SELECT * FROM v_wallet_activity WHERE wallet_id = ? ORDER BY created_at DESC LIMIT ?",
                walletId, Rules.HOME_HISTORY_ROWS));

        // "2 things are waiting for you": payment requests to pay + invitations to answer
        bank.expireOldRequests();
        model.addAttribute("waitingRequests", db.queryForObject(
                "SELECT COUNT(*) FROM payment_request WHERE payer_id = ? AND status = 'pending'",
                Integer.class, userId));
        model.addAttribute("waitingInvitations", db.queryForObject(
                "SELECT COUNT(*) FROM shared_wallet_invitation WHERE invited_user_id = ? AND status = 'pending'",
                Integer.class, userId));
        return "home";
    }

    // Add money from outside Lamma: cash (no card) or one of my saved cards.
    @PostMapping("/topup")
    public String topUp(@SessionAttribute Long userId, @SessionAttribute Long walletId,
                        @RequestParam BigDecimal amount, @RequestParam(required = false) Long cardId) {
        if (cardId != null) {
            Integer mine = db.queryForObject(
                    "SELECT COUNT(*) FROM payment_card WHERE card_id = ? AND user_id = ?", Integer.class, cardId, userId);
            if (mine == 0) {
                throw new IllegalStateException("This is not your card");
            }
        }
        bank.topUp(walletId, amount, cardId);
        return "redirect:/";
    }

    @PostMapping("/transfer")
    public String transfer(@SessionAttribute Long walletId, @RequestParam String phone,
                           @RequestParam BigDecimal amount, @RequestParam(required = false) Long categoryId) {
        Long receiverWallet = (Long) bank.findUserByPhone(phone).get("wallet_id");
        bank.transfer(walletId, receiverWallet, amount, "transfer", categoryId);
        return "redirect:/";
    }
}
