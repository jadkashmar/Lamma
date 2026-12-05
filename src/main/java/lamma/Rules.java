package lamma;

import java.util.List;

// All adjustable business rules in one place.
// Change a value here, restart the app, and the rule changes everywhere it is used.
public class Rules {

    // ---------------------------------------------------------------- sign in (AccountController)
    public static final int PIN_LENGTH = 6;              // login.html also checks it: pattern="[0-9]{6}"
    public static final int MAX_WRONG_PIN_ATTEMPTS = 5;  // wrong PINs in a row before the account locks
    public static final int LOCK_MINUTES = 5;            // how long a locked account stays locked
    // Phone numbers: Lebanese mobile numbers, 8 digits written XX XXX XXX, e.g. 71 234 567 or 03 123 456.
    // The first two digits are a mobile prefix (add a new prefix here if one is introduced).
    // Spaces and dashes are removed first (Bank.cleanPhone). The number is a String, so the leading 0 of 03 stays.
    // Only NEW numbers must match (create account, change phone). Older accounts with another format
    // (e.g. the demo users 0790000001) can still sign in and receive money.
    // login.html and settings.html check the same pattern for new numbers.
    public static final String PHONE_PATTERN = "(03|70|71|76|78|79|81)[0-9]{6}";

    // ---------------------------------------------------------------- shared wallet roles
    // Who may take money out of a shared wallet, pay its expenses, or pay a bill from it.
    public static final List<String> ROLES_THAT_CAN_SPEND = List.of("owner", "spender");
    // Who may invite people, change roles and remove members.
    public static final List<String> ROLES_THAT_CAN_MANAGE_MEMBERS = List.of("owner");
    // Roles the owner can give to someone (there is only one owner: the creator).
    public static final List<String> ROLES_THAT_CAN_BE_GIVEN = List.of("spender", "contributor");

    // ---------------------------------------------------------------- payment requests (RequestController)
    public static final int QR_REQUEST_VALID_HOURS = 24; // an open QR request expires after this

    // ---------------------------------------------------------------- cards (CardController)
    public static final int CARD_NUMBER_MIN_DIGITS = 13;
    public static final int CARD_NUMBER_MAX_DIGITS = 19;

    // ---------------------------------------------------------------- generated codes (Bank.randomCode)
    public static final int TRANSACTION_REFERENCE_LENGTH = 10; // "TX" + 10 characters
    public static final int QR_CODE_LENGTH = 8;
    public static final int BILL_CODE_LENGTH = 6;

    // ---------------------------------------------------------------- pages
    public static final int HOME_HISTORY_ROWS = 20;      // how many transactions Home shows
    public static final int NOTIFICATION_ROWS = 30;      // how many notifications the bell shows (newest first)
}
