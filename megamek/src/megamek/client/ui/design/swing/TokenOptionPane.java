/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.design.swing;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.FontMetrics;
import java.awt.Frame;
import java.awt.KeyboardFocusManager;
import java.awt.Window;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import javax.swing.AbstractAction;
import javax.swing.Action;
import javax.swing.BoxLayout;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import javax.swing.plaf.basic.BasicHTML;

import megamek.client.ui.design.swing.TokenButtons.Size;
import megamek.client.ui.design.swing.TokenDialogPane.Status;
import megamek.client.ui.design.swing.TokenDialogPane.Width;
import megamek.client.ui.util.UIUtil;

/**
 * {@link JOptionPane}'s message, confirm, input and option dialogs for code that also supports the classic themes.
 * With a MegaMek look and feel they are design system dialogs ({@link TokenDialogs}): a card over the window the user
 * is working in, so they can never hide behind it, or a window of their own when no window of the program has the
 * focus. Other look and feels get {@code JOptionPane}'s own. The methods take and give {@code JOptionPane}'s
 * constants, so a call changes by its class name only.
 * <p>
 * Like {@code JOptionPane} they block until the dialog closes. Called off the event dispatch thread, a design system
 * dialog shows on it while the caller waits.
 */
public final class TokenOptionPane {
    private TokenOptionPane() {
    }

    /** Shows {@code message} with an OK button, like {@link JOptionPane#showMessageDialog(Component, Object)}. */
    public static void showMessageDialog(Component owner, Object message) {
        showMessageDialog(owner, message, UIManager.getString("OptionPane.messageDialogTitle", locale(owner)),
              JOptionPane.INFORMATION_MESSAGE);
    }

    /**
     * Shows {@code message} with an OK button, like
     * {@link JOptionPane#showMessageDialog(Component, Object, String, int)}.
     */
    public static void showMessageDialog(Component owner, Object message, String title, int messageType) {
        if (!TokenLafDefaults.isActive()) {
            JOptionPane.showMessageDialog(UIUtil.dialogOwner(owner), message, title, messageType);
            return;
        }
        onEventThread(() -> {
            TokenDialogPane pane = pane(message, title, messageType);
            pane.primary(buttonText("OptionPane.okButtonText", owner));
            return show(owner, pane);
        });
    }

    /** Asks a yes, no or cancel question, like {@link JOptionPane#showConfirmDialog(Component, Object)}. */
    public static int showConfirmDialog(Component owner, Object message) {
        return showConfirmDialog(owner, message, UIManager.getString("OptionPane.titleText", locale(owner)),
              JOptionPane.YES_NO_CANCEL_OPTION);
    }

    /**
     * Asks a question with the {@code optionType} buttons, like
     * {@link JOptionPane#showConfirmDialog(Component, Object, String, int)}.
     */
    public static int showConfirmDialog(Component owner, Object message, String title, int optionType) {
        return showConfirmDialog(owner, message, title, optionType, JOptionPane.QUESTION_MESSAGE);
    }

    /**
     * Asks a question with the {@code optionType} buttons, like
     * {@link JOptionPane#showConfirmDialog(Component, Object, String, int, int)}, and gives the chosen option. Yes or OK
     * is the main action; Escape gives {@code CANCEL_OPTION} when the dialog has a Cancel button, otherwise
     * {@code CLOSED_OPTION}.
     */
    public static int showConfirmDialog(Component owner, Object message, String title, int optionType,
          int messageType) {
        if (!TokenLafDefaults.isActive()) {
            return JOptionPane.showConfirmDialog(UIUtil.dialogOwner(owner), message, title, optionType, messageType);
        }
        Integer choice = onEventThread(() -> {
            Confirm confirm = Confirm.of(pane(message, title, messageType), optionType, owner);
            return confirm.result(show(owner, confirm.pane()));
        });
        return choice == null ? JOptionPane.CLOSED_OPTION : choice;
    }

    /**
     * Asks to confirm a destructive action and gives whether it was confirmed. With a MegaMek look and feel its button
     * is a danger button labelled {@code action}, the focus starts on Cancel and Enter does not press the action unless
     * it has the focus; other look and feels ask a yes or no warning.
     */
    public static boolean confirmDanger(Component owner, Object message, String title, String action) {
        if (!TokenLafDefaults.isActive()) {
            return JOptionPane.showConfirmDialog(UIUtil.dialogOwner(owner), message, title, JOptionPane.YES_NO_OPTION,
                  JOptionPane.WARNING_MESSAGE) == JOptionPane.YES_OPTION;
        }
        Boolean confirmed = onEventThread(() -> {
            TokenDialogPane pane = pane(message, title, JOptionPane.WARNING_MESSAGE);
            pane.cancel(buttonText("OptionPane.cancelButtonText", owner));
            JButton danger = pane.danger(action);
            return show(owner, pane) == danger;
        });
        return Boolean.TRUE.equals(confirmed);
    }

    /** Asks for a line of text, like {@link JOptionPane#showInputDialog(Object)}; null when cancelled. */
    public static String showInputDialog(Object message) {
        return showInputDialog(null, message, null);
    }

    /** Asks for a line of text, like {@link JOptionPane#showInputDialog(Component, Object)}; null when cancelled. */
    public static String showInputDialog(Component owner, Object message) {
        return showInputDialog(owner, message, null);
    }

    /**
     * Asks for a line of text that starts as {@code initialValue}, like
     * {@link JOptionPane#showInputDialog(Component, Object, Object)}; null when cancelled.
     */
    public static String showInputDialog(Component owner, Object message, Object initialValue) {
        Object value = showInputDialog(owner, message,
              UIManager.getString("OptionPane.inputDialogTitle", locale(owner)), JOptionPane.QUESTION_MESSAGE, null,
              null, initialValue);
        return value == null ? null : value.toString();
    }

    /**
     * Asks for a value, like
     * {@link JOptionPane#showInputDialog(Component, Object, String, int, Icon, Object[], Object)}: a line of text when
     * {@code selectionValues} is null, otherwise one of them from a select. Gives the text or the chosen value, or null
     * when cancelled. With a MegaMek look and feel the input fills the dialog's width under the message, OK is the main
     * action and {@code icon} gives way to the message type's status icon.
     */
    public static Object showInputDialog(Component owner, Object message, String title, int messageType, Icon icon,
          Object[] selectionValues, Object initialSelectionValue) {
        if (!TokenLafDefaults.isActive()) {
            return JOptionPane.showInputDialog(UIUtil.dialogOwner(owner), message, title, messageType, icon, selectionValues,
                  initialSelectionValue);
        }
        return onEventThread(() -> {
            Input input = Input.of(pane(message, title, messageType), selectionValues, initialSelectionValue, owner);
            return input.result(show(owner, input.pane()));
        });
    }

    /**
     * Asks to choose one of {@code options}, like
     * {@link JOptionPane#showOptionDialog(Component, Object, String, int, int, Icon, Object[], Object)}, and gives the
     * index of the chosen one, or {@code CLOSED_OPTION} when the dialog was closed. Without options it asks with the
     * {@code optionType} buttons, like {@link #showConfirmDialog(Component, Object, String, int, int)}. With a MegaMek
     * look and feel the first option is the main action, the others follow in their order, the focus starts on
     * {@code initialValue} so Enter chooses it as in {@code JOptionPane}, and {@code icon} gives way to the message
     * type's status icon.
     */
    public static int showOptionDialog(Component owner, Object message, String title, int optionType,
          int messageType, Icon icon, Object[] options, Object initialValue) {
        if (!TokenLafDefaults.isActive()) {
            return JOptionPane.showOptionDialog(UIUtil.dialogOwner(owner), message, title, optionType, messageType, icon, options,
                  initialValue);
        }
        if (options == null || options.length == 0) {
            return showConfirmDialog(owner, message, title, optionType, messageType);
        }
        Integer choice = onEventThread(() -> {
            Options choices = Options.of(pane(message, title, messageType), options, initialValue);
            return choices.result(show(owner, choices.pane()));
        });
        return choice == null ? JOptionPane.CLOSED_OPTION : choice;
    }

    /** The input of an input dialog and the button that accepts it. */
    record Input(TokenDialogPane pane, JComponent field, JButton accept) {
        static final String ACCEPT = "TokenOptionPane.accept";

        static Input of(TokenDialogPane pane, Object[] values, Object initial, Component owner) {
            JButton accept = pane.primary(buttonText("OptionPane.okButtonText", owner));
            pane.cancel(buttonText("OptionPane.cancelButtonText", owner));
            JComponent field;
            if (values == null) {
                JTextField text = TokenFields.text(Size.REGULAR);
                text.setText(initial == null ? "" : initial.toString());
                text.selectAll();
                field = text;
            } else {
                JComboBox<Object> select = TokenSelects.select(Size.REGULAR, values);
                if (initial != null) {
                    select.setSelectedItem(initial);
                }
                acceptOnEnter(select, accept);
                field = select;
            }
            pane.field(field);
            return new Input(pane, field, accept);
        }

        /**
         * Makes Enter on the closed {@code select} press {@code accept}: a combo box passes Enter only to its root
         * pane's default button, which a dialog card has none of. With the popup open, Enter still picks the item.
         */
        private static void acceptOnEnter(JComboBox<?> select, JButton accept) {
            select.getInputMap(JComponent.WHEN_FOCUSED).put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), ACCEPT);
            select.getActionMap().put(ACCEPT, new AbstractAction() {
                @Override
                public void actionPerformed(ActionEvent event) {
                    Action pick = select.getActionMap().get("enterPressed");
                    if (select.isPopupVisible() && pick != null) {
                        pick.actionPerformed(event);
                    } else if (accept.isEnabled()) {
                        accept.doClick();
                    }
                }
            });
        }

        /** The text or the chosen value when {@code pressed} is OK, otherwise null. */
        Object result(JButton pressed) {
            if (pressed != accept) {
                return null;
            }
            return field instanceof JTextField text ? text.getText() : ((JComboBox<?>) field).getSelectedItem();
        }
    }

    /** The buttons of an option dialog, one per option in the options' order. */
    record Options(TokenDialogPane pane, List<JButton> buttons) {
        static Options of(TokenDialogPane pane, Object[] options, Object initialValue) {
            List<JButton> buttons = new ArrayList<>();
            for (int i = 0; i < options.length; i++) {
                String text = String.valueOf(options[i]);
                JButton button = i == 0 ? pane.primary(text) : pane.secondary(text);
                buttons.add(button);
                if (initialValue != null && initialValue.equals(options[i])) {
                    pane.focus(button);
                }
            }
            return new Options(pane, buttons);
        }

        /** The index of {@code pressed}, or {@code CLOSED_OPTION} for null. */
        int result(JButton pressed) {
            int index = buttons.indexOf(pressed);
            return index < 0 ? JOptionPane.CLOSED_OPTION : index;
        }
    }

    /** The buttons of a confirm dialog and the {@code JOptionPane} option each gives. */
    record Confirm(TokenDialogPane pane, List<JButton> buttons, List<Integer> options, int cancelled) {
        static Confirm of(TokenDialogPane pane, int optionType, Component owner) {
            List<JButton> buttons = new ArrayList<>();
            List<Integer> options = new ArrayList<>();
            int cancelled = JOptionPane.CLOSED_OPTION;
            switch (optionType) {
                case JOptionPane.YES_NO_OPTION, JOptionPane.YES_NO_CANCEL_OPTION -> {
                    buttons.add(pane.primary(buttonText("OptionPane.yesButtonText", owner)));
                    options.add(JOptionPane.YES_OPTION);
                    buttons.add(pane.secondary(buttonText("OptionPane.noButtonText", owner)));
                    options.add(JOptionPane.NO_OPTION);
                    if (optionType == JOptionPane.YES_NO_CANCEL_OPTION) {
                        pane.cancel(buttonText("OptionPane.cancelButtonText", owner));
                        cancelled = JOptionPane.CANCEL_OPTION;
                    }
                }
                case JOptionPane.OK_CANCEL_OPTION -> {
                    buttons.add(pane.primary(buttonText("OptionPane.okButtonText", owner)));
                    options.add(JOptionPane.OK_OPTION);
                    pane.cancel(buttonText("OptionPane.cancelButtonText", owner));
                    cancelled = JOptionPane.CANCEL_OPTION;
                }
                default -> {
                    buttons.add(pane.primary(buttonText("OptionPane.okButtonText", owner)));
                    options.add(JOptionPane.OK_OPTION);
                }
            }
            return new Confirm(pane, buttons, options, cancelled);
        }

        /** The option {@code pressed} gives, or the cancelled one for null. */
        int result(JButton pressed) {
            int index = buttons.indexOf(pressed);
            return index < 0 ? cancelled : options.get(index);
        }
    }

    /** A dialog pane for a {@code JOptionPane} message of the given message type. */
    static TokenDialogPane pane(Object message, String title, int messageType) {
        TokenDialogPane pane = new TokenDialogPane(title == null ? "" : title).status(status(messageType));
        JComponent body = body(message);
        if (body != null) {
            return pane.body(body);
        }
        String text = String.valueOf(message);
        return pane.message(text).width(width(text));
    }

    /** The dialog status of a {@code JOptionPane} message type. */
    static Status status(int messageType) {
        return switch (messageType) {
            case JOptionPane.ERROR_MESSAGE -> Status.ERROR;
            case JOptionPane.INFORMATION_MESSAGE -> Status.INFO;
            case JOptionPane.WARNING_MESSAGE -> Status.WARNING;
            case JOptionPane.QUESTION_MESSAGE -> Status.QUESTION;
            default -> Status.NONE;
        };
    }

    /**
     * The body for a message that is not plain text, as {@code JOptionPane} shows it: components as they are, HTML and
     * icons in a label, and an array as its items one under another. Gives null for plain text, which the dialog wraps
     * itself.
     */
    static JComponent body(Object message) {
        if (message instanceof JComponent component) {
            return component;
        }
        if (message instanceof Component component) {
            JPanel holder = new JPanel(new BorderLayout());
            holder.setOpaque(false);
            holder.add(component);
            return holder;
        }
        if (message instanceof Icon icon) {
            return new JLabel(icon);
        }
        if (message instanceof Object[] items) {
            JPanel column = new JPanel();
            column.setLayout(new BoxLayout(column, BoxLayout.Y_AXIS));
            column.setOpaque(false);
            for (Object item : items) {
                JComponent part = body(item);
                JComponent row = part == null ? new JLabel(String.valueOf(item)) : part;
                row.setAlignmentX(Component.LEFT_ALIGNMENT);
                column.add(row);
            }
            return column;
        }
        String text = String.valueOf(message);
        return BasicHTML.isHTMLString(text) ? new JLabel(text) : null;
    }

    /**
     * The width for a plain text message: the narrowest that fits its longest line when the text breaks its own lines,
     * as text wrapped for {@code JOptionPane} often does, so those lines do not wrap again; otherwise the small width.
     */
    static Width width(String text) {
        if (text.indexOf('\n') < 0) {
            return Width.SMALL;
        }
        JLabel measure = new JLabel();
        FontMetrics metrics = measure.getFontMetrics(TokenFonts.font("body"));
        int longest = 0;
        for (String line : text.split("\n")) {
            longest = Math.max(longest, metrics.stringWidth(line));
        }
        int margins = 2 * TokenDialogPane.space("xxl");
        for (Width width : Width.values()) {
            if (longest <= UIUtil.scaleForGUI(width.pixels()) - margins) {
                return width;
            }
        }
        return Width.LARGE;
    }

    /**
     * Shows {@code pane} as a card over the window of this program that has the focus, which is where the user is
     * looking, or as a window owned by {@code owner}'s when none has it.
     */
    private static JButton show(Component owner, TokenDialogPane pane) {
        Window active = KeyboardFocusManager.getCurrentKeyboardFocusManager().getActiveWindow();
        if (active != null) {
            return TokenDialogs.show(active, pane);
        }
        Component parent = owner;
        if (parent == null || !parent.isShowing()) {
            parent = shownFrame();
        }
        return TokenDialogs.window(parent, pane);
    }

    private static Frame shownFrame() {
        for (Frame frame : Frame.getFrames()) {
            if (frame.isShowing()) {
                return frame;
            }
        }
        return null;
    }

    private static String buttonText(String key, Component owner) {
        return UIManager.getString(key, locale(owner));
    }

    private static Locale locale(Component owner) {
        return owner == null ? Locale.getDefault() : owner.getLocale();
    }

    private static <T> T onEventThread(Supplier<T> task) {
        if (SwingUtilities.isEventDispatchThread()) {
            return task.get();
        }
        AtomicReference<T> result = new AtomicReference<>();
        try {
            SwingUtilities.invokeAndWait(() -> result.set(task.get()));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (InvocationTargetException e) {
            if (e.getCause() instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw new IllegalStateException(e.getCause());
        }
        return result.get();
    }
}
