/*
 * Copyright (C) 2000-2011 Ben Mazur (bmazur@sev.org)
 * Copyright (C) 2011-2026 The MegaMek Team. All Rights Reserved.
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
package megamek.client.bot.princess;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.ForkJoinTask;
import java.util.function.IntConsumer;

import megamek.common.units.Entity;
import megamek.common.units.LandAirMek;
import megamek.common.units.Mek;
import megamek.common.units.Tank;
import megamek.common.units.VTOL;
import megamek.logging.MMLogger;

/** One bounded pool for movement and firing calculations across all Princess instances. */
final class PrincessWorkers {
    private static final MMLogger logger = MMLogger.create(PrincessWorkers.class);
    private static final ForkJoinPool WORKERS = new ForkJoinPool(
          Math.clamp(Runtime.getRuntime().availableProcessors() - 1, 1, 3));

    private PrincessWorkers() {
    }

    static int parallelism() {
        return WORKERS.getParallelism();
    }

    static boolean supports(Entity unit) {
        return ((unit instanceof Mek && !(unit instanceof LandAirMek))
              || (unit instanceof Tank && !(unit instanceof VTOL)))
              && !unit.isAirborne() && !unit.isAirborneVTOLorWIGE();
    }

    /** Publish results only on success. Even on failure no worker may outlive the calculation. */
    static boolean calculate(int size, IntConsumer calculation) {
        int batchSize = Math.ceilDiv(size, 4 * WORKERS.getParallelism());
        List<ForkJoinTask<?>> tasks = new ArrayList<>();
        try {
            for (int start = 0; start < size; start += batchSize) {
                int first = start;
                int end = Math.min(size, start + batchSize);
                tasks.add(WORKERS.submit(() -> {
                    for (int i = first; i < end; i++) {
                        calculation.accept(i);
                    }
                }));
            }
            tasks.forEach(ForkJoinTask::join);
            return true;
        } catch (RuntimeException exception) {
            logger.warn("Retrying Princess calculations in order", exception);
            return false;
        } finally {
            tasks.forEach(ForkJoinTask::quietlyJoin);
        }
    }
}
