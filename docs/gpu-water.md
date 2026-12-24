# Water, shores and flow

Water consists of solid bank/bed geometry, a transparent surface, and effects at
falls or moving units. The board supplies liquid type, elevation and depth;
the renderer derives appearance and currents from those facts.

## Where to change what

All Java classes below are in `client/ui/clientGUI/boardview/gpu`.

| Owner | Responsibility |
| --- | --- |
| `BoardLiquid` | Captures liquid family, theme and appearance from a rules hex. |
| `BoardSurface` | Constructs the shore, bed, sloping streams and boundaries used by rendering and support queries. |
| `BoardRelief` | Supplies the adjoining land/cliff geometry and shared corner positions. |
| `BoardRiver`, `BoardFlow` | Derive connected stream paths and continuous visual current directions. |
| `WaterField` | Packs depth, shore distance and current on a shared lattice and locates the lines where water breaks. |
| `GpuWaterfall` | Builds falling sheets, their receiving-pool contacts and spray geometry. |
| `GpuOcean` | Evolves the shared wind-wave cascades on the GPU. |
| `GpuWaterWaves` | Samples pools and descents on a world-aligned lattice by LOD, preserving the canonical bed and picking surface. |
| `GpuWaterExposure` | Derives a coarse directional wind-fetch map; water running off the board edge continues beyond it. |
| `VulkanWater` | Assembles the field atlas, indexed water meshes, falling sheets and spray instances. |
| `GpuWaders`, `VulkanWake`, `VulkanSplashes` | Add posed-unit water contacts, wakes and entry spray. |

Change a bank silhouette in `BoardSurface`/`BoardRelief`; change color,
transparency or foam in the water shaders. Changing shader depth cannot fix
incorrect bed geometry. [Ice](gpu-ice.md) and [magma](gpu-magma.md) have separate
material and visibility contracts.

## Shore and bed geometry

The nominal water level follows the hex elevation with a small rendering
clearance. Positive game depth lowers the bed by that many terrain levels;
zero-depth water has a shallow visual recess. The center's depth anchor remains
fixed when shaping a bank.

`BoardSurface.shore` derives a continuous boundary from nearby land, connected
water and hard construction. Its `SHORE_*`, `BEACH`, `HUG` and `PLUNGE_POOL`
constants control boundary shape and bank profile. Shared mouths and corner
positions must agree between neighboring hexes, including across chunks. Shore
queries can depend on the second ring of neighbors: an edit must invalidate
those dependents as well as the changed hex.

Corner displacement searches outward from the corner's own wet/dry state. A
search starting at the far end can select the opposite concrete bank across a
narrow channel and extend a natural peninsula into the water. At natural-bank
joins with fixed cliff/quay endpoints, shoreline corrections taper within the
actual relief boundary. That boundary is built once and reused for the top;
using only the moved hex corners can fold the bank beneath adjacent grass.
These corrections keep the existing shore samples and material/shader paths.

Water standing above paving keeps a vertical concrete wall on that edge, from the paving up to its level
(`BoardRelief.canal`). A body of water that stands above paving in every hex, its land paving, is a canal
(`BoardRelief.canalHex`, at most 64 hexes): a channel of one width inside concrete shoulders at the hex's level
(`BoardSurface.canalField`). Each point belongs to the spoke from the centre to a mouth's middle nearest it in bearing
and lies in that spoke's straight strip, so strips meet in mitred corners and the next canal meets a mouth at the same
width; with no mouth it is a hexagonal basin. The lining falls steeply to a level floor (`canalBed`), cast concrete like
the shoulders (`BoardRelief.lining`), the water a little below the shoulders. Where a deck's road comes down, the ramp's
footprint is cut straight into the concrete (`cutRamps`, `openRamps`): ground and water inside it give way to a floor
under the ramp, upright faces join it to the shoulder or, where a bend's channel reaches under the ramp's block, to the
lining. Water level with paving keeps its quays.

Mouth tangent corrections retain ordinary bends through two bank widths, then
smoothly limit the excess to one more width. An almost radial mouth tangent can
otherwise extend a long pointed shelf into the channel below a raised bank.
The bounded correction leaves shared mouth endpoints intact and reuses the
existing radial trace and samples for the bank, bed, water and picking.

At a level built bridge landing, road clearance lets the natural bank recede
inland; the existing bridge footing extends onto that bank. Pinning the road's
upper rim to the hex edge instead creates a thin grassy overhang beneath the
deck. The exception is limited to the connected landing corridor at or below
deck height. Other roads, higher cliffs, tunnels, natural bridges and unequal
height approaches retain their clearance. Approach classification is cached
while preparing the mesh and adds no rendering pass or shader work.

Cliff classification includes the depth beneath the waterline. A bank two levels
above water with a one-level-deep bed presents a three-level wall.
`BoardRelief.DEFAULT_CLIFFS_INTO_WATER` controls whether detailed natural cliffs
meet the water directly or retain the normal beach/setback. When enabled, the
cliff-foot contour must feed both the surface mesh and the shore-distance field.

`BoardSurface.meetWetCliffs` intersects the actual submerged/dry wall triangles
at water height. It retains intermediate bends in that contact contour, rather
than connecting only the original rim samples. Flat pools are retriangulated;
graded surfaces refine affected rim intervals while retaining their interior rings.
`waterBoundary(edge)` publishes the derived contour to the field, so foam and
coverage follow the drawn shoreline. Near-duplicate vertices are merged to avoid
tiny reversed faces.

Submerged cliffs and projecting rocks also need the shared water optics.
`GpuTerrain.sculptVertex` and `terrain-sculpt.frag` encode the water palette
and fractional surface height while retaining the rock projection. Dry portions
must remain dry; a material correction cannot cover a geometric shoreline gap.

Adjacent water hexes at the same surface level can have different depths. They
share mouth profiles and slope beneath the surface toward their own depth anchors.
Picking and unit support use the canonical surface; `BoardGeometry.footprint`
also accounts for displaced shore corners. A visible waterline change therefore
needs corresponding footprint, support and field updates.

Natural riverbanks reuse `BoardRiver`'s existing width-noise sample at a shorter
world-space scale for small irregularities. The sample count, radius limits and
shore mesh resolution stay unchanged. The same contour still supplies the bed,
water, ice and picking geometry.

Open-water banks grade down across their existing rows instead of keeping a flat
shelf with a narrow drop at the water. Mouth stubs use the same grade on both
sides of each hex seam. This changes vertex heights without adding rows or shore
searches. Frozen-water banks use the same grade while their ice surface and
support contour remain fixed. Level molten banks keep a flat shelf down to a narrow
lip; beside a short descent lava uses the water's graded bank.

`terrain-sculpt.frag` uses its existing broad/fine material fields to vary the
soil/gravel margin above the waterline, with a narrower damp strip inside it.
The material fade spans the full exposed bank with linear coverage, rather than
stacked height smoothsteps that compress it into a sharp strip. Both effects
fade below the dry rim to preserve the adjoining land's material. This
uses the existing bank and debris material roles, so snow, dune sand and
turf give way to exposed sediment before reaching the water. Depth-zero grass
and tropical shores retain turf farther down the exposed bank, with the same
sediment at the wet toe and below water. Their grass roots use the finished bank
and local water reference, including where that bank extends into a land hex.
Exposed bank vertices retain their pool's water-height reference; actual submersion still
controls water absorption. This adds no maps, passes or shoreline objects.
At the outer edge, the original material slots remain in use until their weights
fade to zero. On earth banks, cover then fades into soil before soil fades into
gravel, avoiding a visible third role being discarded halfway through the
transition. On positive-depth banks, grass and tropical turf finish fading into
soil at 60% of the bank; gravel starts at 90%. Depth-zero turf cubes the sediment
progress before these transitions, keeping the green cover closer to the wet toe.
Other covers retain their previous 90% soil transition.
Rock cliffs keep their existing strongest-two-role selection. Mixed-cover
draws also use the existing second role inside this narrow band to retain the fade.
The two-role limit within each material is unchanged, although the band activates
the existing second material lookup on more pixels. Exposed banks skip underwater
tint and caustics calculations, whose contribution is zero above the waterline.

Still, open clear water deposits fine sand along low natural shores. The
`beach-ground` material uses the grain and warm colour of `sand-ground`.
On a DESERT shore the sand picks up a warmer ochre tint in proportion to
the desert cover. The hardpan remains visible inland. The same rules for
currents and lake size keep river and pond banks free of beach sand.
On mapped SAND near the water, low ridges curve roughly parallel to the bank.
The shader blends offsets to nearby shore segments before shaping the relief.
This leaves the grain fixed in world space as the direction changes around
a bend. Ridges die away at the wet edge and give way to the wind ripples
inland. Their contrast fades with pixel size. A same-level river or pond can
guide existing SAND without depositing a beach over its gravel. Where
a river meets a beach, both banks and the shallow bed use distance from the
same shoreline, with the tallest pebbles showing through the sand first.
The sandy shelf gives way to gravel 0.25 to 0.6 levels below the waterline.

At the foot of a raised dune, `BoardSurfaceBlend` samples the layer exposed
at the bank's elevation. The same layer supplies the shallow bed. In depth-zero
water the low parts of the margin collect some loose sand, using the bank's
existing variation. Grass patches exposed through the dune continue over
the rim. Level SAND still extends into the shallows.

`GpuTerrain.beachShore` supplies the water level of each shore edge.
`terrain-beach.glsl` uses the rendered height and slope to taper sand at the
foot of a rise, within the first quarter level. The meadow map uses the same
dry margin so grass can grow above the beach. The sculpt shader blends the
baked sand over the finished surface in the existing draw, sampling colour
with height and normal with occlusion only where sand contributes. The
board's terrain and movement rules stay unchanged.

On a one-level bank above water one level deep, `BoardRelief.band` rounds
the exposed slope into the level shore. Running a single curve from the
bed to the rim made the mesh steepest exactly where its normals faced up,
stretching the sand and leaving dark wedges in the sun. The exposed curve
uses the existing rows and keeps both ends fixed. The bed and the water
outline retain their own profiles.

Water-tagged ground stores its foot/rim distances in the wall-oriented order
expected by the shore material. Converting dry ground must swap these channels;
otherwise a slope's foot is shaded as a turf rim and produces a hard green strip.
Drowned cliffs already use the wall order and keep it. Depth-zero ownership is
encoded as `-1 - distance` in the second shore UV, then decoded before shading;
this reuses the existing vertex layout. Desert and Mars depth-zero surfaces mix
their original near-water sediment curve 50/50 with the broader deposit curve.
Their deeper beds retain the existing deposit textures and treatment.

Exposed depth-zero bars keep their existing relief above water. During bed material
preparation, the portions outside water coverage retain their own pool's height
and depth-zero marker too. This lets the same sediment fade cross the waterline
instead of cutting directly to dry grass or sand along clipped triangles, which
made joined banks look like a second coast. Already submerged pieces keep their
covering water's metadata. Geometry, water opacity and shader programs are unchanged.

Natural slopes facing water or dry land feather their shading normals into the shared ground at
the foot and crest, using the existing 1.5-metre contact distance capped at half
the exposed height. The submerged continuation can otherwise leave a steep
normal at the exposed foot, creating a sharp turf/soil seam. Both sides of a
wet/dry corner use the same feather so the grass/soil blend stays continuous.
Concrete and cliff faces keep their existing treatment. This changes only
the prepared vertex normals, not positions, triangle counts or picking geometry.

## Streams, falls and board edges

Connected water descends continuously over one- and two-level steps; larger drops
form falls. The stream surface, its bed and the adjoining banks share the same
mouth geometry. `BoardRiver` supplies the path and `BoardFlow` supplies currents,
so direction changes remain continuous across hex boundaries. Only water open on
five or more sides at its own level is a lake's still body, together with the water
beside it; a river that widens to two hexes or runs through shallows stays open on
fewer sides and keeps its current.
Current direction uses height first: direct descents take priority, and higher
inlets feed the branches of a level receiving reach. A branch can continue off
the board while another drains into a lower pool. Without height evidence, a
narrow channel entering at the board edge feeds a wider lake or ocean. For this
inference the whole opening must be less than five hexes wide. A broad coast can
have just one row of water left on the map, with few neighbours along that row.
Level water with no lake runs to its mouth (its hexes at the board edge, side by side) with
the lowest land within two hexes (ties go south, then east), so the rivers of the
standard map sheets, level from edge to edge, run. Level water that leaves the
board by two or more mouths and is nowhere five hexes wide (no hex has water two
hexes around it on every side) is a river throughout: its pools and braids are no
lake's body and run with it. Level water closed inside the board stays still.
An author's current on a water hex (`HexAppearance.current`, the side its water
leaves by; the editor's Current row on the hex's water card, stored as the
`water` appearance's variant `water/current-<side>`) takes the place of the
lowest-ground choice: the level water runs to the mouth reached first from the hex
that current leaves into, and is a river whatever its width. Height still comes
first: water with a higher inlet or a lower outlet follows its fall.
Closed lakes keep their local waves. Water and lava share the river routing,
the pressure calculation and the continuous current-field sampler.

On a level stretch with an inlet, an outlet and more than one possible path,
`BoardFlow` estimates steady flow when the board changes. Each open edge carries
flux proportional to the pressure difference between its ends. The solver
starts from the routing distances and balances inflow and outflow at each hex
for up to 48 passes. This carries a current across a wide section between
drops even when the width alone would suggest a lake. The current can divide
at a fork, slow as a channel widens and accelerate as it narrows. Simple
channels keep their routed velocities. Closed pools need no pressure solve.

Terrain chunks sample the resulting vectors into their existing fields.
At each water sample, every connected downhill opening pulls toward its
own edge with a weight that falls smoothly with distance to the opening.
The vectors can cancel at a divide. A single hex can feed falls on opposite
sides, with a slow middle and accelerating flow toward each lip. The upper
pool supplies the field out to the bowed crest. A single waterfall keeps its
approach speed, while multiple falls share the available motion.

The terrain builder measures the local downhill direction from the drawn
surface heights. It preserves lateral momentum and adds the missing downhill
component on the shoulders of a chute. Banks and free falls break the height
stencil. The bank distance gradient then turns the current along solid walls.
Both backends advect ripples and foam with the same filtered velocity, including
in thin water. All these corrections fit in the existing two current channels.
[Lava](gpu-magma.md) has a lower speed, more drag at the banks and a different surface treatment.
The approximation moves visible material over a fixed liquid surface. It
does not evolve liquid volume, flood neighbouring hexes or affect game rules.

Vulkan also carries surface history through that field. `VulkanLiquidTransport`
tracks two RGBA8 time slices per flowing liquid, with an 8 MiB limit per pair.
The compute pass traces each wet sample back through the midpoint velocity.
Water carries foam, suspended sediment and lateral turns from obstructions.
Sediment settles more slowly than the bubbles disperse. Lava carries cooling
age, compression and fractures, so a stretched raft exposes hot melt and a
slowing reach collects thicker crust. The two liquids use separate atlases.

The renderer interpolates ten steps per second on the gravity-adjusted liquid
clock. Holding that clock still freezes the transport. A rewind, a new board
revision or a jump of more than four steps seeds the surface from current local
conditions. The simulation runs in board space and preserves the depth and
picking buffers. `VulkanSprayCheck` compares identical views at two frame rates,
while paused and after a seek.

For drops of one or two levels, `BoardSurface` projects each sample along the
line between the two pool centres. The bed and surface follow the same eased
profile through the mouth. Its exact shared heights take precedence at bends and
forks. Each spoke stays between the centre and rim heights so that a neighbouring
chute cannot raise a ridge across a level spillway. On gentle grades the dry
bank meets the river halfway down and eases back to the plateau over twelve
metres. Lava channels share this bank. Built banks, sheer cliffs and falls retain
separate rim geometry.

For a two-level natural rapid, `BoardSurface.StreamSlope` places two lips in
each half of the descent, separated by short shelves. Each lip bends across
the current. Its position is constant along a given line of flow so the
profile stays downhill. The bed, water, rocks, standing foam and spray use
the same profile. Both halves still meet at the shared mouth.

On the high side, a wide feeder narrows between the resistant shoulders
before the first drop. The inset fades at the opposite end of the bank.
Two chutes sharing a bank each shape their own half. The river scours
the bed just inside the waterline, leaving the shared outline fixed.

In jointed rock the channel cuts into the dry plateau. `BoardRelief` leaves
uneven shoulders and continues the local bedding through the sides of the
cut. Near the water the crest and foot of each cliff column line up across
the slope. The face can project out over a softer bed without crossing the
next column. Close up, extra interior rows resolve the ledges and short
diagonals keep the faces aligned with their shading normals. Corner rows,
the shore and the mouth keep their shared samples when adjacent chunks draw
at different detail levels. Fallen blocks sit on the lower shelves of the
cliff and along the pool. The central two fifths of the hex width remain
available for the stream.

The cut uses the neighbouring cliff's projected bedding. The area of each
triangle on the three projection planes limits their weights, so a rounded
normal at the rim cannot stretch the cap across an upright wall. The
colour and normal maps resolve the same fine chips at close range.

The terrain shader needs a local water height even at dry vertices outside
the channel. On a descent the nearest segment of the waterline supplies that
height. The wet margin fades inland and the encoded water height on exposed
ground never exceeds the ground itself. Exposed strips of bed between the
stepped water samples keep the same damp margin as the bank. Where a steep
current scours the bed, less pale gravel shows through. The submerged bed
and rock projections still use the full column.

At a shared mouth both meshes use the tangent of the same downhill profile.
The three-way corners stay level. Travelling crests move down
the grade while smaller standing waves break over the bed. Both run on the
gravity-scaled water clock. Looking upstream from the lower pool, the bed can
sit above the camera. Projecting the eye ray onto the undisturbed water normal
keeps the bed submerged even there.

At water level the screen-space refraction search can fall short of the bed
and stretch an image of the submerged bank across the pool. Where the
sample is much shallower than the local column, the shader fades that image
into scattered light. Surface contacts and steep drops keep their detail.

Speed increases with the height lost. Whitewater builds below the lip and decays
into the receiving pool. A fixed noise sample on agitated pixels anchors the
breaking crests to the bed. The distance to the bank shapes the strands of foam
that trail through constrictions. Each phase forms its own foam before the
phases crossfade. Two finer samples from the same mipmapped texture, one per
phase on flowing or agitated pixels, break up the foam and scatter the highlights.
The moving phases pick up fresh texture at zero weight as the cycle repeats.
On a descent the foam travels across the shelf and down the face. Both
phases use the undisturbed elevation as well as horizontal travel, including
when filtering their texture footprints. The flow blends fixed channel
bearings where it bends. In steep gaps narrower than a current sample,
the downhill slope restores surface motion lost to the neighbouring rock.
Raised crests break into whitecaps and the suspended air softens the light
from the bed.
A level reach marked as rapids can still churn without a net downstream
direction when there is no inferred outlet.

On a two-level descent with a natural high bank and at least one level of
source depth, `BoardRelief` seats staggered groups of local rock in the bed.
Only the buried part extends to the deep floor. The exposed crowns stay low
and clear of the unit anchors. Paved channels, flooded fields and frozen
surfaces keep their existing profiles.

`WaterField` uses the rock faces that intersect the water to split the
current. It leaves enough pressure in the approach to divert the two jets
around each block. A standing crest forms on the uphill face and the jets
leave streaks of foam as they rejoin. Spray starts on the wet side of that
same contour. Direct hits throw droplets up and to both sides, while glancing
hits skim along the rock. The slope of the local waterline controls how far
the wet sheen reaches up the rock.

Where the bed levels out, the incoming jet forms a hydraulic jump. Its width
follows the mouth and the upstream depth. The receiving pool owns one line
of turbulence and spray per inlet. It uses the same foam, waves and instanced
spray as a waterfall. Smaller bursts upstream launch relative to the local
grade, so the droplets follow the slope as they fall. On the 32x17 Kozice
Valley board, water descends from 0913 to 0812 between the sandstone banks
of 0912 and 0813. `BoardWaterSlopeTest` checks the four distinct drops,
spray origins, currents on both sides of the boulders and shared geometry.

`WaterField.Pools` estimates a waterfall's supply once per terrain build.
The current at the lip, the connected currents feeding it and their upstream
depths determine the effective width and speed. At a fork each outlet takes
a share based on its width and the incoming flow directed toward it. Equal
openings with no incoming current receive equal shares. The square root of
the share scales both the opening and the launch speed. The receiving pool's
depth has no effect on the supply. This is a visual approximation of steady
flow. It never drains a hex or changes movement rules.

At a shallow outlet, the riverbed rises above the water on the free sides
of the crest. The bed and the sheet share the same opening. Water gathers
into that opening before it leaves the ledge, and permanently dry strips
end at the crest. Exposed rocks below the lip take their water tint only
from pools below them.

The first strip of the waterfall mesh lies flat between the river and the
crest. It keeps the river's depth, agitation, foam and reflections. The bed
under a full-width approach stays submerged. As water turns over the lip,
moving streaks of entrained air break up the transition to the falling sheet.

`GpuWaterfall` measures the vertical drop from the crest to each row of
the sheet. One level is six metres whatever the displayed level height.
Water leaves horizontally, so a faster current carries it farther out over
the lip without shortening the fall. At standard gravity the flight time
is `sqrt(2 * dropMetres / 9.81)`, about 2.21 seconds for four levels.
Foam and spray use the arrival time at the local height of the receiving pool.
Each column samples that height at its final horizontal position, including
the outward bend of the stream. This keeps the impact on sloping water.
Joined crests share a speed and texture phase at the corner.
OpenGL and Vulkan use the same `water-sheet.glsl` and `water-discharge.glsl`.
The coordinate along the crest and the time a packet left it determine which
strands are thick, thin or separated. The river current, falling sheet,
foam and spray share a clock that advances at the square root of the scenario
gravity in g. Changes in gravity preserve animation phase. Wind and rain
keep their own timing.

The bottom row supplies each spray launch with a position, crest coordinate,
travel time and thickness. The vertex shader samples the arriving water at
launch. An open gap stops new spray while the droplets already in flight
finish their arcs. Mist drifts with the recent wind. The upper limits per
mouth are still 80 puffs, 64 beads and 12 mist sprites. No readback or
per-frame mesh update is needed.

The receiving pool uses two segments of that landing line for foam and
agitation. Foam persists between surges and travels outward. The sheet fades
into the boil as it enters the pool. Both renderers draw the pools first,
then the falling sheets and finally the spray.

In Vulkan, the gradient of the landing distance steers ripples away from the
impact in world space. A surge reaches each part of the pool after its flight
and outward travel. The current pulls apart the resulting foam while bubbles
below it soften the reflection. These changes use the existing pool vertices.

Vulkan traces reflections into the same opaque colour and depth snapshot as refraction.
The copy covers the visible water bounds plus the allowed ray reach. Scene reflections
are disabled under a visibility mask and in tactical view, where the mask or the icons
would otherwise be applied too late. Larger wave facets steer the ray. Four refinements
of the first depth crossing locate a nearby bank, building, tree or unit. A growing
depth tolerance accommodates foliage while rejecting foreground silhouettes.
Rough water, screen edges and long or missing rays blend back into the existing sky
and clouds within the same Fresnel budget. Only the open surface and the level part
of a waterfall lip trace a ray. No scene geometry is drawn a second time.

At the bank the visible bed
can be farther away than the vertical depth suggests. The eye ray supplies
the extra optical depth there. On a steep grade a ray can pass through the
surface and miss the bed altogether. Scattered light fills that part of the
column so the sky cannot appear as a blue strip across the stream.
Near a flowing bank the mean deflection can consume the whole screen-space
search radius. Removing most of that steady offset leaves room for moving
ripples to distort the submerged join between the wall and the bed.

A gap in a falling sheet can reveal a lower pool belonging to another
terrain chunk. Vulkan blends the streams over the completed water surface
within the same pass. This preserves the lower pool without another scene
copy. Devices without independent color and ID blending use a screen-space
coverage pattern. The closest impact is projected onto the wave vertices.
Spray uses the existing depth attachment to fade into the receiving water
and rock at the point of contact.

Water that runs into the board edge, rivers included, is cut off there with the
board and shows a cut surface. The cut shares
the surface's wave vertex program: its top vertices (colour G zero) follow the
waves at the same rest positions as the surface's border samples, so the section
shows the wave profile without a gap. Its bottom stays on the bed.

Beyond the board the water goes on. Before the faded features and the water blend,
`water-beyond.frag` draws the far side of every section (its back faces, a chunk's
`beyondRenderables`, same wave program) opaque black, depth-tested against the scene and
writing no depth. A view through the water that leaves the board therefore gets no light
back, as from water too deep to show its bed, instead of the sky that the surface alone
(at most `WATER_MAX_OPACITY`) would leave showing. Compared with the same views over water
that really continues past the edge, the affected pixels differ by a mean RGB error of 7–18,
against 74–118 with the sky showing (NVIDIA). Beyond a shallow edge the view is dark rather
than a continuing bed. The pass costs a draw per section material in each visible chunk,
with a constant fragment.

## Color, waves and interaction

`water.frag` shades open water, cuts and falling sheets. `water-motion.glsl`
displaces the surface, `water-river.glsl` carries foam and ripples with the
current and `water-sheet.glsl` shapes free falls. The spray pass uses
`water-spray.glsl` for flight and `water-spray.frag` for shading.

`WaterField.palette` selects clear, Mars, volcanic or hazardous water.
`water-optics.glsl` supplies the absorption and scattering shared with
submerged ground. Compatible neighbouring water at the same level blends
optical inputs. Ice and magma retain their own materials.

Water retains its original added optical tint over the first 0.05 depth levels
and minimum surface opacity over the first 0.1 levels. Depth-zero water has only
about 0.056 levels over its bed, so a wider ramp makes it appear almost dry.
The surface and submerged terrain share `waterTransmission`; the land-material
fade does not increase water transparency. Shallow water takes its colour from the
bed seen through it, stones and caustics included: the surface adds only what a
deepening column scatters back (nothing in the first 0.1 levels, all of it by 1.6).
A river's gravel bed is drawn 2.6 times paler under more than 0.1 levels of water
(`terrain-sculpt.frag`), as washed gravel is paler than its banks' soil.

Clear water comes in three kinds that grade into one another, at 6 m a level
(`water-optics.glsl`, the file-scope `waterCoast` and `waterOpen` that whoever shades
water sets first):

| Kind | Where | Bed light kept at 1 / 2 levels (green) | Tone |
|---|---|---|---|
| Running (`waterCoast` 0) | where the surface current runs | 29 % / 9 % | blue-green |
| Coastal (`waterCoast` 1) | still water: ponds, lakes, a sea along its coast | 15 % / 2 % | sea-green |
| Open sea (`waterOpen` 1) | still water far from land | as coastal | blue |

The surface and the cut at the board edge use the same current and distance from
land at the undisplaced position. Turning off water effects leaves these inputs
intact. `waterColumn` sets `waterCoast` to one minus the flow share, so a river's tail
into a lake blends over a few hexes. `waterOpen` rises smoothly from 0 within 60 m
of land through 0.5 at 120 m to 1 at 180 m (`waterOffshore`, `water-wave.glsl`). That
distance is the lower half of `GpuWaterExposure`'s texture, two chamfer sweeps over
its lattice when water coverage changes, read on the surface's vertices; it follows
the coastline, where the four directional fetches would draw a box. The coastal
attenuation, about 0.40 red, 0.12 green and 0.18 blue per metre for a light path of
2.45 times the depth, is the clearest coastal water type as remembered from the
standard tables, not looked up; the running kind is a clear sea's. The existing depth field and opacity
cap remain in use. The cut reads the current once from the existing water field.

`GpuOcean` runs three 128×128 cascades over 250, 55 and 12.5 metre patches, side
by side in one texture, so each transform stage is one draw for all of them: 16
draws a frame. Each cascade owns one band of a fetch-limited JONSWAP spectrum
with Donelan-Banner spreading, cross-faded in power with its neighbours, plus a
low, narrow swell so calm open water keeps moving. Amplitudes are in metres: the
spectrum of a full gale (wind 1, about 20 m/s) gives roughly 3 m significant
height with 70 m crests, a moderate wind about 1.7 m, calm about 0.3 m of swell.
The sea never answers to less than `GpuOcean.CALM_BREEZE` (0.1): the game's Calm
is any wind too light to matter to play, not dead air, so calm water carries a
light breeze's ripples and wavelets where it is deep and open. The spectrum itself
has zero short-wave power at zero wind and grows smoothly through light air
(wind 0–0.15); the numerical minimum wind speed used to keep the spectral
peak finite generates no chop. The residual swell remains
at a roughly 110 m wavelength, about an eight-second period at standard gravity.
As art direction, a full gale is drawn so its tallest waves, crest to trough, reach
`GpuOcean.MAX_WAVE_HEIGHT`, so its crests fold and foam visibly from a tactical
camera. The gain grows with the square of the wind (`GpuOcean.storm`, `u_storm` in
`ocean-initial.frag`); calm water stays physical. Running water divides its
ripple band by the current gain (`GpuOcean.gain`, `u_waterStorm`), so a river's
short chop keeps its real height whatever the configured maximum. Scenario gravity sets both the spectrum's
amplitudes and its wave speeds. In vacuum (`GpuTerrain.setVacuum`, from the visual
pressure, which zero gravity forces to VACUUM) or at zero gravity, `GpuTerrain.update`
derives an airless presentation from the source tiles (`BoardScene.Tile.lunar`): every
surface except CONCRETE uses LUNAR, and the vegetation, snow and black ice disappear with their labels
(trees, grass, plant and fungus scatter, fields, felled timber, biomes, swamp). The
tiles are `barren`, so the relief's field cover grows no shrubs on them; lunar-theme
ground with air keeps its shrubs. In vacuum with gravity, water and hazardous
liquids freeze through the existing ICE flag (`Tile.frozen`) and keep their depth and
labels, magma stays molten, and loose stones, field stones and rough boulders stay.
At zero gravity nothing lies loose either: scatter and field cover go (the tiles are
`bare`, which `BoardScatter.allowed` also denies the relief's field stones and shrubs),
rough boulders give way to bedrock outcrops
([Rough terrain variants](gpu-rough.md#zero-gravity)), and all liquids, magma crust and ice are removed. Each
hex's positive water depth is subtracted from its elevation, and its depth/level
labels become the resulting ground level. Bridges gain that same depth in relative
height, including their height labels, so their decks stay at the original absolute
level. Rendering, picking and support use
this same snapshot after the existing terrain rebuild publishes it. Returning
to air and positive gravity restores the source terrain; game hexes remain unchanged.
Waves travel downwind at their deep-water speed. The choppy displacement gathers
the surface towards each crest, the more so the stronger the wind, so crests are
sharp and troughs broad; that compression, and therefore foam, sits on crests, and
a gale reaches the configured height.

A change of wind never replaces the sea. `ocean-initial.frag` generates the new
spectrum on the GPU in one draw, from normal deviates fixed for the session, and
the spectrum pass blends from the old spectrum towards it over
`GpuOcean.TRANSITION_SECONDS` (8 s). Every wave keeps its phase and keeps
travelling: waves along the new wind grow, the others die away, and foam already
on the water drifts on and thins. A further change during a transition first
freezes the blend where it is, in one more draw, so the sea continues from how it
looks. Nothing is computed on the CPU per change, so dragging the wind sliders
costs two small draws a frame and no hitch. `GpuOcean.wind()` is the eased wind
the sea currently answers to; water shaders read it as `u_waterWind`, and
`u_waterDrift` integrates its travel, so ripples, gust patches, fetch weighting
and foam turn with the waves instead of snapping. Other wind-driven effects keep
the raw `u_wind`.

One finish pass writes, per cascade, slope, height and persistent foam, and for
the longest cascade the displacement and crest compression that move the mesh.
Foam seeds where the steepest crests fold, drifts downwind and thins over a few
seconds. It spreads mostly along the wind, so the simulation itself draws it out
into streaks, which follow the wind as it turns. How much of the sea shows whitecaps is
set directly, not left to how steep the configured sea is: `GpuOcean.foamCover`
gives the share of open sea showing whitecaps up close for a wind, none up to
`FOAM_ONSET`, then rising along `FOAM_CURVE` to `FOAM_COVERAGE` in a full gale.
The defaults keep the gale's foam as the fixed seeding they replaced drew it at
12 m and 1 g (26 %), and give some at half wind (about 3 %) where that had
almost none. The finish pass records how white each texel of open sea would
show, the surface's lace averaged over its noise, in the ripple result's alpha;
each frame a one-pixel pass (`ocean-foam.frag`) compares its mean, the smallest
mipmap level, with the target and moves the crest compression at which the
swell's and the chop's foam seed, both together. The share follows a change of
wind within about twenty seconds and holds whatever `MAX_WAVE_HEIGHT`, gravity
or choppiness. The shader draws
foam dense where it is fresh and frays it into lace; from afar the lace fades
rather than hardening into patches. Detail maps stay fixed in the world: turning them with the wind would
sweep them across the whole board whenever it changed.

`waterWaveEnergy` (`water-wave.glsl`) gives each cascade's share at a point: the
water's own part (bank, depth, current) times the fetch's part (open water across
and upwind). The open surface takes the fetch's part, the broad noise and the gusts,
which vary only over tens of metres, from its vertices (`water-waves.vert`); a fall's
sheet reads them per pixel. Long waves need depth, room across
the water and open water upwind (`GpuWaterExposure`); bays, narrows and shallows
keep only chop and ripples, and every cascade dies out at a real bank. Water that
reaches the board edge continues past it: the exposure map repeats the edge hexes
beyond the board, so a lake or sea that touches the edge has unlimited fetch across
it while a river leaving the board stays narrow. The shore field already treats an
off-board edge as a mouth, not a bank. Descents, falls and ice have no fetch, so
they keep their own current-driven surface. Shading follows the same swell attenuation
as geometry, with only small floors for shorter wind waves; shallow or sheltered
water cannot regain an open sea's swell through a shading floor. In calm air the
long band's exposure uses the available open water rather than an arbitrary local
wind bearing. Waves fade
before elevation transitions, retaining the existing rounded stream descent. This
is a rendering approximation, not a hydraulic solver or a change to movement rules.

Near land the renderer uses `coast-field.glsl` to estimate the
shore normal from the signed bank distance. An offshore probe limits surf in narrow inlets.
The wind raises stronger breakers on exposed shores. Their spacing contracts
towards land, so the crests slow as they approach. Wave sets arrive at different
times along a beach. Two scales of the existing water noise travel with
each breaking crest, leaving patches of foam that thin behind it.

Both backends use `coastBreakers` in `water-river.glsl` for the incoming
wave, broken foam and retreat. Vulkan samples the shore field in the water
fragment shader. It uses the incoming swell and wind chop before shallow-water
damping, so the lee of an island and small calm ponds stay sheltered. The
gravity-adjusted liquid clock drives the wave sets. The wash moves within
the water mesh and the terrain shader supplies the darker wet margin.
OpenGL also projects the wash onto sandy banks using the same timing, with
the bank height limiting run-up.
The water level used for picking, movement and support stays fixed.

A current raises its own surface (`water-pool.glsl`, by the current's share
`running`): riffles a few metres long that travel with it and take the light (the
rapids' detail read, at a lower strength), and foam where it has a cause. One
field read 0.3 hex widths upstream tells where the current comes out of open water
onto a bank, a bar or a rock (the bank is nearer here than it was upstream) and
where land lies just upstream (the lee of a point or a rock). Within 0.2 hex widths
of such a bank the foam noise gathers into a lace drawn from the detail map's
network, its strands thicker towards a patch's core, and the water under it
lightens towards its shallows' colour (the body's shallow-to-deep blend eases back
by up to 35 %). Beside every bank the shear draws a little foam into thin broken
lines that follow the bank. The open channel carries no bank foam. A bridge pier standing
in running water is a bank in the field (`WaterField.Pool`, the shaft's outline
from `BoardBridgeFooting.pierShaft`), so the current foams round it as round a
rock. In still water piers stay out of the field, whose waves die at every bank.

At a retaining wall the water keeps significant depth right to the edge.
`riverWall` compares depth with distance to the bank, so a sloping beach
keeps its shallow wash. The current carries crests past a steep bank, briefly
exposing up to 38 cm of wet wall between them. Vulkan uses the depth of the
visible wall behind the water. OpenGL estimates the exposed strip from the
view angle and the change in shore distance across the screen. Crest height,
current speed and local agitation drive patches of breaking foam. Both paths
reuse the river detail samples and keep the mesh, depth and picking fixed.

Each of the two advection phases draws its own foam and fades it whole, so the
cover holds steady through the cycle. From afar the detail map's mip levels average the lace away:
at 60 px a hex it is a light speckle, at 30 px a hex the river is its plain colour. A
running pixel pays the rapids' two detail reads, and within 0.22 hex widths of a
bank the upstream field read and the foam's arithmetic; still water does not:
`waterFlowShare` (`water-current.glsl`) starts at 0.001 hex widths a second, because
a still current comes back from the field a hair off zero and a share above zero
would send every lake pixel down the running-water branches. Large
clear/silty patches are not used to indicate flow, and the coarse churn and
broken foam patches belong to rapids, descending water and falls.

`WaterField.surfaceCurrents` derives the renderer's current map from `BoardFlow`
once per terrain update. It extends small motion into connected still water with
a smooth four-hex fade, before the existing field kernel interpolates between
centres. The tail cannot cross land, ice, lava or a surface-height change, and
cannot carry a fall's fast approach into a lake as rapids. Changes to this derived
map use the existing field/chunk invalidation, including removal of an inlet.
It does not change routed flow or gameplay state, and distant lake interiors stay still.

One continuous current-speed blend (0.001–0.10 hex widths/s) controls river detail,
wind-wave suppression and shore wash. A visual bottom-drag approximation slows
surface advection and damps ripples across shallow columns (0.02–0.45 levels),
including depth-zero shelves. It uses the continuous optical depth, with no
separate depth-zero surface switch; it is not a discharge or hydraulic calculation.
A full current's banks take no
lake surf, surge or wind-drifted foam band. Descents and falls keep their own
agitation. Running water is too narrow for the wind to raise a sea on it. Above a light breeze
(`waterWindShare`) a level reach takes only the ripple band, the short steep chop
of a short fetch, read where its current has carried it (the same two restarting
phases as its detail maps), so the chop travels with the flow plus the wind; in a
gale its highest crests break into small flecks. In calm air a river shows only its
current's own ripples, so an opposing wind never makes it appear to run backwards.
A descent keeps its own current-driven surface: its mesh normal, exactly up on
level water, tilts from the lip, and the tilt both removes the wind's chop and
broadens the sun's glint, since water running down a slope is broken. A mirror-like
glint there would trace a thin static line along the descent's curve. Bed caustics
follow neither wind nor current.

Only the longest cascade displaces geometry; shorter ones exist in the normals.
Shading separates a broad normal (swell and some chop), which lights the waves so
they read from a tactical height, from the full normal used for reflection and
glitter. Crests glow turquoise with light scattered through them, strongest when
looking towards the sun. Air/water Fresnel uses a 0.02037 normal-incidence
reflectance and a fifth-power angular response.

The shared local lights (`lava-lighting.glsl`: lava, burning hexes, luminous fungi,
fireballs and weapon fire) reach water as the sun does. Their irradiance on a level
surface lights the water body, foam, falls and spray. Pools and the glassy part of
falling sheets also mirror them, with the water's f0 and the same antialiased roughness
as the sun's glint, each source through its own size-widened lobe; a beam or flamer
stream mirrors along its whole length. A pool or fall pixel walks the light list once
(`waterLocalLighting`, which calls `lavaLighting`): the walk gives the level irradiance
and the highlight on the wave facets, and on a fall also the highlight on its sheet.
`waterLighting(false)` therefore leaves the local lights out of the sky and sun
irradiance. Spray and board-edge sections take only the irradiance, through
`waterLighting()`; spray gets no forward-scattering glow from them. The submerged bed
receives them through `shadeSurface`.

Orthographic views use a soft ceiling on direct sun glare: their parallel camera
rays can put every level water surface at the mirror angle simultaneously.
`WATER_ORTHOGRAPHIC_GLARE` in `water-lighting.glsl` limits this contribution to
45% of the sunlight on white level ground, easing in above half that limit.
Weak glints stay unchanged and highlight colour is preserved. This is a readability
choice at normal exposure, not a physical reflectance limit. It applies to pools
and waterfall sheets with effects on or off; perspective reflections, sky/cloud
reflections, local-light reflections, foam and the shared scene exposure remain
unchanged.

The FFT targets belong to the renderer, rather than individual hexes. Rapids keep
their existing current-driven patches. The **Water effects** control under Tuning →
Terrain (on by default) disables water effects: the simulation stops, waves no
longer displace the surface, and currents, foam, ripples, glints, wakes and bed
caustics no longer draw. If setup fails, water keeps its static ripple fallback. Game
elevation, picking and unit support remain canonical.

Water first establishes its nearest boundary, displaced surface or board-edge
section, in a depth-only pass into a target of its own (`GpuWaterDepth`), then
blends its colour over the already-rendered bed and units, discarding any fragment
behind that nearest boundary (`waterHidden` in `water-uniforms.glsl`). A section
therefore shows only where it is the first water a ray meets: the far side of a
zig-zag board edge faces the camera too, but is seen through the surface or the
near section. Both passes use the same displacement program (`invariant gl_Position`)
and cached mesh ranges, preventing rear waves from blending through foreground
crests at grazing angles. Fog stops at the nearer of the scene depth and that
boundary. The scene depth itself keeps the bed and units, so unit outlines,
tactical overlays and weather never see the moving waves. This OpenGL pass reflects
sky and cloud lighting only.

Unit contacts follow the animated model, not just the unit's hex center.
`GpuWaders` supplies waterline interaction for posed units. `VulkanSplashes`
observes falls and attached-suit releases to emit bounded spray and foam. Frozen
and molten terrain are excluded from ordinary water-entry effects.

## Detail and resource ownership

`BoardSurface.renderBed` can omit intermediate radial rings at lower terrain
detail when the new planes stay within the height-error bound. Shorelines,
shared mouths, material boundaries and the center anchor remain fixed.
Shallow exposed bars, descending streams, ice and molten terrain retain their
complete bed. Normals are computed from the canonical bed before material splits,
so changing render detail does not create lighting seams.

Each cached `VulkanWater.Section` keeps the field samples, pool meshes and
falling sheets for its terrain chunk. Each patch owns its spray seeds so
reusing a section also restores the spray at the foot of each slope.
`VulkanWater.pack` joins the fields into an atlas and resolves patch
coordinates against that layout. Pools draw before the falling sheets.
Water and lava have separate fields.

Level pools are resampled on a world-aligned triangular lattice, 3/6/12 metres
at full/medium/coarse LOD, retaining every boundary sample so neighbours share
their edges. Concave bays keep only triangles inside their outline and fall back
to the canonical faces if the triangulation does not follow it. Slopes keep
every outline point at its own height. They sample the canonical profile
on a 1.05 m lattice at full detail, keep the original rings at medium detail
and use a 6 m lattice at coarser levels. Distant convex pools remove redundant
collinear boundary samples after displacement has faded. An open hex then needs
four triangles. The fade honours configured
LOD thresholds and hysteresis. Shared indexed vertices reduce vertex traffic,
and water shading uses each pixel's projected scale.
