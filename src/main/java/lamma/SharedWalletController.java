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

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

// Shared wallets: create one, invite members, manage roles, move money in and out, expenses.
//
// Roles:  owner       -> everything (invite, change roles, remove members)
//         spender     -> can also take money out and pay expenses
//         contributor -> can put money in and add expenses
// Which role may do what is set in Rules.java (ROLES_THAT_CAN_SPEND, ROLES_THAT_CAN_MANAGE_MEMBERS).
@Controller
public class SharedWalletController {

    private final JdbcTemplate db;
    private final Bank bank;

    public SharedWalletController(JdbcTemplate db, Bank bank) {
        this.db = db;
        this.bank = bank;
    }

    // ---------------------------------------------------------------- list + create

    // The Wallets page: my personal wallet, my business wallets (business accounts),
    // my shared wallets (including gift wallets), and the invitations waiting for my answer.
    @GetMapping("/shared")
    public String list(@SessionAttribute Long userId, @SessionAttribute Long walletId, Model model) {
        model.addAttribute("personalBalance", db.queryForObject(
                "SELECT balance FROM wallet WHERE wallet_id = ?", BigDecimal.class, walletId));
        model.addAttribute("businesses", bank.myBusinesses(userId));
        // kind (see Bank.kindOf): general, gift or bill. Bill collections link to their bill (bill.shared_wallet_id).
        model.addAttribute("wallets", db.queryForList(
                "SELECT w.wallet_id, w.name, w.balance, w.status, s.purpose, s.target_amount, m.member_role, " +
                "       CASE s.purpose WHEN 'gift' THEN 'gift' WHEN 'bill_split' THEN 'bill' ELSE 'general' END AS kind, " +
                "       CONCAT(g.first_name, ' ', g.last_name) AS gift_for, b.bill_id, b.status AS bill_status, b.bill_code, " +
                "       bz.display_name AS bill_business " +   // a bill collection is titled by its business
                "FROM shared_wallet_member m " +
                "JOIN shared_wallet s ON s.shared_wallet_id = m.shared_wallet_id " +
                "JOIN wallet w ON w.wallet_id = s.shared_wallet_id " +
                "LEFT JOIN `user` g ON g.user_id = s.gift_recipient_id " +
                "LEFT JOIN bill b ON b.shared_wallet_id = s.shared_wallet_id " +
                "LEFT JOIN business bz ON bz.business_id = b.business_id " +
                "WHERE m.user_id = ? ORDER BY kind DESC, w.status, w.name", userId));
        model.addAttribute("invitations", db.queryForList(
                "SELECT i.*, COALESCE(CONCAT(bz.display_name, ' · bill ', b.bill_code), w.name) AS wallet_name, " +
                "       CONCAT(u.first_name, ' ', u.last_name) AS invited_by " +
                "FROM shared_wallet_invitation i " +
                "JOIN wallet w ON w.wallet_id = i.shared_wallet_id " +
                "LEFT JOIN bill b ON b.shared_wallet_id = i.shared_wallet_id " +
                "LEFT JOIN business bz ON bz.business_id = b.business_id " +
                "JOIN `user` u ON u.user_id = i.invited_by_id " +
                "WHERE i.invited_user_id = ? AND i.status = 'pending' ORDER BY i.created_at", userId));
        // Gift wallets made for me (shared_wallet.gift_recipient_id, INTENDED_FOR). I can see them, but I am
        // not a member, so I cannot open the wallet, move its money or see its members.
        model.addAttribute("gifts", db.queryForList(
                "SELECT w.name, w.balance, w.status, CONCAT(u.first_name, ' ', u.last_name) AS from_name " +
                "FROM shared_wallet s JOIN wallet w ON w.wallet_id = s.shared_wallet_id " +
                "JOIN shared_wallet_member m ON m.shared_wallet_id = s.shared_wallet_id AND m.member_role = 'owner' " +
                "JOIN `user` u ON u.user_id = m.user_id " +
                "WHERE s.gift_recipient_id = ? ORDER BY w.name", userId));
        return "shared-list";
    }

    // New shared wallet: only General or Gift can be chosen. Bill collections are made only from a bill
    // (Bank.startGroupCollection), so 'bill_split' (or any other value) sent to this endpoint is refused.
    @PostMapping("/shared")
    public String create(@SessionAttribute Long userId, @RequestParam String name, @RequestParam String purpose,
                         @RequestParam(required = false) String description,
                         @RequestParam(required = false) BigDecimal targetAmount,
                         @RequestParam(required = false) String giftPhone, RedirectAttributes redirect) {
        boolean gift = purpose.equals("gift");
        if (!gift && !purpose.equals("general")) {
            throw new IllegalArgumentException("A shared wallet is General or Gift");
        }
        boolean hasRecipient = giftPhone != null && !giftPhone.isBlank();
        if (gift != hasRecipient) {
            throw new IllegalArgumentException(gift ? "Enter the phone number of the person the gift is for"
                                                    : "Only Gift wallets can have a gift recipient");
        }
        Long giftRecipientId = null;
        if (gift) {
            giftRecipientId = (Long) bank.findUserByPhone(giftPhone).get("user_id");
            if (giftRecipientId.equals(userId)) {
                throw new IllegalArgumentException("A gift wallet is for someone else");
            }
        }
        // The stored procedure creates the wallet, the shared_wallet row and my membership (as owner) together.
        db.update("CALL sp_create_shared_wallet(?, ?, ?, ?, ?, ?, @new_wallet_id)",
                userId, name, purpose, description, gift ? targetAmount : null, giftRecipientId);
        redirect.addFlashAttribute("success", (gift ? "Gift wallet " : "Wallet ") + name + " created");
        return "redirect:/shared";
    }

    // ---------------------------------------------------------------- one wallet

    @GetMapping("/shared/{id}")
    public String view(@SessionAttribute Long userId, @PathVariable Long id, Model model) {
        model.addAttribute("myRole", bank.checkMember(userId, id));
        model.addAttribute("myId", userId);

        Map<String, Object> wallet = db.queryForMap(
                "SELECT w.*, s.*, CONCAT(g.first_name, ' ', g.last_name) AS gift_for, g.phone AS gift_phone, " +
                "       b.bill_id " +
                "FROM wallet w " +
                "JOIN shared_wallet s ON s.shared_wallet_id = w.wallet_id " +
                "LEFT JOIN `user` g ON g.user_id = s.gift_recipient_id " +
                "LEFT JOIN bill b ON b.shared_wallet_id = w.wallet_id " +
                "WHERE w.wallet_id = ?", id);
        // A bill collection is shown on its bill's page (items, shares, payments, settle): one page per bill.
        if (wallet.get("bill_id") != null) {
            return "redirect:/bills/" + wallet.get("bill_id");
        }
        model.addAttribute("wallet", wallet);
        model.addAttribute("kind", Bank.kindOf((String) wallet.get("purpose")));
        model.addAttribute("members", db.queryForList(
                "SELECT u.user_id, u.first_name, u.last_name, u.phone, m.member_role, m.joined_at " +
                "FROM shared_wallet_member m JOIN `user` u ON u.user_id = m.user_id " +
                "WHERE m.shared_wallet_id = ? ORDER BY m.joined_at", id));
        model.addAttribute("invited", db.queryForList(
                "SELECT i.*, CONCAT(u.first_name, ' ', u.last_name) AS name, u.phone " +
                "FROM shared_wallet_invitation i JOIN `user` u ON u.user_id = i.invited_user_id " +
                "WHERE i.shared_wallet_id = ? AND i.status = 'pending'", id));
        model.addAttribute("expenses", db.queryForList(
                "SELECT e.*, c.name AS category FROM expense e " +
                "LEFT JOIN category c ON c.category_id = e.category_id " +
                "WHERE e.shared_wallet_id = ? ORDER BY e.expense_date DESC", id));
        model.addAttribute("categories", db.queryForList(
                "SELECT * FROM category WHERE kind = 'expense' ORDER BY name"));
        model.addAttribute("history", db.queryForList(
                "SELECT * FROM v_wallet_activity WHERE wallet_id = ? ORDER BY created_at DESC", id));
        return "shared-wallet";
    }

    // ---------------------------------------------------------------- money in / out

    // Any member: move money from my personal wallet into a general or gift wallet.
    // (A bill collection only takes "Pay my share" on the bill page: the amount comes from my items.)
    @PostMapping("/shared/{id}/contribute")
    public String contribute(@SessionAttribute Long userId, @SessionAttribute Long walletId,
                             @PathVariable Long id, @RequestParam BigDecimal amount, RedirectAttributes redirect) {
        bank.checkMember(userId, id);
        bank.checkWalletKind(id, "general", "gift");
        bank.transfer(walletId, id, amount, "transfer", null);
        redirect.addFlashAttribute("success", "You put $" + amount.setScale(2) + " in this wallet");
        return "redirect:/shared/" + id;
    }

    // Owner or spender of a GENERAL wallet: take money out, to someone's wallet (phone) or to my own wallet.
    // Gift money only leaves through "Give the gift", bill money only through paying the bill.
    @PostMapping("/shared/{id}/send")
    public String sendOut(@SessionAttribute Long userId, @SessionAttribute Long walletId, @PathVariable Long id,
                          @RequestParam BigDecimal amount, @RequestParam(required = false) String phone,
                          RedirectAttributes redirect) {
        bank.checkRole(userId, id, Rules.ROLES_THAT_CAN_SPEND);
        bank.checkWalletKind(id, "general");
        Long toWallet = walletId;
        if (phone != null && !phone.isBlank()) {
            toWallet = (Long) bank.findUserByPhone(phone).get("wallet_id");
        }
        bank.transfer(id, toWallet, amount, "transfer", null);
        redirect.addFlashAttribute("success", "Sent $" + amount.setScale(2) + " from this wallet");
        return "redirect:/shared/" + id;
    }

    // Gift wallet, organiser (owner) only: send everything collected to the recipient and close the wallet.
    @PostMapping("/shared/{id}/give")
    public String giveGift(@SessionAttribute Long userId, @PathVariable Long id, RedirectAttributes redirect) {
        bank.checkRole(userId, id, Rules.ROLES_THAT_CAN_MANAGE_MEMBERS);
        bank.checkWalletKind(id, "gift");
        BigDecimal given = bank.completeGift(id);
        redirect.addFlashAttribute("success", "Gift of $" + given + " sent");
        return "redirect:/shared/" + id;
    }

    // ---------------------------------------------------------------- members and invitations

    // Owner: invite someone by phone. They become a member only after accepting.
    // In gift wallets and bill collections everyone invited is a contributor (no one may take money out).
    @PostMapping("/shared/{id}/invite")
    public String invite(@SessionAttribute Long userId, @PathVariable Long id, @RequestParam String phone,
                         @RequestParam(defaultValue = "contributor") String role, RedirectAttributes redirect) {
        bank.checkRole(userId, id, Rules.ROLES_THAT_CAN_MANAGE_MEMBERS);
        String kind = bank.checkWalletKind(id, "general", "gift", "bill");
        if (!Rules.ROLES_THAT_CAN_BE_GIVEN.contains(role) || (!kind.equals("general") && !role.equals("contributor"))) {
            throw new IllegalArgumentException("This role cannot be given in a " + kind + " wallet");
        }
        Long invitedId = (Long) bank.findUserByPhone(phone).get("user_id");
        // the gift recipient is never a member of their own gift wallet (it would spoil the surprise)
        Integer isRecipient = db.queryForObject(
                "SELECT COUNT(*) FROM shared_wallet WHERE shared_wallet_id = ? AND gift_recipient_id = ?",
                Integer.class, id, invitedId);
        if (isRecipient > 0) {
            throw new IllegalArgumentException("The gift recipient cannot be invited to their own gift");
        }

        Integer alreadyIn = db.queryForObject(
                "SELECT COUNT(*) FROM shared_wallet_member WHERE user_id = ? AND shared_wallet_id = ?",
                Integer.class, invitedId, id);
        Integer alreadyInvited = db.queryForObject(
                "SELECT COUNT(*) FROM shared_wallet_invitation " +
                "WHERE invited_user_id = ? AND shared_wallet_id = ? AND status = 'pending'",
                Integer.class, invitedId, id);
        if (alreadyIn > 0 || alreadyInvited > 0) {
            throw new IllegalStateException("This person is already a member or already invited");
        }

        db.update("INSERT INTO shared_wallet_invitation (shared_wallet_id, invited_user_id, invited_by_id, member_role) " +
                  "VALUES (?, ?, ?, ?)", id, invitedId, userId, role);
        redirect.addFlashAttribute("success", "Invitation sent");
        return "redirect:/shared/" + id; // (a bill collection redirects on to its bill page)
    }

    @PostMapping("/invitations/{id}/accept")
    public String accept(@SessionAttribute Long userId, @PathVariable Long id, RedirectAttributes redirect) {
        bank.acceptInvitation(userId, id);
        redirect.addFlashAttribute("success", "You joined the wallet");
        return "redirect:/shared";
    }

    @PostMapping("/invitations/{id}/decline")
    public String decline(@SessionAttribute Long userId, @PathVariable Long id, RedirectAttributes redirect) {
        int changed = db.update("UPDATE shared_wallet_invitation SET status = 'declined', responded_at = NOW() " +
                  "WHERE invitation_id = ? AND invited_user_id = ? AND status = 'pending'", id, userId);
        if (changed > 0) {
            redirect.addFlashAttribute("info", "Invitation declined");
        }
        return "redirect:/shared";
    }

    // Owner: change a member's role. The owner's own role never changes.
    @PostMapping("/shared/{id}/members/{memberId}/role")
    public String changeRole(@SessionAttribute Long userId, @PathVariable Long id,
                             @PathVariable Long memberId, @RequestParam String role) {
        bank.checkRole(userId, id, Rules.ROLES_THAT_CAN_MANAGE_MEMBERS);
        bank.checkWalletKind(id, "general"); // only general wallets have spenders
        if (!Rules.ROLES_THAT_CAN_BE_GIVEN.contains(role)) {
            throw new IllegalArgumentException("Role must be one of " + Rules.ROLES_THAT_CAN_BE_GIVEN);
        }
        db.update("UPDATE shared_wallet_member SET member_role = ? " +
                  "WHERE user_id = ? AND shared_wallet_id = ? AND member_role <> 'owner'", role, memberId, id);
        return "redirect:/shared/" + id;
    }

    // Owner: remove a member (not the owner).
    @PostMapping("/shared/{id}/members/{memberId}/remove")
    public String remove(@SessionAttribute Long userId, @PathVariable Long id, @PathVariable Long memberId) {
        bank.checkRole(userId, id, Rules.ROLES_THAT_CAN_MANAGE_MEMBERS);
        db.update("DELETE FROM shared_wallet_member " +
                  "WHERE user_id = ? AND shared_wallet_id = ? AND member_role <> 'owner'", memberId, id);
        return "redirect:/shared/" + id;
    }

    // Anyone but the owner can leave.
    @PostMapping("/shared/{id}/leave")
    public String leave(@SessionAttribute Long userId, @PathVariable Long id) {
        if (bank.checkMember(userId, id).equals("owner")) {
            throw new IllegalStateException("The owner cannot leave the wallet");
        }
        db.update("DELETE FROM shared_wallet_member WHERE user_id = ? AND shared_wallet_id = ?", userId, id);
        return "redirect:/shared";
    }

    // ---------------------------------------------------------------- expenses

    // Any member of a GENERAL wallet: add an expense. It is split equally; every other member gets a payment request.
    @PostMapping("/shared/{id}/expenses")
    public String addExpense(@SessionAttribute Long userId, @PathVariable Long id,
                             @RequestParam String title, @RequestParam BigDecimal amount,
                             @RequestParam(required = false) Long categoryId,
                             @RequestParam String billingPeriod, @RequestParam String expenseDate,
                             @RequestParam(required = false) List<Long> shareUser,
                             @RequestParam(required = false) List<BigDecimal> shareAmount) {
        bank.checkMember(userId, id);
        bank.checkWalletKind(id, "general");
        // custom split: member -> amount (only sent when "Custom amount for each member" is chosen)
        Map<Long, BigDecimal> shares = null;
        if (shareUser != null && shareAmount != null && shareUser.size() == shareAmount.size()) {
            shares = new java.util.LinkedHashMap<>();
            for (int i = 0; i < shareUser.size(); i++) {
                shares.put(shareUser.get(i), shareAmount.get(i));
            }
        }
        bank.addExpense(userId, id, title, amount, categoryId, billingPeriod, expenseDate, shares);
        return "redirect:/shared/" + id;
    }

    // Owner or spender of a GENERAL wallet: pay the expense out of the shared wallet.
    @PostMapping("/shared/{id}/expenses/{expenseId}/pay")
    public String payExpense(@SessionAttribute Long userId, @PathVariable Long id, @PathVariable Long expenseId) {
        bank.checkRole(userId, id, Rules.ROLES_THAT_CAN_SPEND);
        bank.checkWalletKind(id, "general");
        bank.payExpense(id, expenseId);
        return "redirect:/shared/" + id;
    }
}
