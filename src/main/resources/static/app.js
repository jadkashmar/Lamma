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
            if (opener.dataset.qrLink) {   // a "QR code" button: fill the QR dialog (layout.html, qr-show) first
                const link = location.origin + opener.dataset.qrLink;
                const dialog = document.getElementById('qr-show');
                dialog.querySelector('img').src = '/qr?text=' + encodeURIComponent(link);
                dialog.querySelector('[data-qr-code]').textContent = opener.dataset.qrCode;
                dialog.querySelector('[data-qr-link]').textContent = link;
                dialog.querySelector('[data-qr-link]').href = link;
            }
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

    // <fieldset data-show-if="purpose=gift">: shown only while the form's "purpose" choice is "gift"
    // (Create account: business fields for Personal + Business; New shared wallet: gift fields for Gift).
    // A hidden fieldset is also disabled: its fields are then not required and not sent with the form.
    document.querySelectorAll('[data-show-if]').forEach(part => {
        const [name, value] = part.dataset.showIf.split('=');
        const form = part.closest('form');
        const update = () => {
            const show = form.elements[name].value === value;
            part.hidden = !show;
            if ('disabled' in part) {
                part.disabled = !show;
            }
        };
        form.addEventListener('change', update);
        update();
    });

    // <form data-bill-items> (Issue bill, business.html): item rows with Add item / remove and a live total.
    // The server is unchanged: on submit the rows are written into the hidden "items" field as
    // "name, quantity, price" lines, exactly what the old textarea sent (Bank.createBill checks and totals it again).
    document.querySelectorAll('form[data-bill-items]').forEach(form => {
        const rows = form.querySelector('.bill-rows');
        const emptyRow = rows.firstElementChild.cloneNode(true);
        // Edit bill starts with the bill's items: a new row starts empty (quantity 1), not as a copy of the first item
        emptyRow.querySelectorAll('input').forEach(input =>
            input.setAttribute('value', input.dataset.field === 'quantity' ? '1' : ''));
        const field = (row, name) => row.querySelector(`[data-field="${name}"]`).value.trim();
        const updateTotal = () => {
            let cents = 0;
            rows.querySelectorAll('.bill-row').forEach(row => {
                cents += (parseInt(field(row, 'quantity')) || 0) * Math.round((parseFloat(field(row, 'price')) || 0) * 100);
            });
            form.querySelector('[data-bill-total]').textContent = '$' + (cents / 100).toFixed(2);
        };
        updateTotal();   // Edit bill: the total of the items already there
        form.addEventListener('input', updateTotal);
        form.addEventListener('click', event => {
            if (event.target.closest('[data-add-row]')) {
                const row = emptyRow.cloneNode(true);
                rows.append(row);
                row.querySelector('input').focus();
            }
            const remove = event.target.closest('[data-remove-row]');
            if (remove && rows.children.length > 1) {   // a bill keeps at least one item
                remove.closest('.bill-row').remove();
            }
            updateTotal();
        });
        form.addEventListener('submit', () => {
            form.elements.items.value = [...rows.querySelectorAll('.bill-row')]
                .map(row => [field(row, 'name'), field(row, 'quantity'), field(row, 'price')].join(', '))
                .join('\n');
        });
    });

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
