# Magma crust and lava

[Docs index](README.md) · [Complete class responsibilities](gpu-code-map.md)

## What does what

| Owner | Responsibility |
| --- | --- |
| `BoardLiquid` | Classify crust versus molten lava from captured terrain; preserve the game's level/depth. |
| `BoardSurface / BoardRelief` | Construct beds, banks and shared contacts. |
| `GpuMagmaShader` | Select solid or flowing terrain material programs and their textures/uniforms. |
| `GpuOcean` | Generate the separate lava wave field using the shared wave implementation. |
| `magma-solid.glsl / magma-flow.glsl / magma-lighting.glsl` | Own crust relief, molten advection and heat/lighting; terrain boundaries reuse these evaluations. |
| `GpuAtmosphere / GpuHeatGlow` | Preserve molten HDR energy, select visible hot highlights and composite a reduced-resolution camera halo. |
| `GpuLavaLighting / lava-lighting.glsl` | The binned local lights for terrain, units, props and water: volcanic tiles, burning hexes, luminous fungi, and each frame's fireballs, muzzle blasts, laser and PPC beams and flamer streams (`GpuAttackEffects.lights`, the 64 brightest). Points, and segments for beams and streams. Diffuse light, plus a GGX highlight widened by the source's size on glossy pixels. |

MAGMA level 1 is solid basalt crust with incandescent fissures. Level 2 is opaque
flowing lava, including falling sheets and exposed board-edge cuts. The captured
`BoardLiquid` distinguishes the states; `present()` is false for crust. Neither
material supplies movement rules, water depth, support heights or new picking
geometry. Existing terrain edits rebuild the affected surfaces. Crust, lava banks
and cliffs use the shared sculpted terrain. Connected lava uses the same graded
surface as water for one/two-level descents, and falling sheets from three levels.
Volcanic banks and crust join ordinary ground through the shared
[terrain contact field](gpu-terrain-contacts.md). Marsh plants stop at volcanic ground.

`GpuMagmaShader` selects `terrain-magma-solid.frag` for crust/banks and
`terrain-magma-flow.frag` for pools/falls in the existing terrain pass. Edit solid
relief and fissures in `magma-solid.glsl`, and advection, convection and molten heat
in `magma-flow.glsl`. Both use `terrain-magma.glsl` for sampling/projection and
`magma-lighting.glsl` for reflected light and emission. Terrain-boundary palettes
use the same solid evaluation. World-space coordinates continue across adjoining
hexes. Each active triplanar axis evaluates one coherent material projection.
Flowing lava uses two modest, successive world-space shears to vary the source's
alignment without additional texture fetches or folded UVs. Their restrained
amplitudes keep downstream rafts readable. Cooled crust retains its gentle warp.
Colour, heat, height and normals use the same coordinates. The shader captures the
pixel footprint in world space before branching, then transforms it, the view
direction and normal gradients with the warp's Jacobian at the source point.
Smooth triplanar weights cover tops, slopes and exposed vertical cuts.
Falling sheets use the curved path of the waterfall mesh.

### Motion and cooling

OpenGL and Vulkan both call `magmaFlowSurface`. Water and lava share the
[steady pressure calculation](gpu-water.md), bank geometry and slope field.
The board builds separate textures to keep neighbouring liquids independent.
Vulkan carries a short [surface history](gpu-water.md#streams-falls-and-board-edges)
through the molten current. Slowing, compressed reaches accumulate cooler crust.
Stretching opens bright fissures and resets the cooling age of exposed melt.
These thermal changes affect the skin of the moving lava and leave its speed alone.
Lava packs the two current components into the same signed bytes as water
with a smaller range of ±1/16 hex per second. The speed limit applies to
the whole vector before packing so fast currents keep their direction.
The bank distance gradient steers the flow along the walls and slows the
outer crust. A separable tent filter with a six-texel radius spreads shear
across the bend. These steps run once when building the lava field. The
shader uses the bank mask for cooling without applying a second brake.

A closed pool uses a single continuous projection. The separate 128-square
lava FFT in `GpuOcean` supplies slow horizontal displacement and slopes. It
uses an isotropic spectrum with short waves suppressed and runs independently
of wind. Combining the displacement with a perpendicular component makes the
melt spread and circulate locally. The combined offset stays under two metres
and fades to zero along a still bank. Floating crust follows less of the
spreading, opening and closing gaps over the moving heat. The slopes contribute
to the surface normal. None of this motion changes geometry or picking.

Ordinary reaches target about 2.4 m/s at 1 g. Horizontal input speed is capped at 3.6 m/s.
The field already includes the speed gained on one- and two-level descents.
Keeping this transport in map space avoids applying the slope twice. On exposed
vertical cuts the downward tangent supplies 4.8 m/s from either side.

`magmaParcel` traces two half steps through the current. It samples the field
a quarter of the way along the path and follows that velocity to the next
sample at three quarters. The mean velocity carries the crust around the bend.
The last sample can reach about 16.2 m beyond the starting point. Chunk
padding covers this distance, the filter and the bank gradient.
Each parcel samples the convection field and evaluates the texture warp at the
traced position. This carries small eddies, cracks and their heat downstream together.
The shader compares local speed with the speed one second upstream. A faster
reach pulls the crust apart along its cracks. A slower reach piles the crust
up. The response is bounded and uses speed so turning alone leaves the skin intact.

To limit distortion, the shader traces from nearby reference times spaced
3.6 gravity-scaled seconds apart. Each gets a fresh texture origin. Two slow
waves move the overlap through the river without changing the speed of either
sample. A coarse mip of the molten relief travels downstream with the crust
and breaks the transition into smaller pieces. Its timing offset stays within
the interval where both ends resolve to the same material. The shader skips
the second trace outside the 34% overlap.

Within each sample, a broad view of the molten relief collects pieces of
basalt into rafts. The difference in relief, cooling near the bank and the
basalt's own clefts determine which areas cover the melt. Thin film reddens,
then blocks the light as it thickens. Exposed melt retains the authored HDR
emission. The cooler fragments use the solid basalt's colour, normals and
occlusion. Higher rafts take priority where samples overlap.
All channels share the same blend weights.
This surface approximation does not simulate heat transfer or conserve volume.

At close range a single projected layer uses up to nine map reads, including
the optional molten relief reread, the broader height sample and three basalt
maps. A directed current uses one upstream speed sample, one relief mask and one or two moving
layers. Each trace samples the current at its midpoint and the FFT at its source.
Very slow margins also blend in the anchored pool material.
Still pools use only the anchored material. Sloped surfaces may use several
projection axes. The field, FFT and lighting reads are separate. Both kinds
of lava use diffuse lighting for cold rock, with no glossy coat. Heat is added
after shadowing. The solid basalt retains its dimmer red fissures.

### Lava falls and spatter

For drops of three levels or more, `GpuWaterfall.streams` divides a molten
crest into a broad channel and smaller rivulets. Each channel has a rounded
core with a throw determined by the hex and edge. Adjacent channels meet
along a common path from lip to pool so they can flow together at high
discharge. Joined mouths retain their shared corner. The cliff wall at
the bottom of an open mouth is excluded from the lava field's bank lines.
Projecting it onto the upper river would slow and cool the entire crest.
The receiving pool carries its own distance to that wall on its vertices.
The lower pool keeps more rock at its sides, and each stream spreads onto
the surface at its own landing height. Water retains a single sheet.

`GpuWaterfall.sheet` sums segment length divided by mean speed, starting at
2.4 m/s at the crest and gaining speed with lost height. The UVs carry the
coordinate along the crest and this travel time. Red blends the ends into
the pools. Green encodes the thickness from the edges to the core. The
shader varies the width according to the discharge when the melt left
the crest. A gap can open, travel down the cliff and close as the next
surge connects the streams. The same gravity clock drives the folds and
the moving edges. The inlet stays continuous.

OpenGL and Vulkan blend the moving edges over the cliff while keeping
the full channel geometry for depth and picking. Vulkan devices without
independent attachment blending show cooling rock in the gaps. The
animation needs no per-frame mesh updates.

`GpuGeysers` retains the landing position, travel time, crest coordinate and
thickness of each column. At each possible launch it samples the arriving
flow between the two nearest columns. An open gap emits nothing. A surge
feeds a wider fan with faster, heavier tongues and high beads. Each launch
keeps its initial velocity as the stream shifts, so airborne clots finish
their arcs when a channel dries up.

The CPU and both shaders share the surge parameters and gravity clock.
Only the shader adds the fine texture tears. The spray needs no GPU readback.
Loose fragments still fall beside the stream, and vents and shallow grades
retain their intermittent bursts. These effects share the existing culled
spray batch and its 96-quad limit per source. They leave geyser state and
game rules unchanged.

### Light and glow

All main 3D boards capture the scene in RGBA16F, preserving radiance above diffuse
white through linear material outputs and scene blending. Only boards containing
molten tiles run heat passes. The atmosphere composite separates
strong warm HDR highlights from ordinary surface lighting, so their energy
does not inherit the night surface tint/desaturation. Fog, sand and exposure still
affect their appearance before the common display shoulder and tactical FoV.

`GpuHeatGlow` extracts visible hot radiance at quarter resolution and blurs it in
two separable five-fetch passes using two reusable targets. It reads the completed
scene, so foreground objects occlude the source without another terrain draw.
Fog attenuates the source before blur; sand also attenuates the halo in the final
composite. With tactical FoV active, each source texel is attenuated by the shared
visibility opacity before downsampling, preventing hidden heat from bleeding into
a visible neighbour. The final composite retains its normal FoV treatment.

The halo models camera glare. Its warm-radiance selector is an approximation rather than a material
mask: sufficiently bright warm fire may also glow on a molten board, while ordinary
white reflections are excluded. Ordinary reflected highlights also retain values
above one until shared exposure and tone mapping, whether or not lava is present.
Scene alpha blending and heat extraction operate on linear radiance; see the
[scene color contract](gpu-atmosphere.md#scene-depth-fog-and-composition).

Local illumination is a separate diffuse contribution in the existing lit shaders.
`GpuLavaLighting` derives disk-like emitters from the installed terrain snapshot and
keeps those the captured client LOS shows. Molten tiles emit strongly; cooling crust
retains 3.5% source power. Every visible emitter, lava and fungal alike, is binned on
a board-plane grid of one hex width per cell, into each cell its reach overlaps. The
falloff reaches exactly zero at twice the source size, so the binning drops only
zero contributions. One RGBA32F texture holds each cell's first and end entry texel,
then the entries: two texels for a point, four for a segment, which flags itself by
a negative power and adds its far end and tube radius. `lavaLighting` reads its
pixel's cell with `texelFetch` and evaluates only those emitters; a point entry
takes its two fetches and its own maths, with only the sign test added. A segment (a
laser or PPC beam, or a flamer stream from its nozzle to its leading packet) is binned
into every cell its capsule touches. It lights a pixel from its nearest point, with
its power divided by 1 + 0.7 × its length in sizes: in all, a flamer stream lights
about as much as one point of that power, a thin laser beam about two thirds. It
glints from its point nearest the mirrored ray (Karis 2013, tube lights), widened
across by its tube and normalized along its length, so calm water mirrors a beam all
along it. A beam also has a point light where it strikes, both at 0.35 hex: 0.45 along
a medium laser and 0.5 at its strike (`GpuAttackEffects.BEAM_LIGHT`, `STRIKE_LIGHT`),
12 and 1.5 for a standard PPC's bolt (`PPC_BEAM_LIGHT`, `PPC_STRIKE_LIGHT`), a bright
band along it and a broad glow on its target. A charging PPC lights the ground round
it with 8 (`PPC_CHARGE_LIGHT`). A laser's or PPC's lights scale linearly with its
positive damage at the shot's range in hexes against these, 5 and 10, held between
0.4 and 3 times (`GpuAttackEffects.beamScale`); weapons without positive damage keep
the reference power. PPC arcs and TAG lines do not light. The list grows with the
emitters, within its packed texture capacity, and is rebuilt and uploaded only when
the visible emitters change. The
same environment attribute reaches terrain, units, buildings, props and water without
extra render passes or game state; water walks the list once for its irradiance and
its reflection. Changing terrain or board scale refreshes positions; removing all
visible emitters empties the list. This is a short-range lighting approximation, with no obstacle
shadow rays or global illumination; light can leak through nearby geometry. The
camera halo and local lighting both respect captured visibility, through their own
existing render paths.

Relief uses normals and bounded parallax, not geometric displacement, so silhouettes
and picking remain the existing board geometry. Crust traces two to twelve depth
layers according to the projected relief ray's screen footprint, with a refined
intersection to preserve its occluding slab edges. The full texture-coordinate
Jacobian accounts for anisotropic views; a conservative bound skips its inversion
when the twelve-layer budget is already required. Below half a pixel, crust uses
a single height offset; exactly zero parallax skips relief work. All aligned
colour, heat and normal samples remain. Flowing lava uses a single height offset where the
parallax spans a pixel, with the cooling rock moving above it.
The crust bake concentrates relief in the thick plates and
gives fine rock grain only shallow relief. Fissure-wall glow stays close to the gaps.
The shader audit records measured costs and validation separately from
these implementation details: [magma material and timing](gpu-shader-audit.md#magma-material-and-timing).

The final native review verifies finite scene/material output, quiet rough
cooling skin alongside HDR rifts, gravity pause/recovery, motion continuity,
day/night rendering and live material edits. The motion test tracks six speeds
in both the crust and the heat and compares changes over 0.7 and 1.4 seconds at multiple
starting times to catch the former rhythmic return of bright patches.
It also measures local changes in heat after subtracting downstream travel
and checks their correlation one reference interval later. Sheet tests check
motion at two speeds and the increasing speed along the actual mesh.
It also follows a patch for 40 pixels in uniform flow with and without a frozen
convection field and checks exposed heat under acceleration and deceleration.
The review also exposed a zero normal at
collapsed waterfall-lip endpoints: `GpuWaterfall` now uses the limiting outward
path tangent there, preserving mouth slope and mesh positions. The shared repair
applies to both water and molten falls.
The boundary palette shares its world-space footprint before
coverage branches. It skips zero-weight volcanic overlays only after shore
coverage is resolved, and retains any volcanic substrate that can acquire sand
exposure. One surface sample supplies both crust and cooled-bank palette entries;
each retains its own emission strength. Ordinary palette evaluation no longer
contains a redundant volcanic relief path. Duplicate family slots also reuse their
contact noise. Shared bank lighting reuses its dielectric response and local
irradiance instead of evaluating them twice. Measured costs and remaining
limitations are recorded in the shader audit.

## Assets

The Material Maker projects `mm-data/tools/materials/terrain/lava/lava-crust` and `lava-flow`
export each material as a Godot 4 `ShaderMaterial` of its preview shader, `lava-flow.gdshader` or
`lava-crust.gdshader` ([board materials](gpu-board-materials.md#shadermaterials)), with heat kept apart
from the basalt reflectance as its emission. The board uses the relief and thermal maps from
`lava-flow` together with the colour, relief and normals from `lava-crust`
for the floating fragments. Riverbanks come from the board geometry and
shore field. The Vulkan material array includes basalt even when the only
volcanic hexes are molten.

`GpuAssets.lavaEmission` derives the local light colour from the average linear
emitted radiance of the authored melt. The bounded light approximation does
not integrate the changing area of exposed melt on each frame.

The [flow project](../../mm-data/tools/materials/terrain/lava/lava-flow/) uses
[Lava 005](https://ambientcg.com/a/Lava005) and keeps the motion across its 24 m span. The [crust project](../../mm-data/tools/materials/terrain/lava/lava-crust/)
samples [Cracked dry mud 03](https://polyhaven.com/a/mud_cracked_dry_03) across 12 m.
The plates use its relief to expose incandescent material in the deepest fissures.
The installed [maps and descriptors](../../mm-data/data/models/board/textures/terrain/lava/)
sit together. For the crust, the Material Maker Original Maps target writes only the descriptor.

| File | Use |
| --- | --- |
| `NAME_albedo.png` | Surface colour under the material tint |
| `NAME_normal.png` | OpenGL tangent normal |
| `lava-crust_orm.png` | Occlusion, roughness and metallic channels |
| `lava-flow_roughness.png` | Roughness of the skin on the melt |
| `NAME_heightmap.png` | Relief for both materials. On solid crust it also locates the heat and glow. |
| `lava-flow_emission.png` | Radiance of the exposed melt and the fraction of the surface it occupies |

For the crust, `GpuMaterialMaps` evaluates `max(0, 1 - height / limit) ^ power` on linear height.
`heat_height` and `emission_power` set the bright core. `glow_height` and `mask_power` place
a softer fringe along each fissure. For the flow, `emission_power` and `emission_tint` turn the emission
map into linear radiance and `mask_power` turns its red channel into melt coverage.
The GPU has four layers for each set. The surface layer carries height, roughness, occlusion
and relief scale. The heat layer carries molten RGB or crust intensity plus the corresponding
mask in alpha. Colour and normals occupy the other two layers.

Metalness is zero and opacity is one. Height, normals and the shader's relief range
use the same quantized field. Each layer samples its aligned maps at the same
advected/parallax coordinates. Mipmaps and supported anisotropic filtering handle
distance. `GpuAssets.fullSizeMaps` uploads each set's colour to `u_fullSizeColor` and its
normal, surface and heat to `u_fullSizeData`, with the other full-size maps, so they take
two texture units; `GpuMagmaShader` tells the program which layers are its set's
(`u_magmaLayers`) and where the floating basalt lives (`u_magmaCrustLayers`).
`GpuAssets` owns and disposes the arrays. Every map of
both sets is required.
Gradle's existing `stageDataFiles` copies the runtime maps into MegaMek's data folder.
