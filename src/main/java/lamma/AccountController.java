package lamma;

import jakarta.servlet.http.HttpSession;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.SessionAttribute;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.math.BigDecimal;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

// Sign in, create account, the Home page (balance, send money, add money, history)
// and the Settings page (profile, phone number, PIN).
@Controller
public class AccountController {

    // The same message for an unknown phone number, a wrong PIN and a locked account,
    // so nobody can use the sign-in page to find out which phone numbers have an account.
    private static final String WRONG_SIGN_IN = "Invalid phone number or PIN. After "
            + Rules.MAX_WRONG_PIN_ATTEMPTS + " wrong PINs, sign-in is blocked for " + Rules.LOCK_MINUTES + " minutes.";
    private static final String WRONG_CURRENT_PIN = "Your current PIN is not correct. After "
            + Rules.MAX_WRONG_PIN_ATTEMPTS + " wrong PINs, your account is locked for " + Rules.LOCK_MINUTES + " minutes.";

    private final JdbcTemplate db;
    private final Bank bank;

    public AccountController(JdbcTemplate db, Bank bank) {
        this.db = db;
        this.bank = bank;
    }

    // ---------------------------------------------------------------- validation helpers

    // A new PIN: exactly Rules.PIN_LENGTH digits, typed the same way twice.
    private void checkNewPin(String pin, String pinConfirm) {
        if (pin.length() != Rules.PIN_LENGTH || !pin.matches("[0-9]+")) {
            throw new IllegalArgumentException("The PIN must be exactly " + Rules.PIN_LENGTH + " digits");
        }
        if (!pin.equals(pinConfirm)) {
            throw new IllegalArgumentException("The two PINs are not the same");
        }
    }

    // Checks a PIN and counts the wrong ones. Sign in AND the Settings forms use it, so Settings
    // cannot be used to guess a PIN either: both share failed_pin_attempts and locked_until.
    // Returns false for a wrong PIN, and always while the account is locked.
    private boolean pinAccepted(Long userId, String pin) {
        Integer locked = db.queryForObject(
                "SELECT COUNT(*) FROM `user` WHERE user_id = ? AND locked_until > NOW()", Integer.class, userId);
        if (locked > 0) {
            return false;
        }
        // MySQL hashes the PIN the same way sp_register_user did, and compares the hashes.
        Integer correct = db.queryForObject(
                "SELECT COUNT(*) FROM `user` WHERE user_id = ? AND pin_hash = SHA2(CONCAT(phone, ?), 256)",
                Integer.class, userId, pin);
        if (correct > 0) {
            db.update("UPDATE `user` SET failed_pin_attempts = 0, locked_until = NULL WHERE user_id = ?", userId);
            return true;
        }
        // one more wrong PIN; at Rules.MAX_WRONG_PIN_ATTEMPTS lock the account and start counting again from 0
        db.update("UPDATE `user` SET failed_pin_attempts = failed_pin_attempts + 1 WHERE user_id = ?", userId);
        db.update("UPDATE `user` SET failed_pin_attempts = 0, locked_until = NOW() + INTERVAL ? MINUTE " +
                  "WHERE user_id = ? AND failed_pin_attempts >= ?", Rules.LOCK_MINUTES, userId, Rules.MAX_WRONG_PIN_ATTEMPTS);
        return false;
    }

    // ---------------------------------------------------------------- sign in / create account

    // One page, two views: /login shows Sign in, /login?view=register shows Create account.
    @GetMapping("/login")
    public String loginPage(@RequestParam(defaultValue = "signin") String view, Model model) {
        model.addAttribute("view", view);
        return "login";
    }

    // Sign in with phone number + PIN.
    // After Rules.MAX_WRONG_PIN_ATTEMPTS wrong PINs in a row the account is locked for Rules.LOCK_MINUTES.
    // No format check here: older accounts (e.g. the demo users 0790000001) must still be able to sign in.
    @PostMapping("/login")
    public String login(@RequestParam String phone, @RequestParam String pin, HttpSession session) {
        Map<String, Object> user;
        try {
            user = bank.findUserByPhone(phone);   // removes spaces and dashes first
        } catch (IllegalArgumentException noSuchUser) {
            throw new IllegalArgumentException(WRONG_SIGN_IN);
        }
        Long userId = (Long) user.get("user_id");
        if (!pinAccepted(userId, pin)) {
            throw new IllegalArgumentException(WRONG_SIGN_IN);
        }

        session.setAttribute("userId", userId);
        session.setAttribute("walletId", user.get("wallet_id"));
        // the forms this session already sent (see WebConfig: no double submit)
        session.setAttribute("usedFormTokens", ConcurrentHashMap.newKeySet());
        Object afterLogin = session.getAttribute("afterLogin");   // set by WebConfig for a QR link
        session.removeAttribute("afterLogin");
        return "redirect:" + (afterLogin != null ? afterLogin : "/");
    }

    // Create a personal or a business account.
    //   personal: user + personal wallet                      (sp_register_user)
    //   business: the same, plus a business that the user OWNS with its own business wallet,
    //             all in one transaction (Bank.registerBusinessAccount). The business fields are the BUSINESS attributes.
    @PostMapping("/register")
    public String register(@RequestParam String accountType, @RequestParam String phone,
                           @RequestParam String firstName, @RequestParam String lastName,
                           @RequestParam String pin, @RequestParam String pinConfirm,
                           @RequestParam(required = false) String businessName,
                           @RequestParam(required = false) String legalName,
                           @RequestParam(required = false) String industry,
                           HttpSession session) {
        phone = Bank.cleanPhone(phone);
        Bank.checkNewPhone(phone);
        checkNewPin(pin, pinConfirm);

        boolean business = accountType.equals("business");
        if (!business && !accountType.equals("personal")) {
            throw new IllegalArgumentException("Choose a personal or a business account");
        }
        // Clear messages for the business fields (lengths match the business table).
        if (business) {
            if (businessName == null || businessName.isBlank() || legalName == null || legalName.isBlank()) {
                throw new IllegalArgumentException("A business account needs a business name and a legal name");
            }
            if (businessName.length() > 100 || legalName.length() > 150
                    || (industry != null && industry.length() > 50)) {
                throw new IllegalArgumentException("A business detail is too long");
            }
        }

        Integer taken = db.queryForObject("SELECT COUNT(*) FROM `user` WHERE phone = ?", Integer.class, phone);
        if (taken > 0) {
            throw new IllegalArgumentException("This phone number already has an account. Sign in instead.");
        }

        if (business) {
            String industryOrNull = (industry == null || industry.isBlank()) ? null : industry.trim();
            bank.registerBusinessAccount(phone, firstName.trim(), lastName.trim(), pin,
                    businessName.trim(), legalName.trim(), industryOrNull);
        } else {
            // The stored procedure creates the user AND their personal wallet together.
            db.update("CALL sp_register_user(?, ?, ?, ?, @new_user_id)", phone, firstName.trim(), lastName.trim(), pin);
        }
        return login(phone, pin, session);
    }

    @GetMapping("/logout")
    public String logout(HttpSession session) {
        session.invalidate();
        return "redirect:/login";
    }

    // ---------------------------------------------------------------- Home

    @GetMapping("/")
    public String home(@SessionAttribute Long userId, @SessionAttribute Long walletId, Model model) {
        model.addAttribute("user", db.queryForMap(
                "SELECT first_name, last_name FROM `user` WHERE user_id = ?", userId));
        model.addAttribute("balance", db.queryForObject(
                "SELECT balance FROM wallet WHERE wallet_id = ?", BigDecimal.class, walletId));
        model.addAttribute("categories", db.queryForList("SELECT * FROM category ORDER BY name"));
        model.addAttribute("cards", db.queryForList("SELECT * FROM payment_card WHERE user_id = ?", userId));
        model.addAttribute("history", db.queryForList(
                "SELECT * FROM v_wallet_activity WHERE wallet_id = ? ORDER BY created_at DESC LIMIT ?",
                walletId, Rules.HOME_HISTORY_ROWS));
        // business accounts see their businesses on Home (empty list for personal accounts)
        model.addAttribute("businesses", bank.myBusinesses(userId));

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

    // Add money dialog: money from outside Lamma, cash (no card) or one of my saved cards.
    @PostMapping("/topup")
    public String topUp(@SessionAttribute Long userId, @SessionAttribute Long walletId,
                        @RequestParam BigDecimal amount, @RequestParam(required = false) Long cardId,
                        RedirectAttributes redirect) {
        if (cardId != null) {
            Integer mine = db.queryForObject(
                    "SELECT COUNT(*) FROM payment_card WHERE card_id = ? AND user_id = ?", Integer.class, cardId, userId);
            if (mine == 0) {
                throw new IllegalStateException("This is not your card");
            }
        }
        bank.topUp(walletId, amount, cardId);
        redirect.addFlashAttribute("success", "Added $" + amount.setScale(2) + " to your wallet");
        return "redirect:/";
    }

    // Send money dialog: from my personal wallet to someone else's, found by phone number.
    @PostMapping("/transfer")
    public String transfer(@SessionAttribute Long walletId, @RequestParam String phone,
                           @RequestParam BigDecimal amount, @RequestParam(required = false) Long categoryId,
                           RedirectAttributes redirect) {
        Map<String, Object> receiver = bank.findUserByPhone(phone);
        Long receiverWallet = (Long) receiver.get("wallet_id");
        if (receiverWallet.equals(walletId)) {
            throw new IllegalArgumentException("You cannot send money to yourself");
        }
        bank.transfer(walletId, receiverWallet, amount, "transfer", categoryId);
        redirect.addFlashAttribute("success", "Sent $" + amount.setScale(2) + " to "
                + receiver.get("first_name") + " " + receiver.get("last_name"));
        return "redirect:/";
    }

    // ---------------------------------------------------------------- Settings

    @GetMapping("/settings")
    public String settings(@SessionAttribute Long userId, Model model) {
        // never pin_hash: only the columns the page shows
        model.addAttribute("user", db.queryForMap(
                "SELECT first_name, last_name, phone FROM `user` WHERE user_id = ?", userId));
        model.addAttribute("cardCount", db.queryForObject(
                "SELECT COUNT(*) FROM payment_card WHERE user_id = ?", Integer.class, userId));
        model.addAttribute("businessAccount", bank.isBusinessAccount(userId));
        return "settings";
    }

    @PostMapping("/settings/profile")
    public String updateProfile(@SessionAttribute Long userId, @RequestParam String firstName,
                                @RequestParam String lastName, RedirectAttributes redirect) {
        db.update("UPDATE `user` SET first_name = ?, last_name = ? WHERE user_id = ?",
                firstName.trim(), lastName.trim(), userId);
        redirect.addFlashAttribute("success", "Your name was saved");
        return "redirect:/settings";
    }

    // The PIN hash is SHA2(phone + PIN), so a new phone number also needs a new hash:
    // that is why the current PIN is asked for.
    @PostMapping("/settings/phone")
    public String changePhone(@SessionAttribute Long userId, @RequestParam String newPhone,
                              @RequestParam String pin, RedirectAttributes redirect) {
        newPhone = Bank.cleanPhone(newPhone);
        Bank.checkNewPhone(newPhone);
        if (!pinAccepted(userId, pin)) {
            throw new IllegalArgumentException(WRONG_CURRENT_PIN);
        }
        Integer taken = db.queryForObject(
                "SELECT COUNT(*) FROM `user` WHERE phone = ? AND user_id <> ?", Integer.class, newPhone, userId);
        if (taken > 0) {
            throw new IllegalArgumentException("This phone number is already used by another account");
        }
        db.update("UPDATE `user` SET phone = ?, pin_hash = SHA2(CONCAT(?, ?), 256) WHERE user_id = ?",
                newPhone, newPhone, pin, userId);
        redirect.addFlashAttribute("success", "Your phone number was changed");
        return "redirect:/settings";
    }

    @PostMapping("/settings/pin")
    public String changePin(@SessionAttribute Long userId, @RequestParam String currentPin,
                            @RequestParam String pin, @RequestParam String pinConfirm, RedirectAttributes redirect) {
        if (!pinAccepted(userId, currentPin)) {
            throw new IllegalArgumentException(WRONG_CURRENT_PIN);
        }
        checkNewPin(pin, pinConfirm);
        db.update("UPDATE `user` SET pin_hash = SHA2(CONCAT(phone, ?), 256) WHERE user_id = ?", pin, userId);
        redirect.addFlashAttribute("success", "Your PIN was changed");
        return "redirect:/settings";
    }
}
