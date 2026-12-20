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

package megamek.client.ui.panels.phaseDisplay;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import javax.swing.JOptionPane;
import javax.swing.UIManager;

import jakarta.annotation.Nullable;
import megamek.client.ui.Messages;
import megamek.client.ui.clientGUI.ClientGUI;
import megamek.client.ui.clientGUI.boardview.gpu.GpuBoardWindow;
import megamek.client.ui.clientGUI.boardview.overlay.ToastLevel;
import megamek.client.ui.dialogs.phaseDisplay.DeployElevationChoiceDialog;
import megamek.client.ui.dialogs.phaseDisplay.DeployFacingChoiceDialog;
import megamek.client.ui.enums.DialogResult;
import megamek.client.ui.panels.phaseDisplay.DeploymentDisplay.DeploymentPosition;
import megamek.common.Hex;
import megamek.common.Player;
import megamek.common.board.AllowedDeploymentHelper;
import megamek.common.board.Board;
import megamek.common.board.Coords;
import megamek.common.board.DeploymentElevationType;
import megamek.common.board.ElevationOption;
import megamek.common.board.FacingOption;
import megamek.common.game.Game;
import megamek.common.units.AbstractBuildingEntity;
import megamek.common.units.Entity;
import megamek.common.units.IAero;
import megamek.common.units.Tank;
import megamek.common.units.Terrains;
import megamek.common.units.TrainLayout;
import megamek.logging.MMLogger;

public class DeploymentHelper {

    private final ClientGUI clientgui;

    private static final MMLogger logger = MMLogger.create(DeploymentHelper.class);

    public DeploymentHelper(ClientGUI clientGUI) {
        this.clientgui = clientGUI;
    }

    public boolean checkDeployment(Board board,
                                   Entity entity,
                                   Coords coords,
                                   boolean assaultDropPreference) {
        return checkDeployment(board, entity, coords, assaultDropPreference, false);
    }

    public boolean checkDeployment(Board board,
                                   Entity entity,
                                   Coords coords,
                                   boolean assaultDropPreference,
                                   boolean findAlternateFacing) {
        BoardValidationResult validationResult = validateDeploymentBoard(entity,
                                                                         board,
                                                                         coords,
                                                                         assaultDropPreference,
                                                                         findAlternateFacing);
        if (validationResult == BoardValidationResult.WRONG_BOARD_TYPE) {
            showWrongBoardTypeMessage(board, entity);
            return false;
        } else if (validationResult == BoardValidationResult.OUTSIDE_DEPLOYMENT_AREA) {
            showOutsideDeployAreaMessage();
            return false;
        } else if (validationResult == BoardValidationResult.HIDDEN_IN_FORTIFIED) {
            showHiddenInFortifiedMessage();
            return false;
        } else if (validationResult == BoardValidationResult.HULL_DOWN_NEEDS_FORTIFIED) {
            showHullDownNeedsFortifiedMessage();
            return false;
        } else if (validationResult == BoardValidationResult.TRAIN_DOES_NOT_FIT) {
            showTrainDoesNotFitMessage();
            return false;
        }
        return true;
    }

    /**
     * If anyone needs to call this without the checkAlternateFacings boolean
     * entity The entity to deploy
     *
     * @param entity                The entity to deploy
     * @param board                 The board to deploy on
     * @param coords                The coordinates for deployment
     * @param assaultDropPreference is it an assault drop
     * @return VALID if deployment can proceed, WRONG_BOARD_TYPE or OUTSIDE_DEPLOYMENT_AREA otherwise
     */
    BoardValidationResult validateDeploymentBoard(Entity entity,
                                                  Board board,
                                                  Coords coords,
                                                  boolean assaultDropPreference) {
        return validateDeploymentBoard(entity, board, coords, assaultDropPreference, false);
    }

    /**
     * Validates whether an entity can deploy on the given board at the specified coordinates.
     *
     * @param entity The entity to deploy
     * @param board  The board to deploy on
     * @param coords The coordinates for deployment
     * @param assaultDropPreference is it an assault drop
     * @param checkAlternateFacings should I check other facings (for trains)
     * @return VALID if deployment can proceed, WRONG_BOARD_TYPE or OUTSIDE_DEPLOYMENT_AREA otherwise
     */
    BoardValidationResult validateDeploymentBoard(Entity entity,
                                                  Board board,
                                                  Coords coords,
                                                  boolean assaultDropPreference,
                                                  boolean checkAlternateFacings) {
        if (entity.isBoardProhibited(board)) {
            return BoardValidationResult.WRONG_BOARD_TYPE;
        }
        if (!(board.isLegalDeployment(coords, entity) || assaultDropPreference)) {
            return BoardValidationResult.OUTSIDE_DEPLOYMENT_AREA;
        }
        // A train deploys as one piece, so every hex it would occupy has to be legal, not just the tractor's.
        boolean illegalDeployment = false;
        Coords illegalHex = null;
        if (!entity.getAllTowedUnits().isEmpty() && !assaultDropPreference) {
            for (Coords trainHex : TrainLayout.deploymentFootprint(entity.getGame(),
                                                                   entity,
                                                                   coords,
                                                                   entity.getFacing())) {
                if (!board.isLegalDeployment(trainHex, entity)) {
                    illegalDeployment = true;
                    illegalHex = trainHex;
                    break;
                }
            }
            // Backup the original facing
            int originalFacing = entity.getFacing();

            if (illegalDeployment && checkAlternateFacings) {
                // Try turning it by one facing
                entity.setFacing(originalFacing + 1);
                illegalDeployment = false;
                for (Coords trainHex : TrainLayout.deploymentFootprint(entity.getGame(),
                                                                       entity,
                                                                       coords,
                                                                       entity.getFacing())) {
                    if (!board.isLegalDeployment(trainHex, entity)) {
                        illegalDeployment = true;
                        break;
                    }
                }
            }
            if (illegalDeployment && checkAlternateFacings) {
                // That didn't work? Try the other facing
                entity.setFacing(originalFacing - 1);
                for (Coords trainHex : TrainLayout.deploymentFootprint(entity.getGame(),
                                                                       entity,
                                                                       coords,
                                                                       entity.getFacing())) {
                    if (!board.isLegalDeployment(trainHex, entity)) {
                        illegalDeployment = true;
                        break;
                    }
                }
            }
            if (illegalDeployment) {
                logger.info("[Train] {} cannot deploy at {} facing {}: trailer hex {} is outside the "
                            + "deployment area",
                            entity.getShortName(),
                            coords,
                            entity.getFacing(),
                            illegalHex);
                if (originalFacing != entity.getFacing()) {
                    entity.setFacing(originalFacing);
                }
                return BoardValidationResult.TRAIN_DOES_NOT_FIT;
            }
        }
        // A hidden unit cannot start in a fortified hex - the fortification is visible terrain that would give
        // the position away. (A unit may, however, deploy both dug in and hidden in concealing terrain.)
        Hex deployHex = board.getHex(coords);
        if (entity.isHidden() && (deployHex != null) && deployHex.containsTerrain(Terrains.FORTIFIED)) {
            return BoardValidationResult.HIDDEN_IN_FORTIFIED;
        }
        // A vehicle set to deploy hull-down must start in a fortified ("infantry-built") hex; only that terrain lets
        // a vehicle take cover, and Large Vehicles cannot use it at all (TO:AR p.19).
        if ((entity instanceof Tank deployingVehicle) && entity.isHullDown()) {
            boolean fortifiedHex = (deployHex != null) && deployHex.containsTerrain(Terrains.FORTIFIED);
            if (deployingVehicle.isLargeVehicleForHullDown() || !fortifiedHex) {
                return BoardValidationResult.HULL_DOWN_NEEDS_FORTIFIED;
            }
        }
        return BoardValidationResult.VALID;
    }

    private void showWrongBoardTypeMessage(Board board,
                                           Entity entity) {
        String boardType = switch (board.getBoardType()) {
            case CAPITAL_RADAR, RADAR -> "Radar";
            case SKY, SKY_WITH_TERRAIN -> "Atmospheric";
            case FAR_SPACE, NEAR_SPACE -> "Space";
            case GROUND -> "Ground";
        };
        String msg = Messages.getString("DeploymentDisplay.wrongMapType",
                                        entity.getShortName(),
                                        boardType);
        clientgui.addToast(ToastLevel.ERROR, msg, entity);
    }

    private void showOutsideDeployAreaMessage() {
        String msg = Messages.getString("DeploymentDisplay.outsideDeployArea");
        clientgui.addToast(ToastLevel.ERROR, msg);
    }

    /**
     * Warns the player when a unit set hidden is placed in the air. An airborne unit cannot be hidden (TW errata
     * v12.0, p.260, Airborne Units), so the server deploys it visible; see {@link Entity#canHide()}. Call this once the
     * unit carries its deployment position and elevation.
     *
     * @param entity the unit being deployed
     */
    public void warnIfHiddenUnitDeploysAirborne(Entity entity) {
        if (entity.isHidden() && !entity.canHide()) {
            String msg = Messages.getString("DeploymentDisplay.hiddenAirborne", entity.getShortName());
            clientgui.addToast(ToastLevel.WARNING, msg, entity);
        }
    }

    private void showHiddenInFortifiedMessage() {
        String msg = Messages.getString("DeploymentDisplay.hiddenInFortified");
        clientgui.addToast(ToastLevel.WARNING, msg);
    }

    private void showTrainDoesNotFitMessage() {
        String msg = Messages.getString("DeploymentDisplay.trainDoesNotFit");
        clientgui.addToast(ToastLevel.WARNING, msg);
    }

    private void showHullDownNeedsFortifiedMessage() {
        String msg = Messages.getString("DeploymentDisplay.hullDownNeedsFortified");
        clientgui.addToast(ToastLevel.WARNING, msg);
    }

    /**
     * Represents the result of validating deployment on a board.
     */
    enum BoardValidationResult {
        /**
         * Deployment is valid and can proceed
         */
        VALID,
        /**
         * Entity cannot deploy on this board type (e.g., space unit on ground board)
         */
        WRONG_BOARD_TYPE,
        /**
         * Coordinates are outside the allowed deployment area
         */
        OUTSIDE_DEPLOYMENT_AREA,
        /**
         * A hidden unit cannot deploy onto a fortified hex (the fortification would reveal the position)
         */
        HIDDEN_IN_FORTIFIED,
        /**
         * A vehicle set to deploy hull-down must start in a fortified hex and must not be a Large Vehicle
         */
        HULL_DOWN_NEEDS_FORTIFIED,
        /**
         * A tractor's trailers would land outside the deployment area; the whole train has to fit
         */
        TRAIN_DOES_NOT_FIT
    }

    /**
     * Determines the deployment position (elevation and facing) for an entity at the given coordinates. Handles user
     * interaction for elevation and facing choices when multiple options are available.
     *
     * @param entity The entity being deployed
     * @param coords The coordinates where deployment is attempted
     * @param board  The board on which deployment is occurring
     * @return DeploymentPosition with elevation and facing, or null if deployment was cancelled or invalid
     */
    public @Nullable DeploymentPosition determineDeploymentPosition(Entity entity,
                                                                    Coords coords,
                                                                    Board board,
                                                                    Set<ElevationOption> lastHexDeploymentOptions,
                                                                    ElevationOption lastDeploymentOption) {
        if (board.isSpace()) {
            return spaceDeploymentPosition(entity, coords, lastDeploymentOption);
        }
        int finalElevation;
        int finalFacing = entity.getFacing();
        var deploymentHelper = new AllowedDeploymentHelper(entity, coords, board,
                                                           board.getHex(coords), entity.getGame());
        List<ElevationOption> elevationOptions = deploymentHelper.findAllowedElevations();
        int FACING_ELEVATION = 0; // If we care about facing at other altitudes or elevations ever...
        FacingOption facingOptions = deploymentHelper.findAllowedFacings(FACING_ELEVATION);
        boolean validFacings = facingOptions != null && facingOptions.hasValidFacings();

        if (elevationOptions.isEmpty() && !validFacings) {
            showCannotDeployHereMessage(entity, coords);
            return null;
        } else if (elevationOptions.size() == 1) {
            finalElevation = elevationOptions.getFirst().elevation();
            lastHexDeploymentOptions.clear();
            lastHexDeploymentOptions.addAll(elevationOptions);
            lastDeploymentOption = elevationOptions.getFirst();
            finalFacing = promptForFacingIfNeeded(facingOptions, finalFacing);
        } else if (useLastDeployElevation(elevationOptions,
                                          lastDeploymentOption,
                                          lastHexDeploymentOptions) && !coords.equals(entity.getPosition())) {
            // When the player clicks the same hex again, always ask for the elevation
            finalElevation = entity.isAero() ? entity.getAltitude() : entity.getElevation();
        } else if (elevationOptions.isEmpty() && validFacings) {
            finalElevation = FACING_ELEVATION; // Only option in current implementation
            finalFacing = promptForFacingIfNeeded(facingOptions, finalFacing);
        } else if ((clientgui != null) && GpuBoardWindow.drawsDialogsFor(clientgui)) {
            // The board HUD offers the height on the placed unit itself, so the placement asks nothing and keeps the
            // unit's height, or the nearest one this hex allows
            int currentHeight = entity.isAero() ? entity.getAltitude() : entity.getElevation();
            ElevationOption elevationOption = nearestHeightOption(elevationOptions, currentHeight);
            lastHexDeploymentOptions.clear();
            lastHexDeploymentOptions.addAll(elevationOptions);
            lastDeploymentOption = elevationOption;
            finalElevation = elevationOption.elevation();
            finalFacing = promptForFacingIfNeeded(facingOptions, finalFacing);
        } else {
            ElevationOption elevationOption = showElevationChoiceDialog(elevationOptions);
            if (elevationOption != null) {
                lastHexDeploymentOptions.clear();
                lastHexDeploymentOptions.addAll(elevationOptions);
                lastDeploymentOption = elevationOption;
                finalElevation = elevationOption.elevation();
                finalFacing = promptForFacingIfNeeded(facingOptions, finalFacing);
            } else {
                return null;
            }
        }

        if (finalFacing == -1) {
            return null;
        }
        if (entity instanceof AbstractBuildingEntity building
              && !building.isDeploymentPositionAndFacingValid(coords, finalFacing, finalElevation, board.getBoardId())) {
            showCannotDeployHereMessage(entity, coords);
            return null;
        }
        return new DeploymentPosition(finalElevation, finalFacing, lastDeploymentOption);
    }

    /**
     * A space map has no elevations or altitudes to choose between, so the unit deploys exactly as it stands: the
     * height and facing it already carries are kept and the player is asked nothing. The elevation lookup must not be
     * consulted here; it refuses space boards outright (#9015).
     *
     * @param entity               The entity being deployed
     * @param coords               The coordinates where deployment is attempted
     * @param lastDeploymentOption The elevation choice made for the previous hex, carried through unchanged; may be
     *                             {@code null}
     * @return The deployment position holding the unit's current height and facing
     */
    private DeploymentPosition spaceDeploymentPosition(Entity entity, Coords coords,
                                                       @Nullable ElevationOption lastDeploymentOption) {
        int currentHeight = entity.isAero() ? entity.getAltitude() : entity.getElevation();
        logger.debug("[Deployment] {} at {}: space map, no elevation choice; keeping height {} and facing {}",
                     entity.getShortName(), coords.getBoardNum(), currentHeight, entity.getFacing());
        return new DeploymentPosition(currentHeight, entity.getFacing(), lastDeploymentOption);
    }

    /**
     * Puts the unit at the elevation or altitude chosen for its deployment. An aerospace unit at altitude 0 is landed,
     * which also stops it dead and switches it to ground movement, so that only happens on a map that has ground. On
     * a space map the unit always stays in flight and keeps the velocity set in the lobby, matching what the server
     * does when it processes the deployment.
     *
     * @param entity    The entity being deployed
     * @param board     The board the entity is deploying onto
     * @param elevation The chosen elevation, or altitude for an aerospace unit
     */
    void applyDeploymentElevation(Entity entity, Board board, int elevation) {
        // entity.isAero will check if a unit is a LAM in Fighter mode
        if (!(entity instanceof IAero aero) || !entity.isAero()) {
            entity.setElevation(elevation);
            return;
        }
        entity.setAltitude(elevation);
        boolean isLandingOnGround = (elevation == 0) && !board.isSpace();
        if (isLandingOnGround) {
            aero.land();
        } else {
            aero.liftOff(elevation);
        }
    }

    /**
     * The option of {@code options} that allows {@code height}: the one at it, or the open-ended one above it ({@link
     * DeploymentElevationType#ELEVATIONS_ABOVE}) as that height; else the option nearest to it, the higher on a tie.
     *
     * @param options The allowed options, not empty
     * @param height  The wanted elevation or altitude
     * @return The option to deploy at
     */
    static ElevationOption nearestHeightOption(List<ElevationOption> options, int height) {
        ElevationOption exact = heightOption(options, height);
        if (exact != null) {
            return exact;
        }
        ElevationOption nearest = options.getFirst();
        for (ElevationOption option : options) {
            int distance = Math.abs(option.elevation() - height);
            int nearestDistance = Math.abs(nearest.elevation() - height);
            if (distance < nearestDistance || (distance == nearestDistance && option.elevation() > nearest.elevation())) {
                nearest = option;
            }
        }
        return nearest;
    }

    /**
     * @return The option of {@code options} at {@code height}, the open-ended one above as that height when it is
     *       above its start, or null when none allows it
     */
    static @Nullable ElevationOption heightOption(List<ElevationOption> options, int height) {
        for (ElevationOption option : options) {
            if (option.elevation() == height) {
                return option;
            }
        }
        for (ElevationOption option : options) {
            if ((option.type() == DeploymentElevationType.ELEVATIONS_ABOVE) && (height > option.elevation())) {
                return new ElevationOption(height, DeploymentElevationType.ELEVATIONS_ABOVE);
            }
        }
        return null;
    }

    /** How many elevations above its highest listed one {@link #placementHeights} offers a VTOL. */
    private static final int HEIGHTS_ABOVE = 5;

    /**
     * The heights (altitudes for an aerospace unit) {@code entity} may be placed at in {@code coords}, lowest first:
     * those a unit deploying there chooses between, and a walk-on unit choosing the height it enters at, which the
     * off-map hex shares with its entry hex (Core Rulebook p. 224). Above a VTOL's highest listed elevation any is
     * allowed; the list then offers a few more above that or the unit's current one. Empty in space, which has none.
     */
    public static List<Integer> placementHeights(Entity entity, Board board, Coords coords, Game game) {
        if (board.isSpace() || !board.contains(coords)) {
            return List.of();
        }
        List<Integer> heights = new ArrayList<>();
        for (ElevationOption option : new AllowedDeploymentHelper(entity, coords, board, board.getHex(coords), game)
              .findAllowedElevations()) {
            int current = entity.isAero() ? entity.getAltitude() : entity.getElevation();
            int top = option.type() == DeploymentElevationType.ELEVATIONS_ABOVE
                  ? Math.max(option.elevation(), current) + HEIGHTS_ABOVE : option.elevation();
            for (int height = option.elevation(); height <= top; height++) {
                if (!heights.contains(height) && !entity.isLocationProhibited(coords, board.getBoardId(), height)) {
                    heights.add(height);
                }
            }
        }
        Collections.sort(heights);
        return heights;
    }

    private @Nullable ElevationOption showElevationChoiceDialog(List<ElevationOption> elevationOptions) {
        ElevationOption choice = DeployElevationChoiceDialog.choose(clientgui, elevationOptions);
        if (choice != null) {
            if (choice.type() == DeploymentElevationType.ELEVATIONS_ABOVE) {
                int elevation = showHighElevationChoiceDialog();
                return (elevation == -1) ?
                       null :
                       new ElevationOption(elevation, DeploymentElevationType.ELEVATIONS_ABOVE);
            } else {
                return choice;
            }
        } else {
            return null;
        }
    }

    /**
     * Shows a dialog allowing the user to choose a facing from the valid facings. For facing-dependent entities (like
     * non-symmetrical multi-hex buildings), this allows the user to select which facing to deploy with.
     *
     * @param facingOption The FacingOption containing valid facings for the position
     * @return The chosen facing (0-5), or -1 if cancelled or no valid facings
     */
    private int showFacingChoiceDialog(FacingOption facingOption) {
        if (facingOption == null || !facingOption.hasValidFacings()) {
            return -1;
        }

        var dlg = new DeployFacingChoiceDialog(clientgui.getFrame(),
                                               facingOption);
        DialogResult result = dlg.showDialog();
        if ((result == DialogResult.CONFIRMED) && (dlg.getChosenFacing() != -1)) {
            return dlg.getChosenFacing();
        } else {
            return -1;
        }
    }

    private int showHighElevationChoiceDialog() {
        String msg = Messages.getString("DeploymentDisplay.elevationChoice");
        String input = (String) clientgui.input(msg, UIManager.getString("OptionPane.inputDialogTitle"),
              JOptionPane.QUESTION_MESSAGE, null, null);
        try {
            return Integer.parseInt(input);
        } catch (Exception ex) {
            return -1;
        }
    }

    /**
     * @return True when the last chosen elevation can be re-used without asking again. This is true when the options
     * for the current hex have no option that the previous hex didn't and the previous deployment option is
     * available in the new hex.
     */
    private boolean useLastDeployElevation(List<ElevationOption> currentOptions,
                                           ElevationOption lastDeploymentOption,
                                           Set<ElevationOption> lastHexDeploymentOptions) {
        return ((lastDeploymentOption != null) &&
                (lastDeploymentOption.type() == DeploymentElevationType.ELEVATIONS_ABOVE) &&
                isHighElevationAvailable(currentOptions, lastDeploymentOption.elevation())) ||
               ((currentOptions.size() <= lastHexDeploymentOptions.size()) &&
                lastHexDeploymentOptions.containsAll(currentOptions) &&
                currentOptions.contains(lastDeploymentOption));
    }

    private boolean isHighElevationAvailable(List<ElevationOption> currentOptions,
                                             int elevation) {
        return currentOptions.stream()
                             .filter(o -> o.type() == DeploymentElevationType.ELEVATIONS_ABOVE)
                             .anyMatch(o -> o.elevation() <= elevation);
    }

    void showCannotDeployHereMessage(Entity entity, Coords coords) {
        String msg = Messages.getString("DeploymentDisplay.cantDeployInto",
                                        entity.getShortName(),
                                        coords.getBoardNum());
        clientgui.addToast(ToastLevel.ERROR, msg, entity);
    }

    /**
     * Prompts the user to select a facing if needed, based on the available facing options. If all 6 facings are valid,
     * no prompt is shown and the current facing is returned. If some facings are restricted, shows a dialog to let the
     * user choose.
     *
     * @param facingOption  The FacingOption containing valid facings, or null if not applicable
     * @param currentFacing The entity's current facing
     * @return The chosen facing (0-5), or -1 if the choice dialog was cancelled
     */
    private int promptForFacingIfNeeded(FacingOption facingOption,
                                        int currentFacing) {
        if (facingOption == null || !facingOption.hasValidFacings()) {
            return currentFacing;
        }

        // All 6 facings valid? Skip the dialog
        if (facingOption.getValidFacingCount() == 6) {
            return currentFacing;
        }

        // Only one choice? Pick it.
        if (facingOption.getValidFacingCount() == 1) {
            return (int) facingOption.getValidFacings().toArray()[0];
        }

        // Show facing choice dialog
        return showFacingChoiceDialog(facingOption);
    }

    public void setStartingFacing(Entity entity,
          List<Player> players, @Nullable Coords sourceCoords) {
        int facing = startingFacing(entity, players, sourceCoords);
        entity.setFacing(facing);
        entity.setSecondaryFacing(facing);
    }

    /**
     * The facing a unit deployed at {@code sourceCoords} (its deployment area's centre when null) starts with: toward
     * the enemy deployment centre when all enemies are one team, otherwise the default for its starting position.
     */
    public static int startingFacing(Entity entity, List<Player> players, @Nullable Coords sourceCoords) {
        int enemyTeamNumber = -1;
        int teamCount = 0;
        List<Player> enemiesList = new ArrayList<>();
        for (Player player : players) {
            if (player.getId() == entity.getOwnerId()) {
                continue;
            }
            if (entity.getOwner().isEnemyOf(player)) {
                enemiesList.add(player);
                if (enemyTeamNumber != player.getTeam()) {
                    enemyTeamNumber = player.getTeam();
                    teamCount++;
                }
            }
        }
        if (teamCount == 1) {
            // All the enemies share the same starting team, and assuming starting position
            int enemyStartingPos = enemiesList.get(0).getStartingPos();
            Coords entityStartingPos =
                  (sourceCoords != null) ? sourceCoords :
                        entity.getGame().getBoard().getDeploymentCenter(entity.getStartingPos());
            Coords enemyDeploymentCenter = entity.getGame().getBoard().getDeploymentCenter(enemyStartingPos);
            int facing = entityStartingPos.direction(enemyDeploymentCenter);
            return facing == -1 ? 0 : facing;
        }
        // With multiple opposing teams, it is likely a free for all, so go with default facing.
        // set facing according to starting position
        return switch (entity.getStartingPos()) {
            case Board.START_W, Board.START_SW -> 1;
            case Board.START_SE, Board.START_E -> 5;
            case Board.START_NE -> 4;
            case Board.START_N -> 3;
            case Board.START_NW -> 2;
            default -> 0;
        };
    }
}
