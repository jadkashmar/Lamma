package lamma;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.Set;

// Runs around every page (except sign in / create account):
//   before: if nobody is logged in, send them to the login page; refuse a money form that was already sent
//   after:  give every page the notifications for the bell in the menu (layout.html)
@Configuration
public class WebConfig implements WebMvcConfigurer {

    private final Bank bank;

    public WebConfig(Bank bank) {
        this.bank = bank;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new HandlerInterceptor() {
            @Override
            public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
                HttpSession session = request.getSession();
                if (session.getAttribute("userId") == null) {
                    // a QR link (e.g. /requests?code=...) opened before signing in: show that page after signing in
                    if (request.getMethod().equals("GET") && request.getQueryString() != null) {
                        session.setAttribute("afterLogin", request.getRequestURI() + "?" + request.getQueryString());
                    }
                    response.sendRedirect("/login");
                    return false;
                }
                // No double submit, on the server. Money forms carry a random formToken
                // (layout.html, fragment form-token), new every time the page is shown. The session remembers
                // the tokens it has seen: the same form sent twice (double click, browser resend, Back + submit)
                // is refused. Sending money again from a freshly shown form is fine: it has a new token.
                String token = request.getParameter("formToken");
                if (token != null) {
                    @SuppressWarnings("unchecked")
                    Set<String> used = (Set<String>) session.getAttribute("usedFormTokens");
                    if (!used.add(token)) {   // add() returns false if the token was already there
                        throw new IllegalStateException(
                                "This form was already sent. Check your activity before trying again.");
                    }
                }
                return true; // logged in, continue to the page
            }

            @Override
            public void postHandle(HttpServletRequest request, HttpServletResponse response, Object handler,
                                   ModelAndView page) {
                // only for pages that are shown (not for "redirect:...")
                if (page != null && page.getViewName() != null && !page.getViewName().startsWith("redirect:")) {
                    HttpSession session = request.getSession();
                    page.addObject("notifications", bank.notifications(
                            (Long) session.getAttribute("userId"), (Long) session.getAttribute("walletId")));
                    page.addObject("myUserId", session.getAttribute("userId"));
                    // the menu shows "My businesses" only to someone who owns a business
                    page.addObject("ownsBusiness", bank.isBusinessAccount((Long) session.getAttribute("userId")));
                }
            }
        }).excludePathPatterns("/login", "/register", "/style.css", "/app.js", "/error");
    }
}
