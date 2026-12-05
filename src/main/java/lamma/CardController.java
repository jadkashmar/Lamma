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

import java.time.YearMonth;

// Saved bank cards. They are only used to add money (top up) to the personal wallet.
// We never store the full card number: only the brand and the last 4 digits.
@Controller
public class CardController {

    private final JdbcTemplate db;

    public CardController(JdbcTemplate db) {
        this.db = db;
    }

    // times_used: how many top-ups this card paid for (transaction.card_id, FUNDED_BY)
    @GetMapping("/cards")
    public String page(@SessionAttribute Long userId, Model model) {
        model.addAttribute("cards", db.queryForList(
                "SELECT c.*, (SELECT COUNT(*) FROM `transaction` t WHERE t.card_id = c.card_id) AS times_used " +
                "FROM payment_card c WHERE c.user_id = ? ORDER BY c.added_at", userId));
        return "cards";
    }

    // The Add card dialog. expiry comes from <input type="month"> and looks like "2028-05".
    // If it fails, ErrorHandler sends the message back as "cardError" and the dialog opens again.
    @PostMapping("/cards")
    public String add(@SessionAttribute Long userId, @RequestParam String holderName,
                      @RequestParam String number, @RequestParam String expiry, RedirectAttributes redirect) {
        number = number.replaceAll("[ -]", "");
        boolean rightLength = number.length() >= Rules.CARD_NUMBER_MIN_DIGITS
                           && number.length() <= Rules.CARD_NUMBER_MAX_DIGITS;
        if (!rightLength || !number.matches("[0-9]+") || !Bank.luhnValid(number)) {
            throw new IllegalArgumentException("This card number is not valid");
        }
        YearMonth expires = YearMonth.parse(expiry);
        if (expires.isBefore(YearMonth.now())) {
            throw new IllegalArgumentException("This card has expired");
        }

        String brand = "other";
        if (number.startsWith("4")) {
            brand = "visa";
        } else if (number.startsWith("5")) {
            brand = "mastercard";
        }
        String lastFour = number.substring(number.length() - 4);

        db.update("INSERT INTO payment_card (user_id, holder_name, brand, last_four, expiry_month, expiry_year) " +
                  "VALUES (?, ?, ?, ?, ?, ?)",
                userId, holderName.trim(), brand, lastFour, expires.getMonthValue(), expires.getYear());
        redirect.addFlashAttribute("success", "Card ending in " + lastFour + " saved");
        return "redirect:/cards";
    }

    // Remove one of MY cards. transaction.card_id references payment_card (no ON DELETE rule), so a card
    // that paid for a top-up cannot be deleted without breaking that history: such a card is kept.
    @PostMapping("/cards/{id}/remove")
    public String remove(@SessionAttribute Long userId, @PathVariable Long id, RedirectAttributes redirect) {
        Integer mine = db.queryForObject(
                "SELECT COUNT(*) FROM payment_card WHERE card_id = ? AND user_id = ?", Integer.class, id, userId);
        if (mine == 0) {
            throw new IllegalStateException("This is not your card");
        }
        Integer used = db.queryForObject("SELECT COUNT(*) FROM `transaction` WHERE card_id = ?", Integer.class, id);
        if (used > 0) {
            throw new IllegalStateException("This card was used to add money, so it stays saved to keep your history complete");
        }
        db.update("DELETE FROM payment_card WHERE card_id = ? AND user_id = ?", id, userId);
        redirect.addFlashAttribute("success", "Card removed");
        return "redirect:/cards";
    }
}
