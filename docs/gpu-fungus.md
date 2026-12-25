# Fungal terrain and spores

The `fungus` theme keeps its authored cup, rounded, cliff and scatter GLBs. The
woods colonies (`fungus/cup-*`, `fungus/spore-*`) have three mesh levels and a
projected distant view. The renderer samples the same pigment and emission at all four
levels. The mesh tool `tools/board-models/alien_lods.py` darkens their crevices and turns
them toward the concept art's orange-red cups (burnt-orange skin, warm brown
stalks darkening to the foot, dark red-brown bowls, crimson pods). Woods density and the reduced scatter/cliff placement rates remain in
`BoardFeatures`, `BoardScatter` and `BoardFungus`. Colonies are solid, so they do not
pass through each other: `BoardFeatures` pushes overlapping footprints apart within
the hex and away from the neighbouring hexes' colonies, and where tall, dense woods
leave no room the crowded colonies grow slimmer (down to 70% of their width; their
height, and the cover it reads, is kept). Mars corals share the rule. Visual effects do not change terrain rules,
cover, visibility or picking.

## Living surfaces

The [board materials](gpu-board-materials.md) share the world projection used on natural ground.
The source register in `mm-data/tools/materials/originals.json` records the maps for each role.

| Surface | Role | Span |
| --- | --- | ---: |
| `fungus-ground` | Open violet mineral crust | 22 m |
| `fungus-floor` | Moss on sunken ground | 24 m |
| `fungus-debris` | Scales along the rim | 12 m |
| `fungus-bank` | Fibrous mantle | 12 m |
| `fungus-cliff` | Broken violet rock | 12 m |

Colour, relief, normal and finish follow the same rotated patches and stay anchored as the
camera moves. The Material Maker projects under `tools/materials/terrain/surfaces/` reference
the game maps directly. Each project exports the descriptor alone.

The shared `levelGrade` helper lightens fungus uphill more strongly than other ground,
with a scalar linear-light gain and a small, bounded reduction in chroma; downhill it
darkens exactly as every other ground does. It does not mix in white,
so the elevation cue retains the underlying pigment and texture contrast.
Grading happens after the surface roles combine, so the cyan crust receives the same
elevation treatment as the underlying skin, slopes and cliffs. The curve follows
continuous world height and eases at extreme elevations rather than bleaching to
white. Captured contact weights blend the treatment at theme boundaries.

## Bioluminescence and mist

The ground shader uses the lichen map's height and colour to pick out cool, luminous tips.
Steep walls retain more of the dark rock and leave the hanging strands visible. Broad plateaus
and sunken ground keep their own coverage.

The `vegetation/fungus/fungus-atlas` project uses the original Ground084 colour map for
diffuse colour and warm emission. The lip, gill and pore controls follow the existing UV
islands. The stalk stays dark. The hanging `mycelium` has a separate cyan tint and no
tissue mask. The shader reads the untinted source for emission, applies the graph's light
colour and energy, then pulses with the terrain clock. Distant cups and pods read the same
light record and the UV of the projected surface. `VulkanCanopyCheck` measures cap and
stem brightness at midnight from four bearings at each level.

Light transmission follows the viewing angle, pigment and upward tilt of the
surface at every detail level. After decimation, `alien_lods.py` blends the linear vertex
colours where the stalk meets the outside of the cup. The weld is continuous
at each mesh LOD. The lip and gills retain their own colours.

All installed fungal models also contribute colored spill through the existing
`GpuLavaLighting` light list, filtered by the captured field of view. Each lit pixel
evaluates only the emitters whose reach covers its grid cell, so every colony and
scatter light counts. A cup lights the scene from inside its bowl and a spore
body from its centre. The shader wraps diffuse light inside the glowing volume,
then blends into directional lighting on nearby terrain and objects. This
avoids a horizontal band where a stem passes through the light's height.
These local lights cast no obstacle shadows. They install and retire with
their terrain chunks and are omitted from Tactical View.

`GpuFungus` derives a low violet cloud from the bounds of each occupied
hex's colony. Small overlapping puffs drift between the stems at different
heights. Each cup also emits pink wisps from its authored openings. The wisps
follow a curling column, widening, slowing and fading to violet above the rim.
Small glowing spores travel with the mist. Spore bodies, cliff and scatter
fungi retain their glow without emitting individual wisps.
Replacing the chunk replaces its emitters, so board edits and scene changes retire
the old clouds. Both native camera projections use those same emitters and clock.

The existing `GpuEffectBatch` draws the billboards back to front. In
`fungus-spores.frag` a negative phase selects low haze, a phase from zero
to one selects a spore, and higher phases encode the seed and age of a wisp.
Layers of moving noise break up the edges. The mist respects scene depth
without writing depth or casting shadows. Visibility and projected size
filter emitters. The 4096-quad batch reserves space for clouds and plumes
before spending the remainder on individual spores. The nearest colonies
take priority when the batch fills.
Tactical View keeps its original tileset artwork and does not draw these effects.
The shader is editable under **Terrain** in the existing shader editor.

## Cliff attachment

`BoardFungus` reads the mounting vertices from the same finest GLB meshes as the
renderer, using the authored local Y >= 0 attachment side. A cached `BoardKit`
snapshot owns these CPU points and refreshes with asset reload. For each candidate,
horizontal rays test all rear contacts against the finished wall triangles. The
whole upright cluster moves inward just enough to bury its roots in rock. A site
is retried when it spans a gap or would swallow more than 45% of the model's outward
reach. This supports all shelves of a tiered cluster rather than only its origin;
it does not add new cliff geometry or change the existing placement probabilities.

The hanging mycelium GLB embeds its strand roots in the shelf's curved underside.
Its three mesh levels share matching root positions.

## Verification

`BoardFungusTest` covers asset loading, theme selection, density and support of the
actual GLB's rear vertices on the finished cliffs.
`BoardUltraSublevelTest` guards the shared pit geometry and retained tactical tiles.
