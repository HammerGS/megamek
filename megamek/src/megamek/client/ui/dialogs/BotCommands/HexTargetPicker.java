/*
 * Copyright (C) 2026 The MegaMek Team. All Rights Reserved.
 *
 * This file is part of MegaMek.
 *
 * MegaMek is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License (GPL),
 * version 3 or (at your option) any later version,
 * as published by the Free Software Foundation.
 *
 * MegaMek is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty
 * of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * A copy of the GPL should have been included with this project;
 * if not, see <https://www.gnu.org/licenses/>.
 *
 * NOTICE: The MegaMek organization is a non-profit group of volunteers
 * creating free software for the BattleTech community.
 *
 * MechWarrior, BattleMech, `Mech and AeroTech are registered trademarks
 * of The Topps Company, Inc. All Rights Reserved.
 *
 * Catalyst Game Labs and the Catalyst Game Labs logo are trademarks of
 * InMediaRes Productions, LLC.
 *
 * MechWarrior Copyright Microsoft Corporation. MegaMek was created under
 * Microsoft's "Game Content Usage Rules"
 * <https://www.xbox.com/en-US/developers/rules> and it is not endorsed by or
 * affiliated with Microsoft.
 */
package megamek.client.ui.dialogs.BotCommands;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.FlowLayout;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;

import megamek.client.event.BoardViewEvent;
import megamek.client.event.BoardViewListenerAdapter;
import megamek.client.ui.Messages;
import megamek.client.ui.clientGUI.ClientGUI;
import megamek.client.ui.clientGUI.boardview.BoardClientState;
import megamek.client.ui.clientGUI.boardview.BoardHexPick;
import megamek.client.ui.clientGUI.boardview.TacticalMark;
import megamek.client.ui.clientGUI.boardview.overlay.ToastLevel;
import megamek.common.RangeType;
import megamek.common.board.Coords;
import megamek.common.enums.GamePhase;
import megamek.common.event.GameListenerAdapter;
import megamek.common.event.GamePhaseChangeEvent;
import megamek.common.util.Distractable;

/**
 * Lets the player designate target hexes for a bot order by clicking them on the board, instead of typing hex numbers.
 * Clicked hexes are highlighted on the board and listed by hex number in a small floating control dialog with
 * Done/Cancel; clicking a selected hex again deselects it. While picking, the current phase display is told to ignore
 * events so the same clicks do not also drive unit movement or firing. Picking ends automatically if the game phase
 * changes. Over the GPU battle window, its HUD shows the instructions and status instead of the control dialog and
 * the click toasts, hands the pick the board's clicks itself, and ends it with its Done and Cancel keys; the phase
 * display goes on there, as no click reaches it during the pick. An aim hands each clicked hex over at once and
 * keeps and marks none itself; its caller shows where it aims.
 *
 * @author HammerGS
 */
public class HexTargetPicker implements BoardHexPick {

    // bitmask for drawing all six hex edges of the highlight sprite
    private static final int ALL_HEX_BORDERS = 63;

    private final ClientGUI clientGUI;
    private final BoardClientState boardView;
    private final String orderDescription;
    private final boolean singleHex;
    private final int maxHexes;
    private final Consumer<String> onTargetsSelected;
    // an aim's: each click goes here at once, and Cancel runs onCancel
    private final Consumer<Coords> onAim;
    private final Runnable onCancel;

    // insertion order matters: waypoints are followed in the order they were picked
    private final Map<Coords, TacticalMark> pickedHexes = new LinkedHashMap<>();
    // the picked hexes numbered in click order, so a route shows the order it will be followed in
    private final List<TacticalMark> orderNumbers = new ArrayList<>();
    private JDialog controlDialog;
    private JLabel statusLabel;
    private BoardViewListenerAdapter hexClickListener;
    private GameListenerAdapter phaseChangeListener;
    private Distractable suppressedDisplay;
    private boolean finished = false;
    // the GPU HUD's pick bar counts the hexes itself, so a toast for each click would only cover it
    private boolean inHud;

    /**
     * Creates a hex target picker.
     *
     * @param clientGUI         The client GUI, used for the board view, toasts, and the parent frame
     * @param boardView         The board view to pick hexes on
     * @param orderDescription  Human-readable description of the order shown in the control dialog
     * @param singleHex         {@code true} to finish automatically after the first hex is picked
     * @param maxHexes          The maximum number of hexes that may be picked, or 0 for no limit
     * @param onTargetsSelected Called with the picked hexes as dash-separated hex numbers (e.g. "0810-0811")
     */
    public HexTargetPicker(ClientGUI clientGUI, BoardClientState boardView, String orderDescription, boolean singleHex,
          int maxHexes, Consumer<String> onTargetsSelected) {
        this.clientGUI = clientGUI;
        this.boardView = boardView;
        this.orderDescription = orderDescription;
        this.singleHex = singleHex;
        this.maxHexes = maxHexes;
        this.onTargetsSelected = onTargetsSelected;
        this.onAim = null;
        this.onCancel = null;
    }

    /**
     * Creates an aim: each clicked hex goes to {@code onAim} at once, Done ends it, and Cancel ends it and runs
     * {@code onCancel}. A phase change ends it as Done does.
     */
    public HexTargetPicker(ClientGUI clientGUI, BoardClientState boardView, String orderDescription,
          Consumer<Coords> onAim, Runnable onCancel) {
        this.clientGUI = clientGUI;
        this.boardView = boardView;
        this.orderDescription = orderDescription;
        this.singleHex = false;
        this.maxHexes = 0;
        this.onTargetsSelected = targets -> { };
        this.onAim = onAim;
        this.onCancel = onCancel;
    }

    /**
     * Starts picking: suppresses the current phase display, hooks the board view, and shows the control dialog.
     */
    public void start() {
        // first, as it ends a running pick, which lets the phase display go
        boardView.startHexPick(this);
        inHud = megamek.client.ui.clientGUI.boardview.gpu.GpuBoardWindow.drawsDialogsFor(clientGUI);
        if (!inHud && (clientGUI.getCurrentPanel() instanceof Distractable distractable)) {
            suppressedDisplay = distractable;
            suppressedDisplay.setIgnoringEvents(true);
        }

        hexClickListener = new BoardViewListenerAdapter() {
            @Override
            public void hexMoused(BoardViewEvent event) {
                if ((event.getType() != BoardViewEvent.BOARD_HEX_CLICKED)
                      || (event.getButton() != MouseEvent.BUTTON1)
                      || (event.getCoords() == null)) {
                    return;
                }
                addHex(event.getCoords());
            }
        };
        boardView.addBoardViewListener(hexClickListener);

        phaseChangeListener = new GameListenerAdapter() {
            @Override
            public void gamePhaseChange(GamePhaseChangeEvent event) {
                if (event.getNewPhase() != GamePhase.UNKNOWN) {
                    finish(onAim != null);
                }
            }
        };
        clientGUI.getClient().getGame().addGameListener(phaseChangeListener);

        if (!inHud) {
            createControlDialog();
        }
    }

    /** @return the instructions: which order the clicked hexes are for */
    @Override
    public String instructions() {
        return Messages.getString("BotCommandPanel.HexPicker.instructions", orderDescription);
    }

    /** @return the status: how many hexes are picked and their hex numbers, in the order they were picked */
    @Override
    public String status() {
        String hexNumbers = pickedHexes.keySet().stream()
              .map(Coords::getBoardNum)
              .collect(Collectors.joining(", "));
        return Messages.getString("BotCommandPanel.HexPicker.status", pickedHexes.size(), hexNumbers);
    }

    @Override
    public void click(Coords coords) {
        if (!finished && (coords != null)) {
            addHex(coords);
        }
    }

    @Override
    public boolean hasHexes() {
        return !pickedHexes.isEmpty();
    }

    /** Ends the pick as Done does: the order goes out with the picked hexes, if any. */
    @Override
    public void done() {
        finish(true);
    }

    /** Ends the pick as Cancel does: no order goes out. */
    @Override
    public void cancel() {
        finish(false);
    }

    private void addHex(Coords coords) {
        if (onAim != null) {
            onAim.accept(coords);
            return;
        }
        if (pickedHexes.containsKey(coords)) {
            // clicking a selected hex again deselects it
            TacticalMark highlight = pickedHexes.remove(coords);
            boardView.removeMarks(List.of(highlight));
            renumber();
            if (!inHud) {
                clientGUI.addToast(ToastLevel.INFO, Messages.getString("BotCommandPanel.HexPicker.hexRemoved",
                      coords.getBoardNum()));
            }
            updateStatus();
            return;
        }
        if ((maxHexes > 0) && (pickedHexes.size() >= maxHexes)) {
            // at the tube limit for a volley - reject extra hexes instead of silently dropping them later
            clientGUI.addToast(ToastLevel.WARNING, Messages.getString("BotCommandPanel.HexPicker.tooMany", maxHexes));
            return;
        }
        TacticalMark highlight = new TacticalMark.WeaponRange(coords, ALL_HEX_BORDERS, RangeType.RANGE_SHORT);
        pickedHexes.put(coords, highlight);
        boardView.addMarks(List.of(highlight));
        renumber();
        if (!inHud) {
            clientGUI.addToast(ToastLevel.INFO, Messages.getString("BotCommandPanel.HexPicker.hexAdded",
                  coords.getBoardNum(), pickedHexes.size()));
        }
        if (singleHex) {
            finish(true);
        } else {
            updateStatus();
        }
    }

    /**
     * Numbers the picked hexes in the order they were clicked. A single-hex pick needs no number.
     */
    private void renumber() {
        boardView.removeMarks(orderNumbers);
        orderNumbers.clear();
        if (singleHex) {
            return;
        }
        int number = 1;
        for (Coords coords : pickedHexes.keySet()) {
            orderNumbers.add(new TacticalMark.HexText(coords, String.valueOf(number), Color.WHITE));
            number++;
        }
        boardView.addMarks(orderNumbers);
    }

    private void createControlDialog() {
        controlDialog = new JDialog(clientGUI.getFrame(),
              Messages.getString("BotCommandPanel.HexPicker.title"), false);
        controlDialog.setAlwaysOnTop(true);
        controlDialog.setLayout(new BorderLayout(5, 5));

        JLabel instructions = new JLabel(instructions());
        instructions.setBorder(BorderFactory.createEmptyBorder(10, 10, 0, 10));
        controlDialog.add(instructions, BorderLayout.NORTH);

        statusLabel = new JLabel(status());
        statusLabel.setBorder(BorderFactory.createEmptyBorder(0, 10, 0, 10));
        controlDialog.add(statusLabel, BorderLayout.CENTER);

        JButton doneButton = new JButton(Messages.getString("BotCommandPanel.HexPicker.done"));
        doneButton.addActionListener(evt -> finish(true));
        JButton cancelButton = new JButton(Messages.getString("BotCommandPanel.HexPicker.cancel"));
        cancelButton.addActionListener(evt -> finish(false));
        JPanel buttonPanel = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        buttonPanel.add(doneButton);
        buttonPanel.add(cancelButton);
        controlDialog.add(buttonPanel, BorderLayout.SOUTH);

        controlDialog.addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent event) {
                finish(false);
            }
        });

        controlDialog.pack();
        controlDialog.setLocationRelativeTo(clientGUI.getFrame());
        controlDialog.setVisible(true);
    }

    private void updateStatus() {
        if (controlDialog != null) {
            statusLabel.setText(status());
            controlDialog.pack();
        }
    }

    /**
     * Ends the picking session, restoring the phase display and removing all hooks.
     *
     * @param sendSelection {@code true} to deliver the picked hexes to the consumer (if any were picked)
     */
    private void finish(boolean sendSelection) {
        if (finished) {
            return;
        }
        finished = true;
        boardView.endHexPick(this);
        boardView.removeBoardViewListener(hexClickListener);
        clientGUI.getClient().getGame().removeGameListener(phaseChangeListener);
        if (suppressedDisplay != null) {
            suppressedDisplay.setIgnoringEvents(false);
        }
        if (controlDialog != null) {
            controlDialog.dispose();
        }
        boardView.removeMarks(pickedHexes.values());
        boardView.removeMarks(orderNumbers);
        if (!sendSelection && (onCancel != null)) {
            onCancel.run();
        }
        if (sendSelection && !pickedHexes.isEmpty()) {
            String targets = pickedHexes.keySet().stream()
                  .map(coords -> coords.hexCode(boardView.getBoard()))
                  .collect(Collectors.joining("-"));
            onTargetsSelected.accept(targets);
        }
    }
}
