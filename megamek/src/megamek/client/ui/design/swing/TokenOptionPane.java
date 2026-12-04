/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.design.swing;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.FontMetrics;
import java.awt.Frame;
import java.awt.KeyboardFocusManager;
import java.awt.Window;
import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import javax.swing.BoxLayout;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import javax.swing.plaf.basic.BasicHTML;

import megamek.client.ui.design.swing.TokenDialogPane.Status;
import megamek.client.ui.design.swing.TokenDialogPane.Width;
import megamek.client.ui.util.UIUtil;

/**
 * {@link JOptionPane}'s message and confirm dialogs for code that also supports the classic themes. With a MegaMek look
 * and feel they are design system dialogs ({@link TokenDialogs}): a card over the window the user is working in, so
 * they can never hide behind it, or a window of their own when no window of the program has the focus. Other look and
 * feels get {@code JOptionPane}'s own. The methods take and give {@code JOptionPane}'s constants, so a call changes by
 * its class name only.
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
            JOptionPane.showMessageDialog(owner, message, title, messageType);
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
            return JOptionPane.showConfirmDialog(owner, message, title, optionType, messageType);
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
            return JOptionPane.showConfirmDialog(owner, message, title, JOptionPane.YES_NO_OPTION,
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
