package lamma;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

// When anything goes wrong (bad input, not enough money, a MySQL CHECK constraint or trigger),
// go back to the page the user came from and show the error message on it.
@ControllerAdvice
public class ErrorHandler {

    @ExceptionHandler(Exception.class)
    public String handle(Exception e, HttpServletRequest request, RedirectAttributes redirect) {
        // The most useful message is in the deepest cause (e.g. the MySQL error text).
        Throwable cause = e;
        while (cause.getCause() != null) {
            cause = cause.getCause();
        }

        // Most errors are shown at the top of the page ("error").
        // Errors from a form inside a dialog get their own name, so the page can show the
        // message inside that dialog and open it again (see app.js).
        String errorName = switch (request.getRequestURI()) {
            case "/register" -> "registerError";   // login.html, Create account view
            case "/bill"     -> "billError";       // layout.html, Open bill dialog
            case "/transfer" -> "sendError";       // home.html, Send money dialog
            case "/topup"    -> "addError";        // home.html, Add money dialog
            case "/cards"    -> "cardError";       // cards.html, Add card dialog
            case "/shared"   -> "walletError";     // shared-list.html, New shared wallet dialog
            case "/requests" -> "requestError";    // requests.html, Request money dialog
            case "/business" -> request.getMethod().equals("POST")
                                ? "businessError"  // layout.html, Register a business dialog
                                : "error";         // GET /business by a non-owner: message at the top of the page
            default          -> "error";
        };
        redirect.addFlashAttribute(errorName, cause.getMessage());

        String previousPage = request.getHeader("Referer");
        return "redirect:" + (previousPage != null ? previousPage : "/");
    }
}
