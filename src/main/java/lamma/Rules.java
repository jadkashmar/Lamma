package lamma;

import java.util.List;

// All adjustable business rules in one place.
// Change a value here, restart the app, and the rule changes everywhere it is used.
public class Rules {

    // ---------------------------------------------------------------- sign in (AccountController)
    public static final int PIN_LENGTH = 6;              // login.html also checks it: pattern="[0-9]{6}"
    public static final int MAX_WRONG_PIN_ATTEMPTS = 5;  // wrong PINs in a row before the account locks
    public static final int LOCK_MINUTES = 5;            // how long a locked account stays locked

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
}
