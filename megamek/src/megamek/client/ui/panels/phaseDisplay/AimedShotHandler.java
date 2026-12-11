/*
 * Copyright (C) 2016-2026 The MegaMek Team. All Rights Reserved.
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

import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.awt.event.ItemEvent;
import java.awt.event.ItemListener;
import java.util.Arrays;

import jakarta.annotation.Nullable;
import megamek.client.ui.Messages;
import megamek.client.ui.clientGUI.ClientGUI;
import megamek.client.ui.clientGUI.boardview.gpu.GpuBoardWindow;
import megamek.client.ui.dialogs.phaseDisplay.AimedShotDialog;
import megamek.client.ui.widget.IndexedRadioButton;
import megamek.common.LosEffects;
import megamek.common.ToHitData;
import megamek.common.battleArmor.BattleArmor;
import megamek.common.compute.AimedShotLocations;
import megamek.common.compute.Compute;
import megamek.common.compute.ComputeSideTable;
import megamek.common.enums.AimingMode;
import megamek.common.equipment.GunEmplacement;
import megamek.common.equipment.WeaponMounted;
import megamek.common.units.AbstractBuildingEntity;
import megamek.common.units.Entity;
import megamek.common.units.LargeSupportTank;
import megamek.common.units.Mek;
import megamek.common.units.SuperHeavyTank;
import megamek.common.units.Tank;
import megamek.common.units.Targetable;

public class AimedShotHandler implements ActionListener, ItemListener {
    private final FiringDisplay firingDisplay;

    private int aimingAt = Entity.LOC_NONE;

    private AimingMode aimingMode = AimingMode.NONE;

    private int partialCover = LosEffects.COVER_NONE;

    private AimedShotDialog asd;

    public AimedShotHandler(FiringDisplay firingDisplay) {
        this.firingDisplay = firingDisplay;
        // ignore
    }

    public void showDialog() {
        if (asd != null) {
            AimingMode oldAimingMode = aimingMode;
            closeDialog();
            aimingMode = oldAimingMode;
        }

        if (!getAimingMode().isNone()) {
            if (!aimsAtLocations(this.firingDisplay.getTarget())) {
                return;
            }
            String[] options = ((Entity) this.firingDisplay.getTarget()).getLocationNames();
            boolean[] enabled = createEnabledMask(options.length);
            if (this.firingDisplay.getTarget() instanceof AbstractBuildingEntity) {
                aimingAt = 0;
            } else if (this.firingDisplay.getTarget() instanceof Mek) {
                if (aimingMode.isImmobile()) {
                    aimingAt = Mek.LOC_HEAD;
                } else if (aimingMode.isTargetingComputer()) {
                    aimingAt = Mek.LOC_CENTER_TORSO;
                }
            } else if (this.firingDisplay.getTarget() instanceof Tank) {
                int side = ComputeSideTable.sideTable(this.firingDisplay.currentEntity(), this.firingDisplay.getTarget());
                if (this.firingDisplay.getTarget() instanceof LargeSupportTank) {
                    if (side == ToHitData.SIDE_FRONT_LEFT) {
                        aimingAt = LargeSupportTank.LOC_FRONT_LEFT;
                    } else if (side == ToHitData.SIDE_FRONT_RIGHT) {
                        aimingAt = LargeSupportTank.LOC_FRONT_RIGHT;
                    } else if (side == ToHitData.SIDE_REAR_RIGHT) {
                        aimingAt = LargeSupportTank.LOC_REAR_RIGHT;
                    } else if (side == ToHitData.SIDE_REAR_LEFT) {
                        aimingAt = LargeSupportTank.LOC_REAR_LEFT;
                    }
                }
                if (side == ToHitData.SIDE_LEFT) {
                    aimingAt = Tank.LOC_LEFT;
                }
                if (side == ToHitData.SIDE_RIGHT) {
                    aimingAt = Tank.LOC_RIGHT;
                }
                if (side == ToHitData.SIDE_REAR) {
                    aimingAt = (this.firingDisplay.getTarget() instanceof LargeSupportTank) ? LargeSupportTank.LOC_REAR
                          : this.firingDisplay.getTarget() instanceof SuperHeavyTank ? SuperHeavyTank.LOC_REAR
                          : Tank.LOC_REAR;
                }
                if (side == ToHitData.SIDE_FRONT) {
                    aimingAt = Tank.LOC_FRONT;
                }
            } else if (this.firingDisplay.getTarget() instanceof BattleArmor) {
                aimingAt = BattleArmor.LOC_TROOPER_1;
            }

            if ((this.firingDisplay.getClientGUI() instanceof ClientGUI gui) && GpuBoardWindow.drawsDialogsFor(gui)) {
                // The native window aims weapon by weapon in its own dialog, and only at a location the player picks:
                // nothing is preselected, so a weapon is assigned without an aimed shot.
                aimingAt = Entity.LOC_NONE;
            } else {
                asd = new AimedShotDialog(
                      this.firingDisplay.getClientGUI().getFrame(),
                      Messages.getString("FiringDisplay.AimedShotDialog.title"),
                      Messages.getString("FiringDisplay.AimedShotDialog.message"),
                      options, enabled, aimingAt,
                      (ClientGUI) this.firingDisplay.getClientGUI(), this.firingDisplay.getTarget(),
                      this, this);

                asd.setVisible(true);
            }
            this.firingDisplay.updateTarget();
        }
    }

    /**
     * Aims at a location of the current target ({@link Entity#LOC_NONE}: no aimed shot), as a choice in the aimed shot
     * dialog does.
     */
    public void aimAt(int location) {
        aimingAt = location;
        this.firingDisplay.updateTarget();
    }

    /**
     * Whether an aimed shot at the target picks one of its locations, as the dialog offers them: a Mek, a tank,
     * battle armor or a building entity, but no gun emplacement.
     */
    public static boolean aimsAtLocations(@Nullable Targetable target) {
        return (target instanceof AbstractBuildingEntity)
              || (((target instanceof Mek) || (target instanceof Tank) || (target instanceof BattleArmor))
              && !target.isBuildingEntityOrGunEmplacement());
    }

    boolean[] createEnabledMask(int length) {
        return enabledMask(firingDisplay.currentEntity(), firingDisplay.getTarget(), aimingMode, partialCover, length);
    }

    /**
     * The locations of the target, {@code length} of them, that an aimed shot of the attacker in that aiming mode may
     * pick through the partial cover the attacker sees ({@code LosEffects.COVER_*} flags), as the dialog enables them.
     */
    public static boolean[] enabledMask(Entity attacker, Targetable target, AimingMode aimingMode, int partialCover,
          int length) {
        boolean[] mask = new boolean[length];

        Arrays.fill(mask, true);

        if (target instanceof AbstractBuildingEntity building) {
            for (int location = 0; location < length; location++) {
                mask[location] = building.getInternal(location) > 0;
            }
            return mask;
        }

        int side = ComputeSideTable.sideTable(attacker, target);

        // on a tank, remove turret if its missing
        // also, remove body
        if (target instanceof Tank) {
            mask[Tank.LOC_BODY] = false;
            Tank tank = (Tank) target;
            if (tank.hasNoTurret()) {
                int turretLoc = tank.getLocTurret();
                mask[turretLoc] = false;
            }
            // remove non-visible sides
            if (target instanceof LargeSupportTank) {
                if (side == ToHitData.SIDE_FRONT) {
                    mask[LargeSupportTank.LOC_FRONT_LEFT] = false;
                    mask[LargeSupportTank.LOC_REAR_LEFT] = false;
                    mask[LargeSupportTank.LOC_REAR_RIGHT] = false;
                    mask[LargeSupportTank.LOC_REAR] = false;
                }
                if (side == ToHitData.SIDE_FRONT_LEFT) {
                    mask[LargeSupportTank.LOC_FRONT_RIGHT] = false;
                    mask[LargeSupportTank.LOC_REAR_LEFT] = false;
                    mask[LargeSupportTank.LOC_REAR_RIGHT] = false;
                    mask[LargeSupportTank.LOC_REAR] = false;
                }
                if (side == ToHitData.SIDE_FRONT_RIGHT) {
                    mask[LargeSupportTank.LOC_FRONT_LEFT] = false;
                    mask[LargeSupportTank.LOC_REAR_LEFT] = false;
                    mask[LargeSupportTank.LOC_REAR_RIGHT] = false;
                    mask[LargeSupportTank.LOC_REAR] = false;
                }
                if (side == ToHitData.SIDE_REAR_RIGHT) {
                    mask[Tank.LOC_FRONT] = false;
                    mask[LargeSupportTank.LOC_FRONT_LEFT] = false;
                    mask[LargeSupportTank.LOC_FRONT_RIGHT] = false;
                    mask[LargeSupportTank.LOC_REAR_LEFT] = false;
                }
                if (side == ToHitData.SIDE_REAR_LEFT) {
                    mask[Tank.LOC_FRONT] = false;
                    mask[LargeSupportTank.LOC_FRONT_LEFT] = false;
                    mask[LargeSupportTank.LOC_FRONT_RIGHT] = false;
                    mask[LargeSupportTank.LOC_REAR_RIGHT] = false;
                }
                if (side == ToHitData.SIDE_REAR) {
                    mask[Tank.LOC_FRONT] = false;
                    mask[LargeSupportTank.LOC_FRONT_LEFT] = false;
                    mask[LargeSupportTank.LOC_FRONT_RIGHT] = false;
                    mask[LargeSupportTank.LOC_REAR_RIGHT] = false;
                }
            } else if (target instanceof SuperHeavyTank) {
                if (side == ToHitData.SIDE_FRONT) {
                    mask[SuperHeavyTank.LOC_FRONT_LEFT] = false;
                    mask[SuperHeavyTank.LOC_REAR_LEFT] = false;
                    mask[SuperHeavyTank.LOC_REAR_RIGHT] = false;
                    mask[SuperHeavyTank.LOC_REAR] = false;
                }
                if (side == ToHitData.SIDE_FRONT_LEFT) {
                    mask[SuperHeavyTank.LOC_FRONT_RIGHT] = false;
                    mask[SuperHeavyTank.LOC_REAR_LEFT] = false;
                    mask[SuperHeavyTank.LOC_REAR_RIGHT] = false;
                    mask[SuperHeavyTank.LOC_REAR] = false;
                }
                if (side == ToHitData.SIDE_FRONT_RIGHT) {
                    mask[SuperHeavyTank.LOC_FRONT_LEFT] = false;
                    mask[SuperHeavyTank.LOC_REAR_LEFT] = false;
                    mask[SuperHeavyTank.LOC_REAR_RIGHT] = false;
                    mask[SuperHeavyTank.LOC_REAR] = false;
                }
                if (side == ToHitData.SIDE_REAR_RIGHT) {
                    mask[Tank.LOC_FRONT] = false;
                    mask[SuperHeavyTank.LOC_FRONT_LEFT] = false;
                    mask[SuperHeavyTank.LOC_FRONT_RIGHT] = false;
                    mask[SuperHeavyTank.LOC_REAR_LEFT] = false;
                }
                if (side == ToHitData.SIDE_REAR_LEFT) {
                    mask[Tank.LOC_FRONT] = false;
                    mask[SuperHeavyTank.LOC_FRONT_LEFT] = false;
                    mask[SuperHeavyTank.LOC_FRONT_RIGHT] = false;
                    mask[SuperHeavyTank.LOC_REAR_RIGHT] = false;
                }
                if (side == ToHitData.SIDE_REAR) {
                    mask[Tank.LOC_FRONT] = false;
                    mask[SuperHeavyTank.LOC_FRONT_LEFT] = false;
                    mask[SuperHeavyTank.LOC_FRONT_RIGHT] = false;
                    mask[SuperHeavyTank.LOC_REAR_RIGHT] = false;
                }
            } else {
                if (side == ToHitData.SIDE_LEFT) {
                    mask[Tank.LOC_RIGHT] = false;
                }
                if (side == ToHitData.SIDE_RIGHT) {
                    mask[Tank.LOC_LEFT] = false;
                }
                if (side == ToHitData.SIDE_REAR) {
                    mask[Tank.LOC_FRONT] = false;
                }
                if (side == ToHitData.SIDE_FRONT) {
                    mask[Tank.LOC_REAR] = false;
                }
            }
        }

        // remove squad location on BAs
        // also remove dead troopers
        if (target instanceof BattleArmor) {
            mask[BattleArmor.LOC_SQUAD] = false;
        }

        // Partial cover hides a Mek's legs, arms and torsos, and the indexes below are Mek locations. A tank or a
        // battle armor squad in cover (a short building, partial water) has fewer locations and none of them are
        // hidden, so the cover rules apply to Meks only.
        if (target instanceof Mek) {
            if ((partialCover & LosEffects.COVER_HORIZONTAL) != 0) {
                mask[Mek.LOC_LEFT_LEG] = false;
                mask[Mek.LOC_RIGHT_LEG] = false;
            }
            if (side == ToHitData.SIDE_FRONT) {
                if ((partialCover & LosEffects.COVER_LOW_LEFT) != 0) {
                    mask[Mek.LOC_RIGHT_LEG] = false;
                }
                if ((partialCover & LosEffects.COVER_LOW_RIGHT) != 0) {
                    mask[Mek.LOC_LEFT_LEG] = false;
                }
                if ((partialCover & LosEffects.COVER_LEFT) != 0) {
                    mask[Mek.LOC_RIGHT_ARM] = false;
                    mask[Mek.LOC_RIGHT_TORSO] = false;
                }
                if ((partialCover & LosEffects.COVER_RIGHT) != 0) {
                    mask[Mek.LOC_LEFT_ARM] = false;
                    mask[Mek.LOC_LEFT_TORSO] = false;
                }
            } else {
                if ((partialCover & LosEffects.COVER_LOW_LEFT) != 0) {
                    mask[Mek.LOC_LEFT_LEG] = false;
                }
                if ((partialCover & LosEffects.COVER_LOW_RIGHT) != 0) {
                    mask[Mek.LOC_RIGHT_LEG] = false;
                }
                if ((partialCover & LosEffects.COVER_LEFT) != 0) {
                    mask[Mek.LOC_LEFT_ARM] = false;
                    mask[Mek.LOC_LEFT_TORSO] = false;
                }
                if ((partialCover & LosEffects.COVER_RIGHT) != 0) {
                    mask[Mek.LOC_RIGHT_ARM] = false;
                    mask[Mek.LOC_RIGHT_TORSO] = false;
                }
            }

        }

        if (aimingMode.isTargetingComputer() && (target instanceof Mek)) {
            // Can't target head with targeting computer (TW p.143).
            mask[Mek.LOC_HEAD] = false;
        }
        return mask;
    }

    public void closeDialog() {
        if (asd != null) {
            aimingAt = Entity.LOC_NONE;
            aimingMode = AimingMode.NONE;
            asd.dispose();
            asd = null;
            this.firingDisplay.updateTarget();
        }
    }

    /**
     * Enables the radiobuttons in the dialog.
     */
    public void setEnableAll(boolean enableAll) {
        if (asd != null) {
            asd.setEnableAll(enableAll);
        }
    }

    public void setPartialCover(int partialCover) {
        this.partialCover = partialCover;
    }

    public int getAimingAt() {
        return aimingAt;
    }

    public AimingMode getAimingMode() {
        return aimingMode;
    }

    /**
     * Returns the name of aimed location.
     */
    public String getAimingLocation() {
        if ((this.firingDisplay.getTarget() != null) && (aimingAt != Entity.LOC_NONE)
              && !getAimingMode().isNone()) {
            if (this.firingDisplay.getTarget() instanceof GunEmplacement) {
                return GunEmplacement.HIT_LOCATION_NAMES[aimingAt];
            } else if (this.firingDisplay.getTarget() instanceof Entity) {
                return ((Entity) this.firingDisplay.getTarget()).getLocationName(aimingAt);
            }
        }
        return null;
    }

    /**
     * Sets the aiming mode, depending on the target and the attacker. Against immobile meks, targeting computer aiming
     * mode will be used if turned on. This is a hack, but it's the resolution suggested by the bug submitter, and I
     * don't think it's half bad.
     */

    public void setAimingMode() {
        aimingMode = aimingMode(this.firingDisplay.currentEntity(), this.firingDisplay.getTarget());
    }

    /** The aiming mode of the attacker against the target, as {@link #setAimingMode()} sets it for the display's. */
    public static AimingMode aimingMode(@Nullable Entity attacker, @Nullable Targetable target) {
        boolean allowAim;

        // Any unit type may aim at an immobile target, battle armor included (TW p.110). Which weapons may aim is
        // decided per weapon in Compute.allowAimedShotWith().

        // TC against a mek, tank or battle armor. Not against a ProtoMek: they are too small for a targeting
        // computer to pick a hit location, though the TC's usual -1 still applies (TW p.185).
        allowAim = ((target != null) && (attacker != null)
              && attacker.hasAimModeTargComp() && ((target instanceof Mek)
              || (target instanceof Tank)
              || (target instanceof BattleArmor)));
        if (allowAim) {
            return AimingMode.TARGETING_COMPUTER;
        }
        // immobile mek or gun emplacement
        allowAim = ((target != null)
              && ((target.isImmobile()
              && ((target instanceof Mek)
              || (target instanceof Tank)))
              || (target.isBuildingEntityOrGunEmplacement())));
        if (allowAim) {
            return AimingMode.IMMOBILE;
        }

        return AimingMode.NONE;
    }

    /**
     * @return if a hit location currently selected.
     */
    public boolean isAimingAtLocation() {
        return aimingAt != Entity.LOC_NONE;
    }

    /**
     * @param weapon the weapon about to fire
     *
     * @return {@code true} if a location is selected and the weapon can reach it (a leg attack only reaches legs)
     */
    public boolean isAimingAtLocationFor(WeaponMounted weapon) {
        return isAimingAtLocation()
              && AimedShotLocations.canAimAt(weapon.getEntity(), weapon.getType(), firingDisplay.getTarget(), aimingAt);
    }

    /**
     * Enables the dialog's locations that the weapon can aim at, or none if no location is selected or the weapon
     * cannot make an aimed shot.
     *
     * @param weapon the selected weapon
     */
    public void setEnableFor(WeaponMounted weapon) {
        if (asd == null) {
            return;
        }
        if (!isAimingAtLocation() || !allowAimedShotWith(weapon)) {
            asd.setEnableAll(false);
            return;
        }
        Targetable target = firingDisplay.getTarget();
        asd.setEnableWhere(location -> AimedShotLocations.canAimAt(weapon.getEntity(), weapon.getType(), target,
              location));
    }

    /**
     * should aimed shots be allowed with the passed weapon
     *
     */
    public boolean allowAimedShotWith(WeaponMounted weapon) {
        return Compute.allowAimedShotWith(weapon, aimingMode);
    }

    /**
     * ActionListener, listens to the button in the dialog.
     */
    @Override
    public void actionPerformed(ActionEvent ev) {
        closeDialog();
    }

    /**
     * ItemListener, listens to the radiobuttons in the dialog.
     */
    @Override
    public void itemStateChanged(ItemEvent ev) {
        IndexedRadioButton icb = (IndexedRadioButton) ev.getSource();
        aimAt(icb.getIndex());
    }
}
