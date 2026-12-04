package lamma;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.SessionAttribute;

import java.time.YearMonth;

// Saved bank cards. They are only used to add money (top up) to the personal wallet.
// We never store the full card number: only the brand and the last 4 digits.
@Controller
public class CardController {

    private final JdbcTemplate db;

    public CardController(JdbcTemplate db) {
        this.db = db;
    }

    @GetMapping("/cards")
    public String page(@SessionAttribute Long userId, Model model) {
        model.addAttribute("cards", db.queryForList(
                "SELECT * FROM payment_card WHERE user_id = ? ORDER BY added_at", userId));
        return "cards";
    }

    // expiry comes from <input type="month"> and looks like "2028-05".
    @PostMapping("/cards")
    public String add(@SessionAttribute Long userId, @RequestParam String holderName,
                      @RequestParam String number, @RequestParam String expiry) {
        number = number.replace(" ", "");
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
                userId, holderName, brand, lastFour, expires.getMonthValue(), expires.getYear());
        return "redirect:/cards";
    }
}
