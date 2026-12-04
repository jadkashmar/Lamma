package lamma;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

// When anything goes wrong (bad input, not enough money, a MySQL CHECK constraint or trigger),
// go back to the page the user came from and show the error message at the top of it.
@ControllerAdvice
public class ErrorHandler {

    @ExceptionHandler(Exception.class)
    public String handle(Exception e, HttpServletRequest request, RedirectAttributes redirect) {
        // The most useful message is in the deepest cause (e.g. the MySQL error text).
        Throwable cause = e;
        while (cause.getCause() != null) {
            cause = cause.getCause();
        }
        redirect.addFlashAttribute("error", cause.getMessage());

        String previousPage = request.getHeader("Referer");
        return "redirect:" + (previousPage != null ? previousPage : "/");
    }
}
