/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan.tools;

import static org.megamek.render.InstancePass.*;

/** Build-time compute sources for the Vulkan indexed instance layout. */
public final class InstanceShaders {
    private static final float SWAY_ROOM = 1.5f;

    private InstanceShaders() { }

    public static String compact() { return COMPACT; }

    /** Use the vertex stage's placement transform. INSTANCE_SWAY enables a per-instance wind record. */
    public static String cull(String placement) {
        return CULL.replace("INSTANCE_PLACE", placement);
    }

    /** Copies runs of instances from the board's buffer into a pass's: a work group a run (src, dst, count). */
    private static final String COMPACT = """
          #version 450
          layout(local_size_x = 64) in;
          layout(std430, binding = %s) readonly buffer Source { vec4 source[]; };
          layout(std430, binding = %s) writeonly buffer Target { vec4 target[]; };
          layout(std430, binding = %s) readonly buffer Jobs { ivec4 jobs[]; };
          layout(push_constant, std430) uniform Parameters { int u_jobs; };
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
     * The culling pass processes a prefix of one-instance commands with one invocation each. For all other commands,
     * one work group per command keeps the instances of its part's runs
     * whose bounding spheres reach inside the view's side planes, in their order (a prefix sum a 64-instance step), and
     * writes their count into the group's command. The near and far planes cull nothing: the shadow map clamps depth.
     * An instance with a piece record (a standing tree) may sway about its foot in a blast (board-placement.glsl, about
     * 0.3 rad a blast, more where blasts overlap): its sphere takes {@link #SWAY_ROOM} times its radius.
     */
    private static final String CULL = """
          #version 450
          layout(local_size_x = 64) in;
          layout(std430, binding = %s) readonly buffer Source { vec4 source[]; };
          layout(std430, binding = %s) writeonly buffer Target { vec4 target[]; };
          layout(std430, binding = %s) readonly buffer Jobs { ivec4 jobs[]; };
          layout(std430, binding = %s) buffer Commands { uint commands[]; };
          layout(std430, binding = %s) readonly buffer Parts { ivec4 parts[]; };
          layout(std430, binding = %s) readonly buffer Bounds { vec4 bounds[]; };
          layout(push_constant, std430) uniform Parameters {
              vec4 u_planes[4];
              float u_minRadius;
              int u_firstPart, u_parts;
              int u_currentMask, u_previousMask;
              float u_began;
              int u_levelBase;
              // The phase at byte 92 aligns the wind field with byte 96.
              float u_phase;
              vec4 u_windField;
              float u_frontCount;
              uint u_firstCommand, u_singles;
          };
          shared uint kept[64];
          shared uint total;
          INSTANCE_PLACE
          bool selectRun(int mask, out float stamp) {
              bool current = (mask & u_currentMask) != 0;
              bool previous = (mask & u_previousMask) != 0;
              stamp = u_previousMask != 0 && current != previous ? (current ? u_began : -u_began) : 0.0;
              return mask == 0 || current || previous;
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
                  // Disabling both scales suppresses a sparse placement in every Vulkan pass, including shadows.
                  if (place.w == 0.0 && turn.z == 0.0) { return false; }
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
              if (shown && u_levelBase >= 0 && mask != 0) {
                  vec3 levels = bounds[u_levelBase + int(source[at + 3].w)].xyz;
                  bool entering = (mask & int(levels.x)) != 0;
                  bool leaving = (mask & int(levels.y)) != 0;
                  shown = entering || leaving;
                  if (levels.y != 0.0 && entering != leaving) { stamp = entering ? levels.z : -levels.z; }
              }
              return shown;
          }

          void emitInstance(int at, int to, int mask, float stamp) {
              target[to] = source[at];
              vec4 turn = source[at + 1];
              if (stamp != 0.0) { turn.w = stamp; }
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
              command += u_firstCommand;
              if (local == 0u) { commands[command * %su + 1u] = total; }
          }
          """.formatted(SOURCE, TARGET, JOBS, COMMANDS, PARTS, BOUNDS, COMMAND_WORDS, COMMAND_WORDS)
                .replace("VEC4S", Integer.toString(INSTANCE_FLOATS / 4)).replace("SWAY_ROOM", Float.toString(SWAY_ROOM));
}
