# Terrain fire and smoke

[Docs index](README.md) · [Complete class responsibilities](gpu-code-map.md)

## What does what

| Owner | Responsibility |
| --- | --- |
| `BoardFireSmoke / GpuBoardSource / GpuMapSource` | Capture existing fire terrain and smoke facts into immutable scene data. |
| `BoardPlumes` | Maintain emitters, wind response, culling, sorting and projected detail for both renderers. |
| `GpuTerrainEffects / GpuEffectDepth` | Draw the OpenGL layer against a depth copy shared with combat effects. |
| `VulkanPlumes / VulkanCombat` | Pack the same volumes into the Vulkan effects stream and read depth from the scene subpass. |
| `terrain-effects.vert / terrain-effects.frag` | Bound and integrate persistent terrain volumes, including density, flame and smoke light. |
| `terrain-effects-composite.frag` | Upsample and composite the half-resolution OpenGL result against scene depth. |

Persistent fire and smoke use a volumetric shader in the GPU board view. They retain the original ground below them.

## Map data and ownership

Maps store fire and smoke alongside other terrain entries and an optional theme.
For example, `pavement:1;smoke:1` retains pavement beneath smoke, while
`woods:2;fire:1;foliage_elev:2` supplies burning two-level woods.

`BoardFeatures.surface()` remains the single material classification: explicit terrain and the theme select grass, dirt,
sand, rock, concrete or snow. Grass is the default for an otherwise unclassified clear hex; the format does not always
specify a literal ground material. Fire and smoke do not replace this classification.

`GpuBoardSource` captures the existing `FIRE` and `SMOKE` levels into immutable `BoardFireSmoke` data in each scene tile.
Tactical repainting, visible-area changes and playback checkpoints preserve those fields. Removing an effect from the
game removes its render source. The GL thread never reads or changes `Hex`, smoke clouds, fire spread, LOS or damage rules.

Normal and all three inferno fire types are retained. Light/heavy and laser-inhibiting light/heavy smoke have distinct
density, with separate palettes for laser-inhibiting, green and chaff smoke. These are visual choices, not new game rules.

## Rendering

Each affected hex contributes one volume rooted on the `BoardSurface` triangle sampler or water surface. Burning
trees and buildings add their height to the flame and smoke limits. In calm air flames can extend three levels
above the fuel (3.75 for inferno). Smoke can rise eight levels. The next board snapshot removes extinguished sources.

- Patches of fuel feed rising tongues that curl and break apart. Hot cores emit pale yellow light and cooler
  edges glow orange. The shader adds a flickering warm reflection at the first opaque surface inside the fire.
  Smoke between that surface and the camera attenuates the reflection.
- Soot develops as the flame cools, leaving the base visible from overhead. Standalone smoke fills the space
  between neighboring sources near the ground. Both spread from a radius of 0.6 hex widths to 2.4 times that
  radius. Density falls off quadratically with height. Turbulence opens gaps between the billows, and short
  samples toward the sun shade their folds. Overlapping volumes accumulate optical depth.
- `BoardPlumes.Motion` samples the same gust and travel bearing as vegetation. Flames turn quickly and lose
  vertical reach as the wind strengthens. Older smoke travels farther and changes direction more slowly.
  The offsets for the moving noise accumulate on the playback clock, so changing the wind preserves motion
  and pausing freezes both the shape and the detail.
- At height `h` and normalized height `z`, the horizontal displacement is `h * mix(wind, drift, z)`. The
  fuel stays in place. The widening proxy follows the upper drift, with a margin of one quarter of the
  height times the difference between the two slopes on each axis. This covers the largest bend at mid-height
  even when the wind reverses. Smoke can blow over a clear hex without creating a source there.
- Both orthographic and perspective cameras reconstruct rays from the actual inverse projection, clipped at the near
  plane, far plane and opaque scene depth. This also supports a camera inside the volume.
- Premultiplied alpha lets smoke darken the background and fire emit light. Depth-aware upsampling preserves foreground
  silhouettes. The pass runs before the board atmosphere composite and tactical overlays.
- The atmosphere composite continuously replaces uncovered sky color and grades partial coverage. Faint smoke against
  the sky therefore fades cleanly instead of switching the entire pixel to the opaque-scene sky color.

The existing unit-outline pass also uses this frame's clipped effect opacity. Dense smoke/flame can trigger the same
team-colored outline and faint fill as a terrain obstruction, at the outline's one strength. Only units/contacts already eligible for the normal outline capture are considered; this adds no visibility rules
or hidden-unit models. A depth-matched opacity sample prevents smoky background beside a thin limb from falsely
outlining a foreground unit. Removing or culling every effect exposes no stale mask, and no extra unit geometry capture
or full-resolution effect buffer is added.

`GpuEffectDepth` provides one lazy depth copy shared with combat explosion volumes in a production frame. The copy is
safe to sample while drawing into the scene framebuffer. A frame without visible volumes does not allocate or copy depth.
Resources are disposed with the board view; target resizing recreates only the affected textures/framebuffer.

## Three LOD levels

Selection reuses the existing three-level board-prop size thresholds and 10% hysteresis (`TreeLod.level`), in framebuffer
pixels. The same volume shape, wind, type and optical-density integration remain at every level; effects are not deleted
at a distance.

| Level | Nominal projected diameter | Maximum ray samples | Detail |
|---|---:|---:|---|
| `lod0` | 80 px and above | 80 | Variable spacing and two sun samples |
| `lod1` | 24–80 px | 18 | Coarser integration and one sun sample |
| `lod2` | Below 24 px | 9 | Coarse integration and local density shading |

All levels evaluate the same density and flame fields. The projected core diameter excludes the soft joining
margin. Sampling planes stay aligned to the source so a sloping floor or an oblique view doesn't introduce
bands across the fire. Smaller projections and smoke-only sources use wider spacing. Rays that cut through
windblown flames at a steep angle take shorter steps to resolve the thin tongues.

Volumes outside the frustum are skipped before GL resource preparation. Visible volumes are sorted back to front and
uploaded in batches of up to 256, with one final composite draw. There is no hard source limit that would silently hide
hazardous hexes. A small periodic two-channel noise lookup replaces repeated arithmetic noise evaluation; opacity can
terminate a ray early. There is no per-particle simulation or per-frame mesh construction/allocation.

## Limits

The game alone moves or spreads terrain hazards. The renderer samples source height at the hex centre and clips
the volume against opaque geometry. The wind model approximates rising flow without simulating fluid dynamics
or collisions with terrain. Firelight is local to the volume and smoke casts no scene shadows. Intersecting
transparent volumes use centre-depth sorting. Fine detail is reduced at distance.
