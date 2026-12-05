package lamma;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.bind.annotation.SessionAttribute;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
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

    // ?code=QR123ABC (open request, from its QR code or typed in "Pay a QR code") or ?review=42 (a request to me,
    // from its QR code): shows that one request to check before paying. Nothing is paid until the user presses Pay.
    @GetMapping("/requests")
    public String page(@SessionAttribute Long userId, @RequestParam(required = false) String code,
                       @RequestParam(required = false) Long review, Model model) {
        bank.expireOldRequests();
        if (code != null || review != null) {
            List<Map<String, Object>> found = db.queryForList(
                    "SELECT p.*, CONCAT(u.first_name, ' ', u.last_name) AS requester " +
                    "FROM payment_request p JOIN `user` u ON u.user_id = p.requester_id " +
                    "WHERE " + (code != null ? "p.qr_token = ? AND p.payer_id IS NULL OR p.qr_token = ? AND p.payer_id = ?"
                                             : "p.request_id = ? AND (p.payer_id = ? OR p.requester_id = ?)"),
                    code != null ? new Object[]{code.trim().toUpperCase(), code.trim().toUpperCase(), userId}
                                 : new Object[]{review, userId, userId});
            if (found.isEmpty()) {   // shown inside the "Pay a QR code" dialog, which opens again
                model.addAttribute("qrError", code != null ? "No request with code " + code : "This request is not for you");
            } else {
                model.addAttribute("review", found.get(0));
            }
        }
        // requests other people sent to me. Dates: created_at = asked, expires_at = pay by,
        // paid_at = when the payment's transaction happened (only for a paid request)
        model.addAttribute("incoming", db.queryForList(
                "SELECT p.*, CONCAT(u.first_name, ' ', u.last_name) AS requester, " +
                "COALESCE(t.completed_at, t.created_at) AS paid_at " +
                "FROM payment_request p JOIN `user` u ON u.user_id = p.requester_id " +
                "LEFT JOIN `transaction` t ON t.transaction_id = p.transaction_id " +
                "WHERE p.payer_id = ? ORDER BY p.created_at DESC", userId));
        // requests I created
        model.addAttribute("outgoing", db.queryForList(
                "SELECT p.*, CONCAT(u.first_name, ' ', u.last_name) AS payer, " +
                "COALESCE(t.completed_at, t.created_at) AS paid_at " +
                "FROM payment_request p LEFT JOIN `user` u ON u.user_id = p.payer_id " +
                "LEFT JOIN `transaction` t ON t.transaction_id = p.transaction_id " +
                "WHERE p.requester_id = ? ORDER BY p.created_at DESC", userId));
        return "requests";
    }

    // payBy (optional): the last day to pay. Stored in payment_request.expires_at (end of that day);
    // Bank.expireOldRequests then marks an unpaid request 'expired'. Without it, a QR code expires after 24 hours
    // and a request to a person does not expire.
    @PostMapping("/requests")
    public String create(@SessionAttribute Long userId, @SessionAttribute Long walletId,
                         @RequestParam(required = false) String phone, @RequestParam BigDecimal amount,
                         @RequestParam(required = false) String description,
                         @RequestParam(required = false) LocalDate payBy, RedirectAttributes redirect) {
        if (payBy != null && payBy.isBefore(LocalDate.now())) {
            throw new IllegalArgumentException("The pay-by date cannot be in the past");
        }
        LocalDateTime expiresAt = payBy == null ? null : payBy.atTime(23, 59, 59);
        if (phone == null || phone.isBlank()) {
            // Open request: no payer yet. Anyone with the QR code can pay it until it expires.
            String code = Bank.randomCode(Rules.QR_CODE_LENGTH);
            if (expiresAt == null) {
                expiresAt = LocalDateTime.now().plusHours(Rules.QR_REQUEST_VALID_HOURS);
            }
            db.update("INSERT INTO payment_request (requester_id, destination_wallet_id, amount, description, " +
                      "qr_type, qr_token, expires_at) VALUES (?, ?, ?, ?, 'dynamic', ?, ?)",
                    userId, walletId, amount, description, code, expiresAt);
            redirect.addFlashAttribute("success", "QR code " + code + " created");
        } else {
            Map<String, Object> payer = bank.findUserByPhone(phone);
            if (payer.get("user_id").equals(userId)) {
                throw new IllegalArgumentException("You cannot request money from yourself");
            }
            db.update("INSERT INTO payment_request (requester_id, payer_id, destination_wallet_id, amount, " +
                      "description, expires_at) VALUES (?, ?, ?, ?, ?, ?)",
                    userId, payer.get("user_id"), walletId, amount, description, expiresAt);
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

    // The person who asked takes the request back (also an expense share): payment_request.status 'cancelled'.
    @PostMapping("/requests/{id}/cancel")
    public String cancel(@SessionAttribute Long userId, @PathVariable Long id, RedirectAttributes redirect) {
        int changed = db.update("UPDATE payment_request SET status = 'cancelled', responded_at = NOW() " +
                  "WHERE request_id = ? AND requester_id = ? AND status = 'pending'", id, userId);
        if (changed > 0) {
            redirect.addFlashAttribute("info", "Request cancelled");
        }
        return "redirect:/requests";
    }

    // The picture of a QR code for a link of this app (ZXing; app.js asks for it when a QR button is pressed).
    // Nothing is stored: the link inside only opens a page (a request, a bill, the wallets page) to check first.
    @GetMapping(value = "/qr", produces = "image/png")
    @ResponseBody
    public byte[] qrImage(@RequestParam String text) throws Exception {
        if (text.length() > 300) {
            throw new IllegalArgumentException("Too long for a QR code");
        }
        BitMatrix matrix = new QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 240, 240);
        BufferedImage image = new BufferedImage(matrix.getWidth(), matrix.getHeight(), BufferedImage.TYPE_INT_RGB);
        for (int x = 0; x < matrix.getWidth(); x++) {
            for (int y = 0; y < matrix.getHeight(); y++) {
                image.setRGB(x, y, matrix.get(x, y) ? 0x000000 : 0xFFFFFF);
            }
        }
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        ImageIO.write(image, "png", png);
        return png.toByteArray();
    }
}
