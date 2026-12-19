/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import com.badlogic.gdx.graphics.g3d.Model;
import com.badlogic.gdx.graphics.g3d.ModelInstance;
import com.badlogic.gdx.graphics.g3d.model.Node;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Quaternion;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.BoundingBox;
import com.badlogic.gdx.math.collision.Ray;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import megamek.client.ui.tileset.EquipmentModelPolicy;
import megamek.client.ui.tileset.UnitModelEquipment;
import megamek.logging.MMLogger;

/** One attachment/fitting implementation for every family, using the actual immutable loadout. */
final class UnitEquipmentAssembly {
    /** Above a family's own spot (10), so a weapon the fist can hold as a gun stays in the fist. */
    private static final int HELD_PRIORITY = 20;
    private static final MMLogger LOGGER = MMLogger.create(UnitEquipmentAssembly.class);
    private static final JsonNode DEFAULT_PLACEMENT = JsonNodeFactory.instance.objectNode();
    private static final Pattern HEAT_SINK = Pattern.compile("(?i)heat ?sink");
    private static final List<String> TORSO = List.of("CT", "LT", "RT");
    private static final String JUMP_JET = "jump-jet";
    /**
     * Legs take vents only on the front, and only on a body that offers a vent spot there (the Griffin's shins):
     * back vents stay on the torso, and a chassis without leg spots is unchanged.
     */
    private static final List<String> LEGS = List.of("LL", "RL");
    /**
     * Arms take vents of their own, apart from the torso's two a face: an arm holding slotted heat sinks shows every
     * vent spot the body offers on it (the Thunderbolt IIC's upper arm and forearm backs). A body without arm spots
     * is unchanged.
     */
    private static final List<String> ARMS = List.of("LA", "RA");
    /** House rule: at most two vents on the front and two on the back. */
    private static final int VENTS_PER_FACE = 2;
    /** Clear space kept around a vent, so a weapon beside it does not sit on its edge. */
    private static final float VENT_MARGIN = .3f;

    /** Pack in the mount's cross-section, so a side-facing gun reserves its width, not its barrel length. */
    private record MountFrame(UnitModelMountArea area, Matrix4 rotation, Matrix4 inverse) {
        MountFrame(Matrix4 socket) {
            this(new UnitModelMountArea(), new Matrix4(socket.getRotation(new Quaternion(), true)));
        }

        MountFrame(UnitModelMountArea area, Matrix4 rotation) {
            this(area, rotation, new Matrix4(rotation).inv());
        }
    }

    /**
     * One real mounted item, even for split criticals or a multi-barrel launcher. Emitter nodes are assembly-local.
     *
     * @param depression visual depression stop in degrees for a pitch-only mount (it clears the hull there)
     * @param spinNode   the rotary barrel cluster that spins about the barrel axis while the weapon fires, if any
     */
    record Binding(int index, String location, String node, String asset, boolean embedded,
          List<UnitModelDescriptor.Emitter> emitters, int memberId, String aimNode, String recoilNode, boolean pitchOnly,
          float depression, String spinNode) {
        static final float DEPRESSION = 20;

        Binding(int index, String location, String node, String asset, boolean embedded,
              List<UnitModelDescriptor.Emitter> emitters, int memberId, String aimNode, String recoilNode, boolean pitchOnly,
              float depression) {
            this(index, location, node, asset, embedded, emitters, memberId, aimNode, recoilNode, pitchOnly, depression, null);
        }

        Binding(int index, String location, String node, String asset, boolean embedded,
              List<UnitModelDescriptor.Emitter> emitters, int memberId, String aimNode, String recoilNode) {
            this(index, location, node, asset, embedded, emitters, memberId, aimNode, recoilNode, false, DEPRESSION);
        }
        Binding(int index, String location, String node, String asset, boolean embedded,
              List<UnitModelDescriptor.Emitter> emitters, int memberId) {
            this(index, location, node, asset, embedded, emitters, memberId, null, null);
        }
        Binding(int index, String location, String node, String asset, boolean embedded,
              List<UnitModelDescriptor.Emitter> emitters) {
            this(index, location, node, asset, embedded, emitters, -1);
        }
        Binding {
            emitters = List.copyOf(emitters);
        }

        /** This binding in a merged model whose nodes {@link UnitEquipmentAssembly#rename} gave {@code prefix}. */
        Binding prefixed(String prefix, int member) {
            return new Binding(index, location, prefix + "-" + node, asset, embedded, emitters.stream()
                  .map(emitter -> new UnitModelDescriptor.Emitter(emitter.id(), prefix + "-" + emitter.node(),
                        emitter.position(), emitter.direction(), emitter.role(), emitter.effect())).toList(), member,
                  aimNode == null ? null : prefix + "-" + aimNode, recoilNode == null ? null : prefix + "-" + recoilNode,
                  pitchOnly, depression, spinNode == null ? null : prefix + "-" + spinNode);
        }

        /** Whether it still works on the unit: operable, in a location neither removed nor wrecked. */
        boolean intact(BoardScene.UnitModel unit) {
            var appearance = unit.state().appearance();
            var effective = memberId < 0 ? appearance : appearance.fighters().get(memberId);
            return effective != null && !effective.inoperableEquipment().contains(index)
                  && !unit.damage().removed().contains(location) && !unit.damage().wrecked().contains(location);
        }
    }

    private record Pending(UnitModelEquipment.Mount mount, UnitModelDescriptor.Hardpoint point,
          JsonNode placement, UnitEquipmentModels.Visual visual, GpuUnitModels.ModularAsset module,
          float scale, float offsetX, float offsetZ) {
        /**
         * A planned mount's {@code offsetX} and {@code offsetZ} move it along its socket's x and z, as a launcher hangs
         * off its arm bracket or stands on its roof posts.
         */
        Pending(UnitModelEquipment.Mount mount, UnitModelDescriptor.Hardpoint point, JsonNode placement,
              UnitEquipmentModels.Visual visual, GpuUnitModels.ModularAsset module) {
            this(mount, point, placement, visual, module, (float) placement.path("scale").asDouble(1),
                  (float) placement.path("offsetX").asDouble(), (float) placement.path("offsetZ").asDouble());
        }
    }

    /** Clear space kept between two stacked neighbours, matching the packer's own gap. */
    private static final float STACK_GAP = .4f;

    private UnitEquipmentAssembly() { }

    static List<Binding> attachAll(GpuUnitModels library, JsonNode descriptor, GpuUnitModels.ModularAsset body,
          UnitModelState.Structure structure, Model assembled) {
        var catalog = new UnitEquipmentModels(library.descriptor(descriptor.required("equipment").asText()));
        // House rule: one jump jet graphic shows that a location has jump jets, however many its unit file lists.
        // The first jet in each location is drawn; the others share its nozzle (see shareJumpJets).
        Map<String, Integer> drawnJets = new HashMap<>();
        List<Pending> sharedJets = new ArrayList<>();
        List<Pending> drawn = new ArrayList<>();
        for (Pending item : prepare(library, descriptor, body, catalog, structure)) {
            if (JUMP_JET.equals(item.mount().family())
                  && drawnJets.putIfAbsent(item.mount().location(), item.mount().index()) != null) {
                sharedJets.add(item);
            } else {
                drawn.add(item);
            }
        }
        // Two held weapons in one hand share its hard point, so the stacking below sets them over-under like a
        // double-barrelled gun, the larger on top, both leaving from the front of the one gun body.
        List<Pending> pending = centreStacks(arrangeBays(library, drawn));
        pending.sort(Comparator.<Pending, Boolean>comparing(item -> !item.placement().path("bay").asBoolean())
              .thenComparing(item -> item.placement().path("family").asText("").isEmpty())
              .thenComparingDouble(item -> -area(item.module().descriptor().bounds()))
              .thenComparingInt(item -> item.mount().index()));
        Map<String, MountFrame> areas = new HashMap<>();
        List<Binding> bindings = new ArrayList<>();
        Set<String> holding = new HashSet<>();
        for (Pending item : pending) {
            if (item.visual().held()) {
                holding.add(item.point().location());
            }
        }
        for (Pending item : pending) {
            attach(library, assembled, item, areas, bindings, holding.contains(item.point().location()));
        }
        warnOverUnitBudget(descriptor, body, pending);
        shareJumpJets(assembled, sharedJets, drawnJets, bindings);
        // An arm holding a gun shows the chassis's gun body in place of its hand; any other arm keeps its hand.
        for (String arm : new String[] { "LA", "RA" }) {
            Node unused = assembled.getNode(arm + (holding.contains(arm) ? "@hand" : "@held"), true);
            if (unused != null) {
                unused.detach();
            }
        }
        chooseVents(descriptor, structure, assembled, bindings);
        return bindings;
    }

    /**
     * Warns when the fitted equipment pushes a level over its {@link UnitModelDescriptor#UNIT_TRIANGLE_BUDGETS budget}.
     * A high-detail body already over the target on its own would give the same warning on every loadout.
     * The unit is drawn in full. A level is only
     * checked when the body authors it: a body without its own LOD1 or LOD2 never draws at that budget. Equipment
     * without a level of its own counts at its nearest more detailed one. Jump jets sharing a drawn nozzle add no
     * geometry and are not counted.
     *
     * @param descriptor the unit's assembly descriptor, which names its body
     * @param body       the bare body
     * @param drawn      the equipment modules attached to the unit
     */
    private static void warnOverUnitBudget(JsonNode descriptor, GpuUnitModels.ModularAsset body, List<Pending> drawn) {
        List<Integer> budgets = UnitModelDescriptor.UNIT_TRIANGLE_BUDGETS;
        for (int level = 0; level < budgets.size(); level++) {
            boolean isAuthoredLevel = (level == 0) || (body.model(level) != body.model(level - 1));
            if (!isAuthoredLevel || body.triangles(level) > budgets.get(level)) {
                continue;
            }
            int equipment = 0;
            for (Pending item : drawn) {
                equipment += item.module().triangles(level);
            }
            int total = body.triangles(level) + equipment;
            if (total > budgets.get(level)) {
                LOGGER.warn("[UnitBudget] {}: LOD{} draws {} triangles (body {} + {} fitted modules {}), over the"
                            + " {} budget; drawn anyway", descriptor.path("body").asText("?"), level, total,
                      body.triangles(level), drawn.size(), equipment, budgets.get(level));
            }
        }
    }

    /**
     * Weapons first, vents after. The body offers vent spots: the ones the chassis author drew, listed first, and
     * spares on the flat of each torso face. Vents go in the torsos holding this variant's slotted heat sinks (and on
     * the front, in legs holding them when the body offers a spot on that leg), the two
     * with the most, or both in one when only one holds any; a variant whose sinks all sit in the engine keeps the
     * author's vents where the author put them. Each vent takes the first spot of its torso that no weapon covers and
     * no other vent has taken. A vent with no free spot is left off, and every unused spot is removed. An arm holding
     * heat sinks keeps every uncovered vent spot the body offers on it, outside that count (see ARMS).
     */
    private static void chooseVents(JsonNode descriptor, UnitModelState.Structure structure, Model assembled,
          List<Binding> bindings) {
        JsonNode vents = descriptor.get("vents");
        if (vents == null) {
            return;
        }
        assembled.calculateTransforms();
        List<BoundingBox> weapons = new ArrayList<>();
        for (Binding binding : bindings) {
            Node node = binding.embedded() ? null : assembled.getNode(binding.node(), true);
            if (node != null) {
                BoundingBox box = new BoundingBox().inf();
                node.extendBoundingBox(box, true);
                if (box.isValid()) {
                    weapons.add(box);
                }
            }
        }
        Map<String, Integer> sinks = new HashMap<>();
        Set<String> sinkArms = new HashSet<>();
        for (var mount : structure.equipment()) {
            if (!HEAT_SINK.matcher(mount.internalName()).find()) {
                continue;
            }
            if (TORSO.contains(mount.location()) || LEGS.contains(mount.location())) {
                sinks.merge(mount.location(), 1, Integer::sum);
            } else if (ARMS.contains(mount.location())) {
                // Counted apart, so arm sinks neither change the torso's vents nor switch off the author's defaults.
                sinkArms.add(mount.location());
            }
        }
        Set<String> kept = new HashSet<>();
        for (String side : new String[] { "front", "rear" }) {
            List<BoundingBox> placed = new ArrayList<>();
            for (String location : ventLocations(descriptor, vents, side, sinks)) {
                boolean found = false;
                for (JsonNode vent : vents) {
                    String name = vent.required("node").asText();
                    if (!side.equals(vent.required("side").asText()) || !location.equals(vent.required("location").asText())
                          || kept.contains(name)) {
                        continue;
                    }
                    BoundingBox box = ventBox(assembled, vent);
                    if (box == null || overlapsAny(box, weapons)) {
                        LOGGER.debug("Vent spot {} is covered by a weapon", name);
                        continue;
                    }
                    if (overlapsAny(box, placed)) {
                        LOGGER.debug("Vent spot {} is taken by another vent", name);
                        continue;
                    }
                    kept.add(name);
                    placed.add(box);
                    found = true;
                    LOGGER.debug("Vent kept at {} ({} {}, {})", name, location, side,
                          vent.path("authored").asBoolean() ? "authored spot" : "spare spot");
                    break;
                }
                if (!found) {
                    LOGGER.debug("Vent for {} {} left off: every spot is covered", location, side);
                }
            }
        }
        for (JsonNode vent : vents) {
            String location = vent.required("location").asText();
            if (!ARMS.contains(location)) {
                continue;
            }
            String name = vent.required("node").asText();
            if (!sinkArms.contains(location)) {
                LOGGER.debug("Arm vent spot {} left off: {} slots no heat sinks", name, location);
                continue;
            }
            BoundingBox box = ventBox(assembled, vent);
            if (box == null || overlapsAny(box, weapons)) {
                LOGGER.debug("Arm vent spot {} is covered by a weapon", name);
                continue;
            }
            kept.add(name);
            LOGGER.debug("Vent kept at {} ({} arm, {})", name, location, vent.required("side").asText());
        }
        for (JsonNode vent : vents) {
            String name = vent.required("node").asText();
            Node node = assembled.getNode(name, true);
            if (node != null && !kept.contains(name)) {
                node.detach();
            }
        }
    }

    /**
     * The torso each vent on this face belongs in, one entry per vent. The torsos with the most slotted heat sinks
     * win; with none slotted, the author's own vents keep their places.
     */
    static List<String> ventLocations(JsonNode descriptor, JsonNode vents, String side,
          Map<String, Integer> sinks) {
        List<String> wanted = new ArrayList<>();
        if (sinks.isEmpty()) {
            // A chassis can keep its author's vents to some faces only, as the Panther keeps them to its back.
            JsonNode defaults = descriptor.get("ventDefaultSides");
            if (defaults != null && defaults.valueStream().noneMatch(item -> side.equals(item.asText()))) {
                return wanted;
            }
            for (JsonNode vent : vents) {
                // An arm's vents show only for the heat sinks in that arm (see ARMS), never as a default.
                if (side.equals(vent.required("side").asText()) && vent.path("authored").asBoolean()
                      && !ARMS.contains(vent.required("location").asText()) && wanted.size() < VENTS_PER_FACE) {
                    wanted.add(vent.required("location").asText());
                }
            }
            return wanted;
        }
        List<String> ranked = new ArrayList<>(TORSO);
        if ("front".equals(side)) {
            for (String leg : LEGS) {
                if (hasSpot(vents, side, leg)) {
                    ranked.add(leg);
                }
            }
        }
        ranked.removeIf(location -> !sinks.containsKey(location));
        ranked.sort(Comparator.comparingInt(location -> -sinks.get(location)));
        for (String location : ranked) {
            if (wanted.size() < VENTS_PER_FACE) {
                wanted.add(location);
            }
        }
        if (wanted.size() == 1) {
            wanted.add(wanted.getFirst());
        }
        return wanted;
    }

    /**
     * Binds each jump jet that is not drawn to the one drawn jet of its location. It gets an empty node of its own
     * inside the drawn jet, so a destroyed extra jet never wrecks the shared graphic, and it keeps its own exhaust
     * emitters at the drawn jet's nozzle, so every working jet still shows its exhaust when the unit jumps.
     */
    private static void shareJumpJets(Model assembled, List<Pending> sharedJets, Map<String, Integer> drawnJets,
          List<Binding> bindings) {
        for (Pending extra : sharedJets) {
            int drawnIndex = drawnJets.get(extra.mount().location());
            Binding shown = null;
            for (Binding binding : bindings) {
                if (binding.index() == drawnIndex) {
                    shown = binding;
                    break;
                }
            }
            Node parent = shown == null ? null : assembled.getNode(shown.node(), true);
            if (parent == null) {
                LOGGER.warn("Jump jet {} has no drawn jet in {} to share", extra.mount().index(),
                      extra.mount().location());
                continue;
            }
            Node placement = new Node();
            placement.id = extra.point().location() + "-equipment-" + extra.mount().index();
            parent.addChild(placement);
            bindings.add(new Binding(extra.mount().index(), extra.mount().location(), placement.id, shown.asset(),
                  true, shown.emitters()));
        }
    }

    private static boolean hasSpot(JsonNode vents, String side, String location) {
        for (JsonNode vent : vents) {
            if (side.equals(vent.required("side").asText()) && location.equals(vent.required("location").asText())) {
                return true;
            }
        }
        return false;
    }

    private static BoundingBox ventBox(Model assembled, JsonNode vent) {
        Node node = assembled.getNode(vent.required("node").asText(), true);
        if (node == null) {
            return null;
        }
        return new BoundingBox(vector(vent.required("min")).sub(VENT_MARGIN, 0, VENT_MARGIN),
              vector(vent.required("max")).add(VENT_MARGIN, 0, VENT_MARGIN)).mul(node.globalTransform);
    }

    private static Vector3 vector(JsonNode values) {
        return new Vector3((float) values.required(0).asDouble(), (float) values.required(1).asDouble(),
              (float) values.required(2).asDouble());
    }

    private static boolean overlapsAny(BoundingBox box, List<BoundingBox> others) {
        for (BoundingBox other : others) {
            if (box.intersects(other)) {
                return true;
            }
        }
        return false;
    }


    private static List<Pending> prepare(GpuUnitModels library, JsonNode descriptor, GpuUnitModels.ModularAsset body,
          UnitEquipmentModels catalog, UnitModelState.Structure structure) {
        Map<String, UnitModelDescriptor.Hardpoint> points = new HashMap<>();
        body.descriptor().hardpoints().forEach(point -> points.put(point.id(), point));
        List<UnitModelEquipment.Mount> equipment = new ArrayList<>(structure.equipment());
        // Entity's external light is separate from Mounted searchlights. Give each physical source one binding.
        if (structure.externalSearchlight()) {
            var point = points.get("external-searchlight");
            if (point != null) {
                equipment.add(new UnitModelEquipment.Mount(-1, "Searchlight", point.location(), "", false, false, 0,
                      EquipmentModelPolicy.OPTIONAL_MISC, "internal", List.of()));
            }
        }
        equipment.sort(Comparator.comparingInt(UnitModelEquipment.Mount::index));
        List<Pending> pending = new ArrayList<>();
        Set<Integer> seen = new HashSet<>();
        Map<String, Integer> counters = new HashMap<>();
        for (var mount : equipment) {
            var visual = catalog.resolve(mount, DEFAULT_PLACEMENT);
            if (visual == null || !seen.add(mount.index())) {
                continue;
            }
            if (structure.anatomy() != null && "partial-wing".equals(visual.family())) {
                var module = library.modular(visual.asset());
                if (validModule(module, mount)) {
                    pending.add(partialWing(body, mount, visual, module));
                }
                continue;
            }
            Pending ruled = ruled(library, descriptor, points, catalog, mount);
            if (ruled != null) {
                pending.add(ruled);
                continue;
            }
            String location = attachmentLocation(structure.anatomy(), mount);
            String form = armForm(structure.anatomy(), location);
            List<JsonNode> candidates = new ArrayList<>();
            int best = Integer.MIN_VALUE;
            for (JsonNode settings : descriptor.get("mounts")) {
                if (settings.has("equipmentIndex") && settings.required("equipmentIndex").asInt() != mount.index()) {
                    continue;
                }
                var point = points.get(settings.required("hardpoint").asText());
                if (point == null) {
                    throw new IllegalArgumentException("Mount preference references a missing hardpoint");
                }
                String family = settings.path("family").asText("");
                String requiredForm = settings.path("form").asText("");
                String role = switch (mount.policy()) {
                    case PHYSICAL_WEAPON -> "physical";
                    case OPTIONAL_MISC -> "misc";
                    default -> "weapon";
                };
                boolean anyLocation = point.location().equals("*");
                if ((!anyLocation && !point.location().equals(location))
                      || !point.side().equals(mount.rear() ? "rear" : "front")
                      || !point.roles().contains(role) || (!family.isEmpty() && !family.equals(visual.family()))
                      || (!requiredForm.isEmpty() && !requiredForm.equals(form))) {
                    continue;
                }
                int priority = (anyLocation ? -1000 : 0) + (requiredForm.isEmpty() ? 0 : 100) + (family.isEmpty() ? 0 : 10)
                      + heldPriority(catalog, mount, settings);
                if (priority > best) {
                    candidates.clear();
                    best = priority;
                }
                if (priority == best) {
                    candidates.add(settings);
                }
            }
            if (candidates.isEmpty()) {
                if (!mount.policy().allowsFallback()) {
                    LOGGER.warn("No optional equipment socket for {} at {}", mount.internalName(), mount.location());
                    continue;
                }
                throw new IllegalArgumentException("No hardpoint for " + mount.internalName() + " at " + mount.location());
            }
            String bank = location + ":" + mount.rear() + ":" + visual.family() + ":" + form;
            int slot = counters.merge(bank, 1, Integer::sum) - 1;
            JsonNode settings = candidates.get(Math.min(slot, candidates.size() - 1));
            visual = catalog.resolve(mount, settings);
            GpuUnitModels.ModularAsset module = library.modular(visual.asset());
            if (!validModule(module, mount)) {
                String fallback = catalog.fallback(mount);
                if (fallback == null) {
                    continue;
                }
                LOGGER.warn("Missing valid mesh/emitter for {}; using its weapon-family fallback", mount.internalName());
                visual = new UnitEquipmentModels.Visual(fallback, null, visual.family(), true);
                module = library.modular(fallback);
            }
            if (!validModule(module, mount)) {
                throw new IllegalArgumentException("Missing equipment mesh for " + mount.internalName());
            }
            if (visual.fallback()) {
                LOGGER.warn("Using equipment fallback for {} at {}", mount.internalName(), mount.location());
            }
            var point = points.get(settings.required("hardpoint").asText());
            if (point.location().equals("*")) {
                point = new UnitModelDescriptor.Hardpoint(point.id() + ":" + location, location, point.side(),
                      point.node(), point.position(), point.rotation(), point.size(), point.minScale(), point.maxScale(), point.roles());
            }
            pending.add(new Pending(mount, point, settings, visual, module));
        }
        return pending;
    }

    /**
     * A hand that can hold this weapon as a gun outranks every other spot on its arm, even one the chassis keeps for
     * the weapon's family: a large laser stays in the fist while the chassis's forearm laser spots take the medium
     * lasers, which have no held shape.
     *
     * @return {@link #HELD_PRIORITY} for a held-gun mount that draws this weapon as a held gun, otherwise {@code 0}
     */
    private static int heldPriority(UnitEquipmentModels catalog, UnitModelEquipment.Mount mount, JsonNode settings) {
        if (!UnitEquipmentModels.HELD.equals(settings.path("profile").asText(""))) {
            return 0;
        }
        var held = catalog.resolve(mount, settings);
        return ((held != null) && held.held()) ? HELD_PRIORITY : 0;
    }

    /**
     * A chassis rule draws one weapon with another weapon's art at a spot of its own, whichever location carries it:
     * every Atlas LRM 20 is drawn as a five-tube rack stood on the waist. The weapon keeps its own location, so it
     * still goes with that location when the location is destroyed.
     *
     * @return the placed weapon, or {@code null} when no rule of this chassis covers it
     */
    private static Pending ruled(GpuUnitModels library, JsonNode descriptor,
          Map<String, UnitModelDescriptor.Hardpoint> points, UnitEquipmentModels catalog, UnitModelEquipment.Mount mount) {
        JsonNode rules = descriptor.get("rules");
        if (rules == null || mount.rear()) {
            return null;
        }
        for (JsonNode rule : rules) {
            String exclude = rule.path("exclude").asText("");
            if (!Pattern.compile(rule.required("match").asText()).matcher(mount.internalName()).find()
                  || (!exclude.isEmpty() && Pattern.compile(exclude).matcher(mount.internalName()).find())) {
                continue;
            }
            JsonNode placement = rule.get("placement");
            var drawnAs = new UnitModelEquipment.Mount(mount.index(), rule.required("drawAs").asText(), mount.location(),
                  mount.secondLocation(), mount.rear(), mount.omniPod(), mount.size(), mount.policy(), mount.family(),
                  mount.members(), mount.guided());
            var visual = catalog.resolve(drawnAs, placement);
            GpuUnitModels.ModularAsset module = visual == null ? null : library.modular(visual.asset());
            var point = points.get(placement.required("hardpoint").asText());
            if (point == null || !validModule(module, mount)) {
                LOGGER.warn("Chassis rule for {} has no usable art or spot; placing it normally", mount.internalName());
                return null;
            }
            LOGGER.debug("Chassis rule draws {} at {} as {}", mount.internalName(), point.id(), drawnAs.internalName());
            return new Pending(mount, point, placement, visual, module);
        }
        return null;
    }

    /** A spreadable wing is one paired assembly on the back, independent of its first critical-slot location. */
    private static Pending partialWing(GpuUnitModels.ModularAsset body, UnitModelEquipment.Mount mount,
          UnitEquipmentModels.Visual visual, GpuUnitModels.ModularAsset module) {
        String torso = body.descriptor().joints().get("torso");
        var torsoTransform = body.model().getNode(torso).globalTransform;
        var bodyBounds = body.descriptor().bounds();
        var position = torsoTransform.getTranslation(new Vector3());
        position.set(position.x, bodyBounds.min().get(1) - 1,
              bodyBounds.min().get(2) + (bodyBounds.max().get(2) - bodyBounds.min().get(2)) * .7f);
        // Reuse the torso mount's height, then find the actual back surface (also for tapered/air-Mek bodies).
        body.descriptor().hardpoints().stream().filter(point -> point.location().equals("CT") && point.side().equals("rear"))
              .findFirst().ifPresent(point -> position.z = UnitModelDescriptor.vector(point.position())
                    .mul(body.model().getNode(point.node()).globalTransform).z);
        float distance = new UnitPicking().distance(GpuUnitInstance.pose(new ModelInstance(body.model())),
              new Ray(position, Vector3.Y));
        position.y += Float.isFinite(distance) ? (float) Math.sqrt(distance) : 1;
        position.mul(new Matrix4(torsoTransform).inv());
        var wing = module.descriptor().bounds();
        float span = (bodyBounds.max().get(0) - bodyBounds.min().get(0)) * 1.2f;
        float scale = span / (wing.max().get(0) - wing.min().get(0));
        var point = new UnitModelDescriptor.Hardpoint("partial-wing", mount.location(), "rear", torso,
              List.of(position.x, position.y, position.z), List.of(0f, 0f, 0f, 1f),
              List.of(span + 1, (wing.max().get(1) - wing.min().get(1)) * scale + 1,
                    (wing.max().get(2) - wing.min().get(2)) * scale + 1), scale, scale, List.of("misc"));
        return new Pending(mount, point, DEFAULT_PLACEMENT, visual, module, scale, 0, 0);
    }

    /**
     * @param holdingGun {@code true} when this arm holds a gun, so the chassis's gun body stands where the fist was
     */
    private static void attach(GpuUnitModels library, Model assembled, Pending item,
          Map<String, MountFrame> areas, List<Binding> bindings, boolean holdingGun) {
        var point = item.point();
        Node hand = !holdingGun && "hand-prop-v1".equals(item.module().descriptor().rig())
              ? assembled.getNode(point.location() + "@hand") : null;
        Node parent = hand == null ? assembled.getNode(point.node()) : hand;
        Matrix4 socket = new Matrix4(parent.globalTransform);
        if (holdingGun) {
            // Every weapon in a hand that holds a gun leaves from the front face of the gun body, not the centre of
            // the fist: the held barrel, and any other weapon in that hand, which would otherwise sit buried inside
            // the body. Weapons on the arm's other sockets carry no step and stay put. The step is in the arm's own
            // frame, before the socket's aim is applied.
            JsonNode step = item.placement().get("heldOffset");
            if (step != null) {
                socket.translate(vector(step));
            }
        }
        if (hand != null) {
            // Meshes can share their elbow's pivot. A lowered arm and a forward arm hold the same prop
            // across the palm, perpendicular to the visible forearm in the hand's local YZ plane.
            var palm = UnitBounds.subtree(hand).getCenter(new Vector3());
            socket.setTranslation(palm);
            var forearm = assembled.getNode(point.location() + "@forearm");
            if (forearm != null) {
                var reach = palm.sub(UnitBounds.subtree(forearm).getCenter(new Vector3())).unrotate(socket);
                socket.rotateRad(Vector3.X, (float) Math.atan2(reach.y, -reach.z));
            }
        } else {
            socket.mul(point.transform());
            // The packer steps x and z. A planned offsetY aligns a module's rear face.
            socket.translate(item.offsetX(), (float) item.placement().path("offsetY").asDouble(), item.offsetZ());
        }
        float scale = item.scale();
        if (!Float.isFinite(scale) || scale <= 0 || scale > point.maxScale()) {
            throw new IllegalArgumentException("Invalid mount scale: " + point.id());
        }
        // Wings span the torso and clear its rear face; they must not compete with guns or exhaust for face space.
        // A chassis rule's spot is its own, so it neither takes room from nor gives room to that location's face.
        // A held gun's barrel leaves the gun body's own face, ahead of the arm, so the weapons on the forearm behind
        // it cannot crowd it off that face (or out of sight).
        boolean isPartialWing = point.id().equals("partial-wing");
        boolean isChassisRule = item.placement().path("rule").asBoolean();
        boolean isHeldBarrel = item.visual().held();
        var area = (hand != null || isPartialWing || isChassisRule || isHeldBarrel)
              ? new MountFrame(socket)
              // Two locations can share one face, as a Locust's head and centre weapons share its chin turret; the
              // packer then keeps them apart instead of drawing one over the other.
              : areas.computeIfAbsent(item.placement().path("area").asText(point.location()) + ":" + point.side(),
                    ignored -> new MountFrame(socket));
        var module = item.module();
        String moduleAsset = item.visual().asset();
        Vector3 size = new Vector3();
        Vector3 center = new Vector3();
        Matrix4 transform = moduleTransform(socket, item, module, scale);
        UnitModelMountArea.Fit fit = fit(area, module, transform, item, scale, center, size);
        if (fit == null && item.visual().compact() != null) {
            var compact = library.modular(item.visual().compact());
            if (validModule(compact, item.mount())) {
                module = compact;
                moduleAsset = item.visual().compact();
                transform = moduleTransform(socket, item, module, scale);
                fit = fit(area, module, transform, item, scale, center, size);
            }
        }
        String prefix = point.location() + "-equipment-" + item.mount().index();
        Node placement = new Node();
        placement.id = prefix;
        boolean embedded = fit == null;
        if (embedded) {
            LOGGER.warn("No mesh space for {} at {}; retaining its embedded emitter binding",
                  item.mount().internalName(), point.id());
            transform = socket;
        } else {
            // Scale about the socket, then move the projected footprint to the free position.
            Vector3 origin = socket.getTranslation(new Vector3()).mul(area.inverse());
            transform.scale(fit.scale(), fit.scale(), fit.scale());
            // Recess depth is part of the installation, so it scales around the socket
            // together with the weapon when the area fitter selects a smaller size.
            Vector3 socketPosition = socket.getTranslation(new Vector3());
            transform.setTranslation(transform.getTranslation(new Vector3()).sub(socketPosition)
                  .scl(fit.scale()).add(socketPosition));
            Vector3 shiftedCenter = new Vector3(center).sub(origin).scl(fit.scale()).add(origin);
            transform.trn(new Vector3(fit.x() - shiftedCenter.x, 0, fit.z() - shiftedCenter.z).rot(area.rotation()));
        }
        Matrix4 local = new Matrix4(parent.globalTransform).inv().mul(transform);
        local.getTranslation(placement.translation);
        local.getRotation(placement.rotation, true);
        local.getScale(placement.scale);
        parent.addChild(placement);
        List<UnitModelDescriptor.Emitter> emitters = new ArrayList<>();
        if (embedded) {
            for (var emitter : module.descriptor().emitters()) {
                emitters.add(new UnitModelDescriptor.Emitter(emitter.id(), placement.id, List.of(0f, .1f, 0f),
                      emitter.direction(), emitter.role(), emitter.effect()));
            }
        } else {
            var instance = new ModelInstance(module.model());
            for (Node node : instance.nodes) {
                rename(node, prefix);
                placement.addChild(node);
            }
            for (var emitter : module.descriptor().emitters()) {
                emitters.add(new UnitModelDescriptor.Emitter(emitter.id(), prefix + "-" + emitter.node(),
                      emitter.position(), emitter.direction(), emitter.role(), emitter.effect()));
            }
        }
        boolean articulated = !embedded && "equipment-v1".equals(module.descriptor().rig());
        var joints = module.descriptor().joints();
        bindings.add(new Binding(item.mount().index(), item.mount().location(), placement.id, moduleAsset,
              embedded, emitters, -1,
              articulated && joints.containsKey("aim") ? prefix + "-" + joints.get("aim") : null,
              articulated && joints.containsKey("recoil") ? prefix + "-" + joints.get("recoil") : null,
              articulated && joints.containsKey("elevation"),
              (float) item.placement().path("depression").asDouble(Binding.DEPRESSION),
              articulated && joints.containsKey("spin") ? prefix + "-" + joints.get("spin") : null));
    }

    /** A bay's launchers are sized together, so its first large launcher cannot consume every remaining slot. */
    /**
     * Centres the weapons that share one hard point on that point's facing. Without this the first
     * weapon takes the socket and the rest are pushed clear of it, so a pair hangs below the middle
     * of its facing instead of straddling it. The largest sits at the top of the stack.
     */
    private static List<Pending> centreStacks(List<Pending> pending) {
        Map<String, List<Pending>> stacks = new java.util.LinkedHashMap<>();
        List<Pending> result = new ArrayList<>();
        for (Pending item : pending) {
            // A bay already arranged its own rows and carries the offsets for them.
            if (item.placement().path("bay").asBoolean()) {
                result.add(item);
            } else {
                stacks.computeIfAbsent(item.point().id(), ignored -> new ArrayList<>()).add(item);
            }
        }
        for (List<Pending> stack : stacks.values()) {
            if (stack.size() < 2) {
                result.addAll(stack);
                continue;
            }
            stack.sort(Comparator.comparingDouble((Pending item) -> -area(item.module().descriptor().bounds()))
                  .thenComparingInt(item -> item.mount().index()));
            if ("rows".equals(stack.getFirst().placement().path("stack").asText(""))) {
                result.addAll(inRows(stack));
                continue;
            }
            float gap = stackGap(stack.getFirst().placement());
            float totalHeight = gap * (stack.size() - 1);
            for (Pending item : stack) {
                totalHeight += dimension(item, 2);
            }
            float z = totalHeight / 2;
            for (Pending item : stack) {
                float height = dimension(item, 2);
                z -= height / 2;
                result.add(new Pending(item.mount(), item.point(), item.placement(), item.visual(), item.module(),
                      item.scale(), item.offsetX(), item.offsetZ() + z));
                z -= height / 2 + gap;
            }
        }
        return result;
    }

    /**
     * The room between weapons sharing a hard point. A chassis can set its own for a location (stackGap), so a group
     * on a small pod packs tighter; a negative gap lets rounded weapons nest into each other's bounding boxes.
     */
    static float stackGap(JsonNode placement) {
        return (float) placement.path("stackGap").asDouble(STACK_GAP);
    }

    /**
     * How wide one row of weapons may run before the next starts below it. By default the hard point's face width; a
     * chassis can set its own (rowWidth) to shape a group, such as a large laser alone over a pair, without narrowing
     * the face every weapon is fitted to.
     */
    static float rowWidth(JsonNode placement, float faceWidth) {
        return (float) placement.path("rowWidth").asDouble(faceWidth);
    }

    /**
     * Lays the weapons sharing a hard point out in rows, side by side, as a chassis asks for with a stack setting of
     * "rows": a pair of lasers on a gun pod sits across its face rather than one above the other. A row takes weapons,
     * largest first, while they fit the face's width, and the next starts below it. The block is centred on the face,
     * each row across it, and each row runs outward from the centre line so the left and right sides mirror.
     */
    private static List<Pending> inRows(List<Pending> stack) {
        float faceWidth = rowWidth(stack.getFirst().placement(), stack.getFirst().point().size().get(0));
        float gap = stackGap(stack.getFirst().placement());
        List<List<Pending>> rows = new ArrayList<>();
        List<Pending> row = new ArrayList<>();
        float rowWidth = 0;
        for (Pending item : stack) {
            float width = dimension(item, 0);
            if (!row.isEmpty() && rowWidth + gap + width > faceWidth) {
                rows.add(row);
                row = new ArrayList<>();
                rowWidth = 0;
            }
            rowWidth += (row.isEmpty() ? 0 : gap) + width;
            row.add(item);
        }
        rows.add(row);
        float totalHeight = gap * (rows.size() - 1);
        for (List<Pending> line : rows) {
            totalHeight += rowHeight(line);
        }
        // A face's x runs the same world direction on both sides of the Mek, so the left side lays its row the
        // other way to run outward from the centre line too.
        boolean left = stack.getFirst().point().location().startsWith("L");
        List<Pending> result = new ArrayList<>();
        float z = totalHeight / 2;
        for (List<Pending> line : rows) {
            float height = rowHeight(line);
            z -= height / 2;
            float width = gap * (line.size() - 1);
            for (Pending item : line) {
                width += dimension(item, 0);
            }
            float x = -width / 2;
            for (Pending item : line) {
                float itemWidth = dimension(item, 0);
                float offset = x + itemWidth / 2;
                result.add(new Pending(item.mount(), item.point(), item.placement(), item.visual(), item.module(),
                      item.scale(), item.offsetX() + (left ? -offset : offset), item.offsetZ() + z));
                x += itemWidth + gap;
            }
            z -= height / 2 + gap;
        }
        return result;
    }

    private static float rowHeight(List<Pending> row) {
        float height = 0;
        for (Pending item : row) {
            height = Math.max(height, dimension(item, 2));
        }
        return height;
    }

    private static List<Pending> arrangeBays(GpuUnitModels library, List<Pending> pending) {
        Map<String, List<Pending>> bays = new java.util.LinkedHashMap<>();
        List<Pending> result = new ArrayList<>();
        for (var item : pending) {
            if (item.placement().path("bay").asBoolean()) {
                bays.computeIfAbsent(item.point().id(), ignored -> new ArrayList<>()).add(item);
            } else {
                result.add(item);
            }
        }
        for (var bay : bays.values()) {
            int columns = bay.size() <= 2 ? 1
                  : Math.min(bay.size(), bay.getFirst().placement().path("bayColumns").asInt(1));
            float fit = bayFit(bay, columns);
            float initialFit = fit;
            if (bay.stream().anyMatch(item -> item.scale() * initialFit < item.point().minScale())) {
                for (int index = 0; index < bay.size(); index++) {
                    var item = bay.get(index);
                    if (item.visual().compact() != null) {
                        var compact = library.modular(item.visual().compact());
                        if (validModule(compact, item.mount())) {
                            var visual = new UnitEquipmentModels.Visual(item.visual().compact(), null,
                                  item.visual().family(), item.visual().fallback());
                            bay.set(index, new Pending(item.mount(), item.point(), item.placement(), visual, compact));
                        }
                    }
                }
                fit = bayFit(bay, columns);
            }
            float[] heights = bayHeights(bay, columns);
            float width = (float) bay.stream().mapToDouble(item -> dimension(item, 0)).max().orElse(0) * fit;
            float totalHeight = .4f * (heights.length - 1);
            for (float height : heights) {
                totalHeight += height * fit;
            }
            // A standing bay rests on its socket, as a Griffin's launcher drum sits on its shoulder: the stack builds
            // upward from the socket, so a launcher of any size touches the surface. Otherwise it is centred on it.
            boolean standing = bay.getFirst().placement().path("stand").asBoolean();
            float z = standing ? 0 : -totalHeight / 2;
            for (int row = 0; row < heights.length; row++) {
                int count = Math.min(columns, bay.size() - row * columns);
                for (int col = 0; col < count; col++) {
                    var item = bay.get(row * columns + col);
                    // If even compact modules exceed the authored minimum, the normal fitter retains explicit emitters.
                    float scale = Math.max(item.point().minScale(), item.scale() * fit);
                    result.add(new Pending(item.mount(), item.point(), item.placement(), item.visual(), item.module(),
                          scale, (col - (count - 1) / 2f) * (width + .4f), z + heights[row] * fit / 2));
                }
                z += heights[row] * fit + .4f;
            }
        }
        return result;
    }

    private static boolean validModule(GpuUnitModels.ModularAsset module, UnitModelEquipment.Mount mount) {
        return module != null && "equipment".equals(module.descriptor().kind())
              && (!mount.policy().allowsFallback() || !module.descriptor().emitters().isEmpty());
    }

    private static float dimension(Pending item, int axis) {
        var size = restBounds(item.module(), item.placement().get("omit")).getDimensions(new Vector3());
        return (axis == 0 ? size.x : axis == 1 ? size.y : size.z) * item.scale();
    }

    private static float[] bayHeights(List<Pending> bay, int columns) {
        float[] heights = new float[(bay.size() + columns - 1) / columns];
        for (int index = 0; index < bay.size(); index++) {
            heights[index / columns] = Math.max(heights[index / columns], dimension(bay.get(index), 2));
        }
        return heights;
    }

    private static float bayFit(List<Pending> bay, int columns) {
        float[] heights = bayHeights(bay, columns);
        float height = 0;
        for (float row : heights) {
            height += row;
        }
        float width = (float) bay.stream().mapToDouble(item -> dimension(item, 0)).max().orElseThrow() * columns;
        var bounds = bay.getFirst().point().size();
        return Math.max(0, Math.min(1, Math.min((bounds.get(0) - .4f * (columns - 1)) / width,
              (bounds.get(2) - .4f * (heights.length - 1)) / height)));
    }

    private static UnitModelMountArea.Fit fit(MountFrame frame, GpuUnitModels.ModularAsset module,
          Matrix4 transform, Pending item, float scale, Vector3 center, Vector3 size) {
        var box = restBounds(module, item.placement().get("omit")).mul(new Matrix4(frame.inverse()).mul(transform));
        box.getDimensions(size);
        box.getCenter(center);
        // A held physical weapon extends beyond its mount; reserve the grip rather than shrinking its blade/head.
        if (item.mount().policy() == EquipmentModelPolicy.PHYSICAL_WEAPON) {
            transform.getTranslation(center).mul(frame.inverse());
            size.x = Math.min(size.x, 3 * scale);
            size.z = Math.min(size.z, 3 * scale);
        }
        float z = center.z;
        if (item.placement().path("hang").asBoolean()) {
            // A hanging socket marks an underside: the weapon hangs from it, its top against the surface above,
            // however tall it is, instead of being centred on the socket.
            z = transform.getTranslation(new Vector3()).mul(frame.inverse()).z - size.z / 2;
        }
        return frame.area().place(center.x, z, size.x, size.z, item.point().size().get(0), item.point().size().get(2),
              Math.min(1, item.point().minScale() / scale), towardCentreLine(frame, transform));
    }

    /**
     * Which way along a face's own x points at the Mek's centre line. A crowded weapon steps that way, so the left
     * and right torsos pack their weapons as mirror images rather than as copies of one another. A socket already
     * on the centre line keeps the default.
     */
    private static float towardCentreLine(MountFrame frame, Matrix4 socket) {
        float x = socket.getTranslation(new Vector3()).x;
        if (Math.abs(x) < .01f) {
            return -1;
        }
        Vector3 inward = new Vector3(-Math.signum(x), 0, 0).rot(frame.inverse());
        return inward.x >= 0 ? 1 : -1;
    }

    private static Matrix4 moduleTransform(Matrix4 socket, Pending item, GpuUnitModels.ModularAsset module, float scale) {
        // A held gun is authored at its finished size; a barrel-length override would crush it front to back.
        float length = item.visual().held() ? 0 : (float) item.placement().path("length").asDouble();
        float depthScale = length > 0 ? length / module.descriptor().bounds().max().get(1) : scale;
        float insertion = insertion(item.placement(), module.descriptor());
        return new Matrix4(socket).scale(scale, depthScale, scale).translate(0, -insertion, 0);
    }

    /** Authored launchers have two installations; other weapons retain adjustable insertion. */
    private static float insertion(JsonNode placement, UnitModelDescriptor module) {
        boolean launcher = "equipment-v1".equals(module.rig()) && "missile".equals(module.family());
        if (launcher && placement.has("insertion")) {
            throw new IllegalArgumentException("Authored launchers use encased true/false, not numeric insertion");
        }
        if (launcher) {
            // One launcher serves bay, arm and roof: encased, only its front quarter stands out of the bay face.
            var bounds = module.bounds();
            return placement.path("encased").asBoolean()
                  ? bounds.max().get(1) - .25f * (bounds.max().get(1) - bounds.min().get(1)) : 0;
        }
        // An exposed weapon rides its roof mount whole: it is inserted nowhere.
        if (module.joints().containsKey("elevation") && !placement.path("encased").asBoolean(true)) {
            return 0;
        }
        if (placement.has("encased") && (!"equipment-v1".equals(module.rig()) || !placement.get("encased").asBoolean())) {
            throw new IllegalArgumentException("Only turret weapon modules are encased, and exposed ones pitch on a trunnion");
        }
        float insertion = (float) placement.path("insertion").asDouble();
        if (!Float.isFinite(insertion) || insertion < 0
              || (insertion > 0 && insertion >= module.bounds().max().get(1))) {
            throw new IllegalArgumentException("Invalid weapon insertion depth: " + insertion);
        }
        return insertion;
    }

    /**
     * A module's rest bounds without the nodes {@code omit} names: a planned mount's {@code omit}, the parts its
     * installation leaves out (a turret gun's receiver in a front bay, its mantlet on the roof). The fitter sizes a
     * module by them; the turret assembly removes those nodes once their detail levels are attached.
     */
    static BoundingBox restBounds(GpuUnitModels.ModularAsset module, JsonNode omit) {
        if (omit == null) {
            var bounds = module.descriptor().bounds();
            return new BoundingBox(UnitModelDescriptor.vector(bounds.min()), UnitModelDescriptor.vector(bounds.max()));
        }
        var instance = new ModelInstance(module.model());
        for (var id : omit) {
            var node = instance.getNode(id.asText(), true);
            if (node != null) { node.detach(); }
        }
        instance.calculateTransforms();
        return instance.calculateBoundingBox(new BoundingBox());
    }

    private static double area(UnitModelDescriptor.Bounds bounds) {
        return (bounds.max().get(0) - bounds.min().get(0)) * (bounds.max().get(2) - bounds.min().get(2));
    }

    static void rename(Node node, String prefix) {
        node.id = prefix + "-" + node.id;
        node.getChildren().forEach(child -> rename(child, prefix));
    }

    /**
     * Moves an assembled model into a merged one, as a squadron's fighters or a building hex's turret and casemates: its
     * nodes, renamed with {@code prefix}, under a new node {@code prefix}, which this returns; its rigs and bindings,
     * renamed alike, into {@code rigs} and {@code bindings}. The caller disposes {@code model}.
     */
    static Node nest(GpuUnitModel model, String prefix, int member, List<UnitRig> rigs, List<Binding> bindings) {
        Node placement = new Node();
        placement.id = prefix;
        for (Node node : model.instance.nodes) {
            rename(node, prefix);
            placement.addChild(node);
        }
        model.rigs().forEach(rig -> rigs.add(rig.inside(prefix, prefix + "-")));
        model.equipment().forEach(binding -> bindings.add(binding.prefixed(prefix, member)));
        return placement;
    }

    static String armForm(UnitModelState.MekAnatomy anatomy, String location) {
        if (anatomy == null || anatomy.hands().contains(location)) {
            return "hand";
        }
        return anatomy.lowerArms().contains(location) ? "wrist" : "elbow";
    }

    /** Split torso/arm guns use torso firing arcs, but their visible barrel belongs to the outer arm. */
    private static String attachmentLocation(UnitModelState.MekAnatomy anatomy, UnitModelEquipment.Mount mount) {
        if (anatomy != null && (("LT".equals(mount.location()) && "LA".equals(mount.secondLocation()))
              || ("RT".equals(mount.location()) && "RA".equals(mount.secondLocation())))) {
            return mount.secondLocation();
        }
        return mount.location();
    }

}
