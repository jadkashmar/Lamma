// =====================================================================
//  Lamma: the little JavaScript the pages need (loaded in <head> by layout.html).
//  1. Appearance and accessibility preferences (Settings page)
//  2. Dialogs (Send money, Add money, Open bill, Add card, Notifications)
//  3. Forms: matching PINs, business fields, confirm before removing, no double submit
//  4. Toasts: short messages after an action worked
//  5. Notifications: which ones are read (the bell in the menu)
//  The server never needs any of this: every form also works as a normal HTML form.
// =====================================================================

// ---------- 1. Preferences ----------
// Saved in this browser only (localStorage), not in the database.
// Each one becomes an attribute on <html>, e.g. <html data-theme="dark" data-text-size="large">,
// and style.css changes the look based on those attributes.
const PREFERENCE_DEFAULTS = { theme: 'system', textSize: 'default', contrast: 'default', motion: 'default' };

function applyPreferences() {
    for (const name in PREFERENCE_DEFAULTS) {
        document.documentElement.dataset[name] = localStorage.getItem('lamma-' + name) || PREFERENCE_DEFAULTS[name];
    }
}

// Runs immediately, before the page is drawn, so the saved theme never flashes.
applyPreferences();

document.addEventListener('DOMContentLoaded', () => {

    // Settings page: <input data-preference="theme" value="dark"> etc.
    document.querySelectorAll('[data-preference]').forEach(input => {
        const name = input.dataset.preference;
        input.checked = document.documentElement.dataset[name] === input.value;
        input.addEventListener('change', () => {
            // an unticked checkbox goes back to the default
            const value = (input.type === 'checkbox' && !input.checked) ? PREFERENCE_DEFAULTS[name] : input.value;
            localStorage.setItem('lamma-' + name, value);
            applyPreferences();
        });
    });

    // ---------- 2. Dialogs ----------
    // <button data-open="send-dialog"> opens <dialog id="send-dialog">; <button data-close> closes it.
    // showModal() gives keyboard focus to the dialog, keeps Tab inside it, and Escape closes it.
    document.addEventListener('click', event => {
        const opener = event.target.closest('[data-open]');
        if (opener) {
            document.getElementById(opener.dataset.open).showModal();
        }
        const closer = event.target.closest('[data-close]');
        if (closer) {
            closer.closest('dialog').close();
        }
    });

    // The server sent us back with an error for a form inside a dialog (e.g. sendError):
    // open that dialog again and move focus to the message, so it is seen and read out.
    let dialogReopened = false;
    document.querySelectorAll('dialog').forEach(dialog => {
        const error = dialog.querySelector('.error');
        if (error) {
            dialog.showModal();
            error.focus();
            dialogReopened = true;
        }
    });
    // Otherwise, move focus to the page's error message (if there is one).
    const message = document.querySelector('main > .error');
    if (message && !dialogReopened) {
        message.focus();
    }

    // ---------- 3. Forms ----------
    // <input name="pinConfirm" data-same-as="pin">: the browser refuses to submit until both PINs match.
    document.querySelectorAll('[data-same-as]').forEach(confirm => {
        const original = confirm.form.elements[confirm.dataset.sameAs];
        const check = () => confirm.setCustomValidity(
            confirm.value === original.value ? '' : 'The two PINs are not the same');
        original.addEventListener('input', check);
        confirm.addEventListener('input', check);
    });

    // Create account: show the business fields (and "Owner details") only for Personal + Business.
    // A disabled fieldset is not required and is not sent with the form.
    const registerForm = document.getElementById('register-form');
    if (registerForm) {
        const businessFields = registerForm.querySelector('.business-fields');
        const showBusinessFields = () => {
            const business = registerForm.elements.accountType.value === 'business';
            businessFields.hidden = !business;
            businessFields.disabled = !business;
            registerForm.querySelector('.owner-heading').hidden = !business;
        };
        registerForm.addEventListener('change', showBusinessFields);
        showBusinessFields();
    }

    // <form data-confirm="Remove this card?">: ask before sending.
    // No double submit: after a form is sent, its submit button is disabled
    // (e.g. clicking "Send money" twice does not send the money twice). The server checks it too (WebConfig).
    document.addEventListener('submit', event => {
        const form = event.target;
        if (form.dataset.confirm && !confirm(form.dataset.confirm)) {
            event.preventDefault();
            return;
        }
        const button = form.querySelector('button:not([type="button"])');
        if (button) {
            setTimeout(() => button.disabled = true); // after the browser has started sending the form
        }
    });

    // ---------- 4. Toasts ----------
    // The server's message is in <template data-toast="success">Card saved</template> (layout.html).
    document.querySelectorAll('template[data-toast]').forEach(message => {
        showToast(message.dataset.toast, message.content.textContent);
    });

    // ---------- 5. Notifications ----------
    setUpNotifications();
});

// Shows a toast in the corner: type is success, info, warning or error.
// Success and info disappear after 5 seconds, but not while the mouse is on them or they have keyboard focus.
// Warnings and errors stay until closed, so there is time to read them.
function showToast(type, text) {
    const toast = document.getElementById('toast-template').content.firstElementChild.cloneNode(true);
    toast.classList.add(type);
    toast.querySelectorAll('.toast-icon:not([data-type="' + type + '"])').forEach(icon => icon.remove());
    toast.querySelector('.toast-text').textContent = text;
    if (type === 'warning' || type === 'error') {
        toast.setAttribute('role', 'alert');
    }
    toast.querySelector('button').addEventListener('click', () => toast.remove());
    // adding it to the aria-live region makes screen readers read it out
    document.querySelector('.toasts').append(toast);

    if (type === 'success' || type === 'info') {
        let timeLeft = 5000, startedAt, timer = null;
        const start = () => {
            if (!timer && !toast.matches(':hover') && !toast.contains(document.activeElement)) {
                startedAt = Date.now();
                timer = setTimeout(() => toast.remove(), timeLeft);
            }
        };
        const pause = () => {
            if (timer) {
                clearTimeout(timer);
                timer = null;
                timeLeft -= Date.now() - startedAt;
            }
        };
        toast.addEventListener('mouseenter', pause);
        toast.addEventListener('focusin', pause);
        toast.addEventListener('mouseleave', start);
        toast.addEventListener('focusout', () => setTimeout(start)); // after focus has moved on
        start();
    }
}

// The list comes from the database (Bank.notifications). Only the ids of the read ones are kept, in this
// browser, under a key with the user's id: "lamma-read-12" = ["tx-15", "request-7"].
// So two people using the same computer each have their own read list. Nothing is sent to the server.
function setUpNotifications() {
    const dialog = document.getElementById('notifications-dialog');
    if (!dialog) {
        return; // the sign-in page has no menu
    }
    const key = 'lamma-read-' + dialog.dataset.userId;
    const items = [...dialog.querySelectorAll('[data-notification-id]')];
    // forget ids that are no longer in the list, so the saved list stays small
    const read = JSON.parse(localStorage.getItem(key) || '[]')
        .filter(id => items.some(item => item.dataset.notificationId === id));

    const show = () => {
        localStorage.setItem(key, JSON.stringify(read));
        let unread = 0;
        items.forEach(item => {
            const isRead = read.includes(item.dataset.notificationId);
            item.classList.toggle('unread', !isRead);
            item.querySelector('.mark-read').hidden = isRead;
            if (!isRead) {
                unread++;
            }
        });
        const count = document.querySelector('.bell-count');
        count.textContent = unread;
        count.hidden = unread === 0;
        document.querySelector('.bell').setAttribute('aria-label',
            unread === 0 ? 'Notifications' : 'Notifications, ' + unread + ' unread');
    };
    const markRead = item => {
        if (!read.includes(item.dataset.notificationId)) {
            read.push(item.dataset.notificationId);
        }
    };

    items.forEach(item => {
        // opening a notification marks it read, then the link goes to its page (it changes nothing else)
        item.querySelector('a').addEventListener('click', () => { markRead(item); show(); });
        item.querySelector('.mark-read').addEventListener('click', () => {
            markRead(item);
            show();
            dialog.querySelector('[data-close]').focus(); // the button just disappeared: keep focus in the dialog
        });
    });
    const markAll = dialog.querySelector('.mark-all');
    if (markAll) {
        markAll.addEventListener('click', () => { items.forEach(markRead); show(); });
    }
    show();
}

// Coming back with the browser's Back button can show the page from memory, with disabled buttons.
window.addEventListener('pageshow', () => {
    document.querySelectorAll('form button[disabled]').forEach(button => button.disabled = false);
});
