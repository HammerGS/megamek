/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static de.javagl.jgltf.model.GltfConstants.GL_TRIANGLES;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.badlogic.gdx.graphics.g3d.model.data.ModelData;
import com.badlogic.gdx.graphics.g3d.model.data.ModelNode;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Quaternion;
import com.badlogic.gdx.math.Vector3;
import com.fasterxml.jackson.core.json.JsonReadFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import jakarta.annotation.Nullable;

/** Schema 2: independent rigid assets, +Y forward / +Z up, with no legacy Z compression. No GL resources. */
record UnitModelDescriptor(int schema, String kind, String family, String mesh, Bounds bounds, String rig,
          Map<String, String> joints, Map<String, String> locations, List<Hardpoint> hardpoints, List<Emitter> emitters,
          List<LandingSupport> landingSupports, Map<String, String> legBends, @Nullable String detail) {
    private static final ObjectMapper JSON = new ObjectMapper();
    /** Custom assembly recipes accept decimal shorthand. The rigid asset schema stays strict. */
    static final ObjectReader RECIPES = JSON.readerFor(JsonNode.class).withFeatures(
          JsonReadFeature.ALLOW_LEADING_DECIMAL_POINT_FOR_NUMBERS,
          JsonReadFeature.ALLOW_TRAILING_DECIMAL_POINT_FOR_NUMBERS,
          JsonReadFeature.ALLOW_LEADING_PLUS_SIGN_FOR_NUMBERS,
          JsonReadFeature.ALLOW_LEADING_ZEROS_FOR_NUMBERS);
    /**
     * A sanity ceiling for one asset level, not an art budget. With LOD levels the engine has no triangle budget of
     * its own; the art budget per level ({@link #UNIT_TRIANGLE_BUDGETS}) is enforced for bodies and equipment pieces
     * by the mm-data exporter that authors them, and only warned about here once a unit is assembled. An asset past
     * this ceiling almost certainly came from a wrong export.
     */
    static final int MAX_TRIANGLES = 1_000_000;
    /**
     * The art budget for one assembled unit (bare body plus every fitted weapon) at each level of detail, LOD0 first.
     * Exceeding it only logs a warning: the unit is still drawn in full, so the log shows which bodies and loadouts
     * need lighter geometry.
     */
    static final List<Integer> UNIT_TRIANGLE_BUDGETS = List.of(5000, 2000, 500);
    /** The {@code detail} value that marks a body as the LOD0 level of its own LOD1 body. */
    static final String LOD0_DETAIL = "lod0";

    UnitModelDescriptor {
        // Custom descriptors written before the numeric LOD convention remain readable.
        if ("near".equals(detail)) { detail = LOD0_DETAIL; }
        require(schema == 2, "Unsupported modular model schema: " + schema);
        require(Set.of("body", "troop", "equipment").contains(kind), "Unknown model kind: " + kind);
        require((family != null) && !family.isBlank(), "Missing model family");
        require((mesh != null) && mesh.endsWith(".glb"), "Expected a GLB mesh");
        require(bounds != null, "Missing rest bounds");
        require((rig != null) && !rig.isBlank(), "Missing rig identifier");
        joints = Map.copyOf(joints);
        locations = Map.copyOf(locations);
        hardpoints = List.copyOf(hardpoints);
        emitters = List.copyOf(emitters);
        landingSupports = landingSupports == null ? List.of() : List.copyOf(landingSupports);
        legBends = legBends == null ? Map.of() : Map.copyOf(legBends);
        require(joints.containsKey("root"), "Rig needs a root role");
        for (var bend : legBends.entrySet()) {
            require(Set.of("forward", "reverse").contains(bend.getValue()), "Unknown leg bend: " + bend.getValue());
            var leg = java.util.Arrays.stream(UnitRig.LEGS).filter(roles -> roles[0].equals(bend.getKey()))
                  .findFirst().orElseThrow(() -> new IllegalArgumentException("Unknown leg role: " + bend.getKey()));
            require(joints.keySet().containsAll(List.of(leg)), "Leg bend needs hip, knee and foot roles: " + bend.getKey());
        }
        require(hardpoints.stream().map(Hardpoint::id).distinct().count() == hardpoints.size(), "Duplicate hardpoint ID");
        require(emitters.stream().map(Emitter::id).distinct().count() == emitters.size(), "Duplicate emitter ID");
        require(landingSupports.isEmpty() || "body".equals(kind) && "aircraft".equals(family),
              "Landing supports belong to aircraft bodies");
        require(landingSupports.stream().map(LandingSupport::id).distinct().count() == landingSupports.size(),
              "Duplicate landing support ID");
        require((detail == null) || (LOD0_DETAIL.equals(detail) && "body".equals(kind)),
              "Only a body may be marked as a LOD0 level: " + detail);
    }

    /** @return whether this body is explicitly marked as a LOD0 level, so it cannot stand in as a LOD1 body */
    boolean lod0Detail() {
        return LOD0_DETAIL.equals(detail);
    }

    static UnitModelDescriptor read(Path file) throws IOException {
        return JSON.readValue(file.toFile(), UnitModelDescriptor.class);
    }

    /** Check both lexical and real paths, including symlinks, before reading any asset. */
    static Path contained(Path root, Path file) throws IOException {
        Path resolved = file.toAbsolutePath().normalize();
        require(resolved.startsWith(root.toAbsolutePath().normalize()), "Asset escapes model directory: " + file);
        require(resolved.toRealPath().startsWith(root.toRealPath()), "Asset link escapes model directory: " + file);
        return resolved;
    }

    int validate(ModelData data) {
        return validate(data, 0);
    }

    /** LOD0 owns sockets and effects. Optional levels need the shared rig and their own geometry budget. */
    int validate(ModelData data, int level) {
        Map<String, ModelNode> modelNodes = new HashMap<>();
        for (ModelNode node : data.nodes) {
            collect(node, modelNodes);
        }
        Set<String> nodes = modelNodes.keySet();
        require(nodes.containsAll(joints.values()), "Rig references missing nodes");
        if (level == 0) {
            require(nodes.containsAll(locations.keySet()), "Location references missing nodes");
            for (var leg : UnitRig.LEGS) {
                if (!legBends.containsKey(leg[0])) { continue; }
                for (int index = 0; index < 2; index++) {
                    var parent = modelNodes.get(joints.get(leg[index]));
                    var child = modelNodes.get(joints.get(leg[index + 1]));
                    require(parent.children != null && java.util.Arrays.asList(parent.children).contains(child),
                          "Leg bend requires a hip / knee / foot chain: " + leg[0]);
                }
            }
            hardpoints.forEach(point -> require(nodes.contains(point.node()), "Missing hardpoint node: " + point.id()));
            emitters.forEach(emitter -> require(nodes.contains(emitter.node()), "Missing emitter node: " + emitter.id()));
            Set<String> supportNodes = new HashSet<>();
            for (var support : landingSupports) {
                support.validate(modelNodes);
                for (String node : List.of(support.node(), support.shaft(), support.foot())) {
                    require(joints.containsValue(node), "Landing support must belong to the rig: " + node);
                    require(supportNodes.add(node), "Landing supports cannot share controls: " + node);
                }
            }
        }
        for (var meshData : data.meshes) {
            int stride = RigidGlb.modularStride(meshData);
            require(meshData.vertices.length % stride == 0, "Incomplete vertex");
            for (float vertex : meshData.vertices) {
                require(Float.isFinite(vertex), "Non-finite mesh vertex");
            }
            for (var part : meshData.parts) {
                require(part.primitiveType == GL_TRIANGLES, "Expected triangle mesh parts");
                require(part.indices.length % 3 == 0, "Incomplete triangle");
                for (short index : part.indices) {
                    require(Short.toUnsignedInt(index) < meshData.vertices.length / stride, "Invalid vertex index");
                }
            }
        }
        int triangles = triangleCount(data);
        require(triangles > 0, "Empty modular asset");
        require(triangles <= MAX_TRIANGLES, kind + " asset exceeds the " + MAX_TRIANGLES + " triangle ceiling: "
              + triangles);
        for (var material : data.materials) {
            boolean authored = material.id != null && material.id.startsWith("authored/")
                  && material.id.length() > "authored/".length();
            require(authored || Set.of("paint", "detail", "bark").contains(material.id),
                  "Unknown material role: " + material.id);
            // Authored diffuse maps may be embedded or shared. Runtime camouflage still owns the paint role; a paint role
            // on a board material is a painted plate, whose maps stay under the camouflage (GpuUnitCamouflage).
            if (material.textures != null) {
                for (var texture : material.textures) {
                    var usages = !"detail".equals(material.id) ? Set.of(
                          com.badlogic.gdx.graphics.g3d.model.data.ModelTexture.USAGE_DIFFUSE,
                          com.badlogic.gdx.graphics.g3d.model.data.ModelTexture.USAGE_NORMAL,
                          com.badlogic.gdx.graphics.g3d.model.data.ModelTexture.USAGE_AMBIENT,
                          com.badlogic.gdx.graphics.g3d.model.data.ModelTexture.USAGE_EMISSIVE)
                          : Set.of(com.badlogic.gdx.graphics.g3d.model.data.ModelTexture.USAGE_DIFFUSE);
                    require(usages.contains(texture.usage), "Unsupported texture for material role: " + material.id);
                }
            }
        }
        return triangles;
    }

    /** Count repeated node references as rendered geometry, and unused mesh data as resident geometry. */
    static int triangleCount(ModelData data) {
        Map<String, Integer> parts = new HashMap<>();
        int stored = 0;
        for (var mesh : data.meshes) {
            for (var part : mesh.parts) {
                int count = part.indices.length / 3;
                require(parts.put(part.id, count) == null, "Duplicate mesh part: " + part.id);
                stored += count;
            }
        }
        int rendered = 0;
        for (var node : data.nodes) {
            rendered += triangleCount(node, parts);
        }
        return Math.max(stored, rendered);
    }

    private static int triangleCount(ModelNode node, Map<String, Integer> parts) {
        int count = 0;
        if (node.parts != null) {
            for (var part : node.parts) {
                require(parts.containsKey(part.meshPartId), "Missing mesh part: " + part.meshPartId);
                count += parts.get(part.meshPartId);
            }
        }
        if (node.children != null) {
            for (var child : node.children) {
                count += triangleCount(child, parts);
            }
        }
        return count;
    }

    private static void collect(ModelNode node, Map<String, ModelNode> nodes) {
        require(nodes.put(node.id, node) == null, "Duplicate model node: " + node.id);
        if (node.children != null) {
            for (ModelNode child : node.children) {
                collect(child, nodes);
            }
        }
    }

    /** A vertical shaft pivots at its top; the rigid foot is its sibling, never a child of the scaled shaft. */
    record LandingSupport(String id, String node, String shaft, String foot, float length, List<Float> contact,
          List<Float> stowedOffset) {
        LandingSupport {
            require(id != null && !id.isBlank(), "Missing landing support ID");
            require(node != null && shaft != null && foot != null, "Missing landing support control");
            require(Set.of(node, shaft, foot).size() == 3, "Landing support needs separate controls");
            require(Float.isFinite(length) && length > 0, "Landing support needs a positive rest shaft length");
            contact = components(contact, 3);
            stowedOffset = components(stowedOffset, 3);
            require(stowedOffset.get(2) > 0, "Landing supports must retract upward into the hull");
        }

        void validate(Map<String, ModelNode> nodes) {
            require(nodes.containsKey(node) && nodes.containsKey(shaft) && nodes.containsKey(foot),
                  "Missing landing support node: " + id);
            var parent = nodes.get(node);
            require(parent.children != null && java.util.Arrays.stream(parent.children).anyMatch(child -> child.id.equals(shaft))
                        && java.util.Arrays.stream(parent.children).anyMatch(child -> child.id.equals(foot)),
                  "Landing shaft and foot must be children of their deployment node: " + id);
            var upper = nodes.get(shaft);
            var pad = nodes.get(foot);
            require((upper.children == null || upper.children.length == 0) && (pad.children == null || pad.children.length == 0),
                  "Landing shaft and foot must be independent leaf nodes: " + id);
            require((upper.rotation == null || upper.rotation.isIdentity())
                        && (upper.scale == null || upper.scale.epsilonEquals(1, 1, 1, .0001f)),
                  "Landing shaft uses unscaled +Z-up local axes: " + id);
            var top = upper.translation == null ? Vector3.Zero : upper.translation;
            var bottom = pad.translation == null ? Vector3.Zero : pad.translation;
            require(new Vector3(top).sub(bottom).epsilonEquals(0, 0, length, .001f),
                  "Landing shaft rest length must reach its foot pivot: " + id);
        }

        LandingSupport prefixed(String prefix) {
            return new LandingSupport(id, prefix + node, prefix + shaft, prefix + foot, length, contact, stowedOffset);
        }
    }

    record Bounds(List<Float> min, List<Float> max) {
        Bounds {
            min = components(min, 3);
            max = components(max, 3);
            for (int axis = 0; axis < 3; axis++) {
                require(max.get(axis) > min.get(axis), "Rest bounds must have positive dimensions");
            }
        }
    }

    record Hardpoint(String id, String location, String side, String node, List<Float> position, List<Float> rotation,
          List<Float> size, float minScale, float maxScale, List<String> roles) {
        Hardpoint {
            require((id != null) && !id.isBlank(), "Missing hardpoint ID");
            require((location != null) && !location.isBlank(), "Missing hardpoint location");
            require(Set.of("front", "rear", "side").contains(side), "Unknown hardpoint side");
            position = components(position, 3);
            rotation = components(rotation, 4);
            float length = 0;
            for (float component : rotation) {
                length += component * component;
            }
            require(Math.abs(length - 1) < .001, "Hardpoint quaternion must be normalized");
            size = components(size, 3);
            require(size.stream().allMatch(value -> value > 0), "Hardpoint needs a positive mounting area");
            require(Float.isFinite(minScale) && Float.isFinite(maxScale) && (minScale > 0) && (maxScale >= minScale),
                  "Invalid hardpoint scale range");
            roles = List.copyOf(roles);
            require(!roles.isEmpty() && Set.of("weapon", "physical", "misc").containsAll(roles), "Unknown visual role");
        }

        Matrix4 transform() {
            return new Matrix4().set(vector(position), new Quaternion(rotation.get(0), rotation.get(1),
                  rotation.get(2), rotation.get(3)));
        }
    }

    record Emitter(String id, String node, List<Float> position, List<Float> direction, String role, String effect) {
        Emitter {
            require((id != null) && !id.isBlank(), "Missing emitter ID");
            position = components(position, 3);
            direction = components(direction, 3);
            require(Math.abs(vector(direction).len2() - 1) < .001, "Emitter direction must be normalized");
            require(Set.of("muzzle", "beam", "launcher", "exhaust", "lamp", "contact").contains(role),
                  "Unknown emitter role");
            require(Set.of("laser", "ppc", "energy", "bullet", "missile", "cluster", "flame", "spray", "screen", "bomb", "mine",
                        "lamp", "exhaust", "melee", "none")
                  .contains(effect), "Unknown emitter effect");
        }

        void world(UnitPose pose, Vector3 origin, Vector3 forward) {
            world(pose, pose.joint(node), origin, forward);
        }

        /** Formation members may share a node ID. Resolve within the member before placing its emitter. */
        void world(UnitPose pose, UnitPose.Joint joint, Vector3 origin, Vector3 forward) {
            origin.set(position.get(0), position.get(1), position.get(2)).mul(joint.globalTransform).mul(pose.transform);
            forward.set(direction.get(0), direction.get(1), direction.get(2))
                  .rot(joint.globalTransform).rot(pose.transform).nor();
        }
    }

    static Vector3 vector(List<Float> values) {
        return new Vector3(values.get(0), values.get(1), values.get(2));
    }

    private static List<Float> components(List<Float> values, int count) {
        require((values != null) && (values.size() == count), "Wrong transform component count");
        require(values.stream().allMatch(value -> (value != null) && Float.isFinite(value)), "Non-finite transform");
        return List.copyOf(values);
    }

    private static void require(boolean valid, String message) {
        if (!valid) {
            throw new IllegalArgumentException(message);
        }
    }
}
