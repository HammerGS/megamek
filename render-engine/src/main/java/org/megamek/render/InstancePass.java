/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render;

/**
 * Shared instance layout and compute stages. Instance records are four vec4s (placement, rotation and scale,
 * slot colors, motion record). Jobs are ivec4(source, destination, length, level mask), parts are
 * ivec4(firstJob, jobs, sphereIndex, firstInstance). Commands are five words in indexed indirect order.
 * Offsets count records. Only the instance count in each command changes during culling.
 */
public final class InstancePass {
    public static final int INSTANCE_FLOATS = 16;
    public static final int JOB_WORDS = 4;
    public static final int PART_WORDS = 4;
    public static final int COMMAND_WORDS = 5;
    public static final int SOURCE = 0, TARGET = 1, JOBS = 2, COMMANDS = 3, PARTS = 5, BOUNDS = 6;
    public static final int PLANE_FLOATS = 16;
    /** Phase, four wind coefficients and the number of active fronts at the end of the bounds table. */
    public static final int WIND_FLOATS = 6;
    public static final int CULL_BYTES = (PLANE_FLOATS + 2 + WIND_FLOATS) * Float.BYTES + 7 * Integer.BYTES;
    private static final int MAX_GROUPS = 65535;
    private static final float SWAY_ROOM = 1.5f;

    public enum Target { OPENGL, VULKAN }

    private InstancePass() { }

    /** One contiguous run in the compacted instance stream. Indices and counts are in records. */
    public static void writeJob(int[] jobs, int job, int source, int destination, int count) {
        writeJob(jobs, job, source, destination, count, 0);
    }

    /** Vulkan selects runs by level mask. Zero keeps a run at every level without applying a dissolve. */
    public static void writeJob(int[] jobs, int job, int source, int destination, int count, int mask) {
        int at = job * JOB_WORDS;
        jobs[at] = source;
        jobs[at + 1] = destination;
        jobs[at + 2] = count;
        jobs[at + 3] = mask;
    }

    /** Culling inputs for the indexed command at the same position in the pass. */
    public static void writePart(int[] parts, int command, int firstJob, int jobCount, int sphere, int firstInstance) {
        int at = command * PART_WORDS;
        parts[at] = firstJob;
        parts[at + 1] = jobCount;
        parts[at + 2] = sphere;
        parts[at + 3] = firstInstance;
    }

    /** Indexed indirect layout shared by GL and Vulkan. The first index counts elements of the bound index type. */
    public static void writeCommand(int[] commands, int command, int indexCount, int instanceCount,
          int firstIndex, int baseVertex, int firstInstance) {
        int at = command * COMMAND_WORDS;
        commands[at] = indexCount;
        commands[at + 1] = instanceCount;
        commands[at + 2] = firstIndex;
        commands[at + 3] = baseVertex;
        commands[at + 4] = firstInstance;
    }

    /** Both APIs support at least 65,535 groups in either dimension. Zero work is skipped by the caller. */
    public static int width(int count) {
        // Balance rows so 65,536 jobs issue 32,768 x 2 groups instead of 65,535 x 2.
        return count <= MAX_GROUPS ? count : Math.ceilDiv(count, height(count));
    }

    public static int height(int count) { return Math.ceilDiv(count, MAX_GROUPS); }

    public static String compact(Target target) {
        return source(target, COMPACT, "int u_jobs;");
    }

    /**
     * Pass the same point transform as the consuming vertex shader, including any authoring overrides.
     * A Vulkan placement source may define INSTANCE_SWAY and supply windRecord(place, record, extra)
     * to pose visible instances once per placement. A positive motion tag above 0.5 reserves sway room.
     */
    public static String cull(Target target, String placement) {
        String parameters = "vec4 u_planes[4];\nfloat u_minRadius;\nint u_firstPart, u_parts;";
        String code = CULL;
        if (target == Target.VULKAN) {
            // The phase at byte 92 brings the final vec4 to its std430 alignment at byte 96.
            parameters += "\nint u_currentMask, u_previousMask;\nfloat u_began;\nint u_levelBase;"
                  + "\nfloat u_phase;\nvec4 u_windField;\nfloat u_frontCount;\nuint u_firstCommand, u_singles;";
            code = "#define INSTANCE_LEVEL_MASKS\n" + code;
        }
        return source(target, code, parameters).replace("INSTANCE_PLACE", placement);
    }

    private static String source(Target target, String code, String parameters) {
        if (target == Target.VULKAN) {
            return "#version 450\n" + code.replace("PARAMETERS",
                  "layout(push_constant, std430) uniform Parameters {\n" + parameters + "\n};");
        }
        return "#version 430\n" + code.replace("PARAMETERS", "uniform " + parameters.replace("\n", "\nuniform "));
    }

    /** Copies runs of instances from the board's buffer into a pass's: a work group a run (src, dst, count). */
    private static final String COMPACT = """
          layout(local_size_x = 64) in;
          layout(std430, binding = %s) readonly buffer Source { vec4 source[]; };
          layout(std430, binding = %s) writeonly buffer Target { vec4 target[]; };
          layout(std430, binding = %s) readonly buffer Jobs { ivec4 jobs[]; };
          PARAMETERS
          void main() {
              int job = int(gl_WorkGroupID.y * gl_NumWorkGroups.x + gl_WorkGroupID.x);
              if (job >= u_jobs) { return; }
              ivec4 run = jobs[job];
              for (int i = int(gl_LocalInvocationID.x); i < run.z * VEC4S; i += 64) {
                  target[run.y * VEC4S + i] = source[run.x * VEC4S + i];
              }
          }
          """.formatted(SOURCE, TARGET, JOBS).replace("VEC4S", Integer.toString(INSTANCE_FLOATS / 4));
    /**
     * Vulkan can process a prefix of one-instance commands with one invocation each. For all other commands,
     * one work group per command keeps the instances of its part's runs
     * whose bounding spheres reach inside the view's side planes, in their order (a prefix sum a 64-instance step), and
     * writes their count into the group's command. The near and far planes cull nothing: the shadow map clamps depth.
     * An instance with a piece record (a standing tree) may sway about its foot in a blast (tree-instances.glsl, about
     * 0.3 rad a blast, more where blasts overlap): its sphere takes {@link #SWAY_ROOM} times its radius.
     */
    private static final String CULL = """
          layout(local_size_x = 64) in;
          layout(std430, binding = %s) readonly buffer Source { vec4 source[]; };
          layout(std430, binding = %s) writeonly buffer Target { vec4 target[]; };
          layout(std430, binding = %s) readonly buffer Jobs { ivec4 jobs[]; };
          layout(std430, binding = %s) buffer Commands { uint commands[]; };
          layout(std430, binding = %s) readonly buffer Parts { ivec4 parts[]; };
          layout(std430, binding = %s) readonly buffer Bounds { vec4 bounds[]; };
          PARAMETERS
          shared uint kept[64];
          shared uint total;
          INSTANCE_PLACE
          bool selectRun(int mask, out float stamp) {
          #ifdef INSTANCE_LEVEL_MASKS
              bool current = (mask & u_currentMask) != 0;
              bool previous = (mask & u_previousMask) != 0;
              stamp = u_previousMask != 0 && current != previous ? (current ? u_began : -u_began) : 0.0;
              return mask == 0 || current || previous;
          #else
              stamp = 0.0;
              return true;
          #endif
          }

          bool visible(int at, vec4 sphere, int mask, inout float stamp) {
              vec4 place = source[at], turn = source[at + 1];
              vec3 centre;
              float radius;
          #ifdef INSTANCE_AFFINE
              if (fullPose(source[at + 3])) {
                  mat3 pose = linearPose(place, turn, source[at + 2], source[at + 3]);
                  centre = pose * sphere.xyz + place.xyz;
                  // The Frobenius norm bounds even a sheared, nonuniform replacement pose.
                  radius = sphere.w * sqrt(dot(pose[0], pose[0]) + dot(pose[1], pose[1]) + dot(pose[2], pose[2]));
              } else
          #endif
              {
          #ifdef INSTANCE_LEVEL_MASKS
                  // Disabling both scales suppresses a sparse placement in every Vulkan pass, including shadows.
                  if (place.w == 0.0 && turn.z == 0.0) { return false; }
          #endif
                  centre = placePoint(place, turn, sphere.xyz);
                  float motion = source[at + 3].x;
                  bool sways = motion > 0.5;
          #ifdef INSTANCE_SWAY
                  sways = sways || (motion > 0.0 && u_frontCount > 0.0);
          #endif
                  radius = sphere.w * max(abs(place.w), turn.z) * (sways ? SWAY_ROOM : 1.0);
              }
              bool shown = radius >= u_minRadius;
              for (int p = 0; p < 4; p++) { shown = shown && dot(u_planes[p].xyz, centre) + u_planes[p].w >= -radius; }
          #ifdef INSTANCE_LEVEL_MASKS
              if (shown && u_levelBase >= 0 && mask != 0) {
                  vec3 levels = bounds[u_levelBase + int(source[at + 3].w)].xyz;
                  bool entering = (mask & int(levels.x)) != 0;
                  bool leaving = (mask & int(levels.y)) != 0;
                  shown = entering || leaving;
                  if (levels.y != 0.0 && entering != leaving) { stamp = entering ? levels.z : -levels.z; }
              }
          #endif
              return shown;
          }

          void emitInstance(int at, int to, int mask, float stamp) {
              target[to] = source[at];
              vec4 turn = source[at + 1];
          #ifdef INSTANCE_LEVEL_MASKS
              if (stamp != 0.0) { turn.w = stamp; }
          #endif
              target[to + 1] = turn;
              vec4 extra = source[at + 2];
              vec4 record = source[at + 3];
          #ifdef INSTANCE_SWAY
              if (record.x > 0.0 && record.x <= 1.0) {
                  // A masked source may carry a chunk index where the camera expects Y lean.
                  if (mask != 0) { record.w = 0.0; }
                  windRecord(source[at], record, extra);
              }
          #endif
              target[to + 2] = extra;
              target[to + 3] = record;
          }

          void main() {
              uint command = gl_WorkGroupID.y * gl_NumWorkGroups.x + gl_WorkGroupID.x;
              uint local = gl_LocalInvocationID.x;
          #ifdef INSTANCE_LEVEL_MASKS
              // A whole group takes the independent path or the scan path, including the last partial group.
              uint packs = (u_singles + 63u) / 64u;
              if (command < packs) {
                  command = command * 64u + local;
                  if (command >= u_singles) { return; }
                  ivec4 part = parts[u_firstPart + int(command)];
                  ivec4 run = jobs[part.x];
                  int at = run.x * VEC4S;
                  float stamp;
                  bool shown = run.z != 0 && selectRun(run.w, stamp) && visible(at, bounds[part.z], run.w, stamp);
                  if (shown) { emitInstance(at, part.w * VEC4S, run.w, stamp); }
                  commands[(u_firstCommand + command) * %su + 1u] = shown ? 1u : 0u;
                  return;
              }
              command += u_singles - packs;
          #endif
              if (command >= uint(u_parts)) { return; }
              ivec4 part = parts[u_firstPart + int(command)];
              vec4 sphere = bounds[part.z];
              if (local == 0u) { total = 0u; }
              barrier();
              for (int job = part.x; job < part.x + part.y; job++) {
                  ivec4 run = jobs[job];
                  float runStamp;
                  if (!selectRun(run.w, runStamp)) { continue; }
                  for (int start = 0; start < run.z; start += 64) {
                      int i = start + int(local);
                      int at = (run.x + i) * VEC4S;
                      float stamp = runStamp;
                      bool shown = i < run.z && visible(at, sphere, run.w, stamp);
                      kept[local] = shown ? 1u : 0u;
                      barrier();
                      // Only the live prefix needs a sum. Its length is shared by the group, so all lanes
                      // reach the same barriers even when a run ends with one record.
                      uint activeCount = uint(min(run.z - start, 64));
                      for (uint step = 1u; step < activeCount; step <<= 1) {
                          uint before = local >= step ? kept[local - step] : 0u;
                          barrier();
                          kept[local] += before;
                          barrier();
                      }
                      if (shown) {
                          int to = (part.w + int(total + kept[local]) - 1) * VEC4S;
                          emitInstance(at, to, run.w, stamp);
                      }
                      barrier();
                      if (local + 1u == activeCount) { total += kept[local]; }
                      barrier();
                  }
              }
          #ifdef INSTANCE_LEVEL_MASKS
              command += u_firstCommand;
          #endif
              if (local == 0u) { commands[command * %su + 1u] = total; }
          }
          """.formatted(SOURCE, TARGET, JOBS, COMMANDS, PARTS, BOUNDS, COMMAND_WORDS, COMMAND_WORDS)
                .replace("VEC4S", Integer.toString(INSTANCE_FLOATS / 4)).replace("SWAY_ROOM", Float.toString(SWAY_ROOM));
}
