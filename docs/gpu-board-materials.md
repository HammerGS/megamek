# Board materials

The board reads Godot 4 resources. Most are `StandardMaterial3D`. Lava, crust and ice use a
`ShaderMaterial` with extra parameters. Material Maker's **Godot/Godot 4 Original Maps** target
writes a descriptor referencing supplier PNGs. Older handmade and procedural graphs keep their
own export settings. See `mm-data/tools/materials/originals.json` for channel provenance.

## Files

A material named `terrain/surfaces/grassland-ground` is
`mm-data/data/models/board/textures/terrain/surfaces/grassland-ground.tres` plus its maps beside it:

| File | Content |
| --- | --- |
| `<name>.tres` | The `StandardMaterial3D` resource: which maps it uses, and its factors. |
| `<name>_albedo.png` | sRGB colour and, for some cutouts, opacity. |
| `<name>_opacity.png` | Red channel of the supplier's separate opacity map. |
| `<name>_orm.png` | Original linear R ambient occlusion, G roughness, B metallic. |
| `<name>_ao.png`, `<name>_roughness.png`, `<name>_metallic.png` | Independent scalar maps. The descriptor selects the channel. |
| `<name>_normal.png` | Tangent-space normal, OpenGL convention (+Y up the image), as Godot and glTF store it. |
| `<name>_heightmap.png` | Grey height, white highest (Godot's `heightmap_texture`). |
| `<name>_emission.png` | Emission colour (sRGB). |
| `<name>_sss.png` | Subsurface scattering strength (R). |

A material uses only the maps its resource names. `GodotMaterial` reads the resource:
Material Maker's `format=2` text and the Godot 4 editor's `format=3` text (quoted ids,
`uid`, `res://` paths) both work. A `res://` path is relative to the textures folder, so open
`mm-data/data/models/board/textures` itself as the Godot project to edit them there; its
`project.godot`, `.godot/` and `.import` files are git-ignored. Map paths must stay inside the
textures folder. The game reads these `StandardMaterial3D` properties and ignores the rest:

| Property | Use |
| --- | --- |
| `albedo_texture`, `albedo_color` | Colour, times the tint. |
| `normal_enabled`, `normal_texture`, `normal_scale` | Normal; the scale mixes it with the flat normal, as Godot does (0 flat, above 1 steeper). |
| `ao_enabled`, `ao_texture`, `ao_texture_channel` | Ambient occlusion. |
| `roughness`, `roughness_texture`, `roughness_texture_channel` | Multiply the selected channel by the factor. |
| `metadata/mmDryness` | Blend the product toward 1 on dusty terrain. The same blend applies to the distant mean. |
| `metallic`, `metallic_texture`, `metallic_texture_channel` | Metallic: the factor times the channel. |
| `heightmap_enabled`, `heightmap_texture` (or `depth_texture`), `heightmap_flip_texture` | Height, white highest. |
| `heightmap_scale`, `heightmap_deep_parallax`, `heightmap_min_layers`, `heightmap_max_layers`, `heightmap_flip_tangent`, `heightmap_flip_binormal` | Parallax ([below](#parallax)); for magma the relief range too. |
| `emission_enabled`, `emission`, `emission_operator`, `emission_texture`, `emission_energy` (or `emission_energy_multiplier`) | Emission. |
| `subsurf_scatter_enabled`, `subsurf_scatter_texture`, `subsurf_scatter_strength` | Subsurface scattering. |
| `transparency` | ALPHA (1) or ALPHA_DEPTH_PRE_PASS (4): the colour map's alpha (times `albedo_color`'s) is the opacity. `MASK` cutouts, plants and fences alike, draw their solid texels with depth; their faded texels then blend over the scene in any order, layers stacking as in life (`GpuCutoutFade`, in every view that draws a cutout). How much a stack covers is exact; its colour is a depth-weighted average that favours the nearer layers, not strict back-to-front blending. Only the nearest glass is captured, so a faded texel between two panes has both panes in front of it. Glass blends whole, last among the scene's surfaces, without depth writes or sun shadows: generated geometry's (kit glass roofs, the multi-hex domes) by its `.tres`, a GLB's material when its `alphaMode` is `BLEND` (the authored building exporter writes it for a transparent `.tres` that is no cutout). |
| `blend_mode` | With `transparency`: MIX (0) fades the whole lit colour by the opacity; PREMULT_ALPHA (4) fades only the diffuse share, so a reflection stays whole (glass). |
| `metadata/mmOpacity` | Use the red channel of a separate mask for opacity, then apply the alpha factor. |
| `metadata/mmMeshCutoffs` | Three thresholds for near, middle and far plant meshes. Zero keeps the glTF cutoff. |
| `uv1_offset`, `uv1_scale`, `metadata/mmQuarterTurns` | Select a complete leaf or spray on the supplied sheet. The mesh keeps its original UVs. |
| `metadata/mmFittings`, `metadata/mmCutout` | Select a fitted surface and its numeric controls, or cut out an opening. See `model-fittings.glsl`, `VehicleCutout` and `GpuMaterialMaps`. |

## Finish: one meaning on every surface

Whatever draws a material (the sculpted terrain and its covers, turf and meadow blades, roads,
buildings, props and scenery, classic tiles, industrial plants, trees, shrubs and fungus), it
reads the same channels from the material's `.tres`, with Godot's meaning, so a new export is
all a change needs: grass that glows, metallic sand or shrubs that scatter light.

| Channel | Godot's rule, as the game reads it |
| --- | --- |
| Roughness | Multiply the factor by the map channel if present, then apply Dryness. |
| Metallic | `metallic` times the metallic map's channel; the factor alone without a map. The metal share reflects the albedo and diffuses none. |
| Subsurface scattering | Only where enabled: `subsurf_scatter_strength` times the scattering map's red. Thick bodies wrap the light past the terminator by that share; leaves, which are thin tissue, pass it through to their far side. |
| Emission | Only where enabled: (`emission` + map) × energy under the add operator (Godot's default), `emission` × map × energy under multiply. `emission` is an sRGB colour, black by default. A uniform map counts as a constant. |
| Ambient occlusion | The occlusion map's channel. |
| Normal | The normal map with its height rebuilt from X and Y, then `normalize(mix(N, map, normal_scale))`. |
| Height | Parallax ([below](#parallax)): Godot's whole algorithm on models and roads, one step on the sculpted terrain. |

Covers that bury a material keep none of its metal, scattering or glow: churned and charred
ground, scorch deposits, mud, marsh peat and tundra mats (which bring their own finish). A
material's own wear and wetness change its roughness only; the distance fade of its grain takes
roughness, metallic and scattering to the map's means (which costs no texture read) and keeps its
emission.

`material-finish.glsl` holds the shared record (`Finish`) and its blending;
`surface-shading.glsl` lights it (`metallicShare`, `Surface.scatter`, `Surface.emission`).
Two contracts carry it to the shaders:

- Array-drawn materials, the sculpted surfaces and the road materials, have their finish in the
  terrain's finish arrays (`finish-arrays.glsl`, `GpuAssets.finishArrays`): an RGBA8 layer of
  roughness, metallic and scattering for each material whose finish varies, an sRGB layer for each
  emission map, and per material its values or means, emission tint and constant glow. Sculpt
  materials sit at their sculpt layer's index, road materials from `ROAD_FINISH`. The layers follow
  the sculpt normal/AO layers in the sculpt data array, which the sculpt programs (`u_terrainData`)
  and road coats (`u_sculptData`) already sample, so the finish takes no texture unit of its own
  there; other programs bind the same array as `u_surfaceLayers`.
- A draw of one material, a model's or the board's own (`GpuModelMaterial`): roughness, metallic
  and scattering factors over a `METALLIC_ROUGHNESS` map, which carries the factors itself, the
  emission map as the emissive texture times its tint, plus the glow, and the heightmap parallax
  (the heightmap is the material's bump texture, so no attribute type is added). A GLB material whose base colour is a board material's `_albedo.png` *is*
  that board material: its `.tres` replaces the GLB's own metallic-roughness and adds every map
  the GLB leaves out (normal, occlusion, emission, height). `GpuAssets.finish` gives the board's
  own single-material draws (classic tiles) the same.

`mmEmission` says when a material glows: `always`, `night` (fades with daylight) or `off`. GLB material extras
override a shared `.tres`'s `metadata/mmEmission`; with neither it is always on. Off keeps the albedo, reflectivity,
textures and stored emission, so removing it restores them. A GLB's nonzero emissive factor replaces the shared
material's glow. A shared `.tres`'s `metadata/mmPaintMask = true` makes its albedo alpha a paint mask (extras
`mmPaintMask` for an image embedded in the GLB). A generated kit reads its pieces' materials from their albedo images,
whatever they are called. These controls survive authored hex slicing, LOD copies and generated modular kit assembly.

What keeps its own shading:

- Lava, crust and ice are `ShaderMaterial`s with shaders of their own ([above](#shadermaterials)).
- A GLB material with no board texture is the GLB's own glTF material: its roughness, metallic and
  emissive factors. On a plant it keeps its role's response (bark .90, snow .95, leaves passing
  .35 of their light).
- Distant plants sample the original material via the projected mesh UVs. Fungal glow breathes across a colony.
- Marsh sedge, whose artwork is composited at run time, takes its material's finish as the
  means of its maps: a uniform roughness, metallic, scattering and glow. Crop plants have no
  artwork; they shade as dry leaves (roughness .86).
- Meadow blades are their grass: they take the grass material's finish where they root, as
  turf takes its ground's.
- Ground-damage brushes (`terrain/damage`) and the scatter atlas's props read their colour only:
  scars and scatter set their own finish.
- Modular buildings' bark takes `vegetation/bark`'s colour; its plant role gives it bark's .90.
- Roads darken by 70% of their occlusion map, as before.

Plant GLB materials on a board albedo are their `.tres` like any other model, roughness map and
scattering included. Shrubs and snowy canopies, which used to take the bark and snow roles' fixed
.90 and .95 without scattering, now take their maps' (about .6–.85, scattering up to .43): a
deliberate change.

### Parallax

Godot's heightmap parallax: the view moves every map read of a material by up to
`heightmap_scale` / 100 of a repeat, by the material's depth below the heightmap's white, as if the
surface had that relief. `heightmap_flip_tangent` and `heightmap_flip_binormal` reverse it along U
and V, and `heightmap_flip_texture` inverts the map. A relief that would move less than half a
pixel moves nothing visible, so its reads are skipped: at board distances most ground costs
nothing, and only deep reliefs (rock and granite cliffs, scree, caps) still move. The GPU tuning
panel's **Normal maps** switch turns models' and roads' parallax off with the normal maps;
**Terrain Parallax**, a switch of its own, turns the sculpted terrain's off, so it can be compared
on its own.

- Models (`model-surface.glsl`) and roads (`terrain-road.frag`) draw one material through its own
  UVs and take Godot's whole algorithm: with `heightmap_deep_parallax` it marches from
  `heightmap_max_layers` at grazing views to `heightmap_min_layers` head-on and interpolates the
  crossing, otherwise it takes one step. Plants (`terrain-foliage.frag`), scenery drawn with the
  ground (geysers, rubble, fortifications: `terrain-normal.frag`) and road coats that paint a
  sculpted material take none.
- The sculpted terrain blends up to four materials in a pixel, each read in several projections,
  so it takes one step per material, whatever the deep settings say (`relievedProjection` in
  `terrain-materials.glsl`): each projection is the plane it is read in, a top the ground's and a
  side the wall's, and the height is the colour map's, read once more at the unmoved coordinates.
  Natural ground, banks and cliffs of every family, volcanic ground, pavement and its rubble, and
  the rock kit's walls take it; tundra mats, mud, scorch, field earth, tree pits and concrete
  slabs keep their maps in place. A move under half a pixel reads nothing. Its height read is one
  trilinear sample, without the colour's anisotropic filtering. On llvmpipe it adds about 1% to a
  grass board's frame at tactical zoom and 6% to a rock board's, 2–20% close up.

### ShaderMaterials

These resources point to the adjacent `<name>.gdshader`. A shader may read one original map
several ways. The image content stays in the provider's format.

| Material | Extra binding | Interpretation |
| --- | --- | --- |
| `terrain/lava/lava-flow` | `texture_coverage` and `texture_emission` both read the Lava005 emission map | `emission_power` and `emission_tint` set the radiance. `mask_power` sets the exposed melt. Both follow the flowing coordinates. |
| `terrain/lava/lava-crust` | `texture_emission` and `texture_glow` both read the original height map | Heat comes from deep cracks. A wider glow mask softens the transition onto each plate. |
| `terrain/ice/ice-sheet` | `texture_cracks` uses Ice002 displacement | `crack_depth` selects shallow cracks. The ice pigment supplies the scattering variation. |

Normal strength, height scale, colour, individual roughness and metallic factors are set in the graph.
The existing procedural ice floe data still controls joints, snow and shards. For the crust,
`GpuMaterialMaps` reads linear height and applies `max(0, 1 - height / limit) ^ power`. The two
parameter pairs are `heat_height` with `emission_power` and `glow_height` with `mask_power`.
A missing height limit leaves the corresponding input on the direct map path used by flowing lava.

The `.gdshader`s are previews for Godot only: each declares the parameters, with hints that
give each map's colour space, and draws a static surface close to the game's look. The game
reads the parameters and renders these materials with its own shaders (`terrain-magma.glsl`,
`magma-flow.glsl`, `magma-solid.glsl`, `terrain-ice.glsl`), which add the board's flow, banks,
floes and edges.

The Original Maps target writes only the material resource. A standard material beside
a `.gdshader` would lose the shader controls and is rejected.

## How the renderer packs them

`GpuMaterialMaps` prepares the channel layout for each GPU use in memory. The board's normal Y points
down the image, so it converts the OpenGL normal's green component. It also applies material factors,
coverage and custom responses. These buffers and transient texture caches are renderer data. The
game never writes these values back to a source file.

| Layout | Channels | Used by |
| --- | --- | --- |
| `COLOR` | Albedo RGBA | Everything else's colour |
| `COLOR_HEIGHT` | Albedo RGB, height | Sculpted terrain (`terrain/surfaces`) |
| `NORMAL` | Normal XYZ, opaque | Roads, magma, ice, models |
| `NORMAL_OCCLUSION` | Normal XYZ, occlusion | Sculpted terrain |
| `NORMAL_ROUGHNESS` | Normal XY, roughness, occlusion | Mud and scorch, whose shaders rebuild Z |
| `RELIEF` | Height, roughness, occlusion, `heightmap_scale` × 25.5 | Roads and magma |
| `ICE` | Height, roughness, cracks, cloudiness | Ice |
| `OCCLUSION` | Occlusion, roughness, transmission | Models' glTF occlusion map |
| `METALLIC_ROUGHNESS` | Scattering, roughness, metallic | A model's or single draw's finish map |
| `HEIGHT` | Height, white high | A model's parallax |
| `MOLTEN_HEAT` | Emission RGB, coverage | Molten lava |
| `CRUST_HEAT` | Heat, –, –, glow | Solid crust |
| `FLOES` | `<name>_floes.png` as it is: joints, snow field, shard cracks, shard value | Ice, which alone has this map; no `.tres` or preview shader names it |

`heightmap_scale` is Godot's parallax depth in texture coordinates times 100: 10 is the
full range, 0.1 of a repeat. Magma's relief takes it too. For sculpted terrain it is the
project's *Relief*, a percentage of the repeat: at 2.5, a 2 m repeat lifts its white 5 cm above
its black.

Models reference the board albedo and any applicable glTF normal, occlusion or metallic-roughness
maps. `RigidGlb` resolves the matching `.tres` for the remaining properties. A single-channel AO map
can supply glTF occlusion. A roughness-only map cannot serve as glTF metallic-roughness.

### Sculpted terrain finish

Sculpted terrain takes each material's whole finish from the finish arrays. A uniform
finish is sent as its values; one that varies is a layer, resampled to the largest map
there, as the colour arrays are. Roughness 1 is fully rough: the game estimates no
roughness of its own for any material.

Every role of a natural surface (cover, mantle, debris and rock, on tops and walls)
reads its material's finish with the same projection as its colour, and so do tundra
mats, turf and meadow blades (their ground's or their grass's), road coats, pavement,
tree pits and rock kits, at every distance. The surface layers' mips widen the roughness by the
normals' spread ([material detail at distance](gpu-terrain-materials.md#material-detail-at-distance)).
Mud and scorch also keep their roughness in their own normal maps, which their shaders read.

### Avoiding repeated ground details

`terrain-patches.glsl` uses a triangular grid in the material's world-space coordinates. Three projections
share the same repeat length, with stable translations and quarter turns. A projection vanishes at its
opposite edge and the other two agree across that edge. Spatial noise shifts the blend boundaries
while the maps keep their physical scale. The shader raises the weights to the twelfth power and
normalizes them to keep one patch dominant. Sample gradients turn with the UVs. Normal
slopes rotate back to the receiving surface. Colour, relief and finish sample the same positions.
Mud uses the same height for puddles and cover. Its wet finish mixes squared roughness and keeps
the full cavity shadow. Scorch spans the road coat, pavement and surrounding soil in one projection.
Magma applies the same method in its flowing coordinates. Road markings and fitted model UVs
remain directional.

## Loose and constrained materials

`textures/materials.json` sorts every material into one of two kinds:

- **Loose** materials repeat across the board in world space: terrain surfaces, roads,
  lava, ice and industrial plating. Each entry gives the width (`pixels`) of the texture
  it was catalogued at. Terrain surfaces and roads also give the metres one repeat spans at
  that width (`metres`); for the others, the renderer fixes the repeat.
- **Constrained** materials fit a footprint: facades, classic tiles, scars, scenery and
  plant cutouts. Their size never changes what they cover.

A loose material keeps its texel density. Exported wider than catalogued, it covers
proportionally more ground before it repeats: grass catalogued at 512 pixels and 12 m
covers 24 m at 1024 pixels. `GpuAssets.coverage` gives that factor (texture width ÷
`pixels`), and each world-space renderer multiplies its repeat by it, including the
enlarged secondary sample that breaks up terrain repetition. A loose material's maps
must be square. A terrain array holding a wider material takes its grid, and the
smaller materials are resampled up to it. To change a density instead, change
`metres` (or `pixels`) in the catalogue. *Reload assets* in the Tuning panel re-reads the
catalogue with the maps and rebuilds the board, so the new density shows at once.

| Value | What it is | What changing it does |
| --- | --- | --- |
| `pixels` | The texture width the entry describes; with `metres`, the texel density (`metres` ÷ `pixels` per texel). | No pattern size by itself: a texture exported wider covers proportionally more ground at the same density, narrower less. |
| `metres` | The ground one repeat covers at `pixels` wide (terrain surfaces and roads). | Stretches or shrinks the material on the ground: its features grow or shrink with its repeat. |

A texture covers `metres` × (its width ÷ `pixels`) before it repeats (`GpuAssets.sculptTile`,
and `GpuAssets.roadCoverage` in road repeats of 6 m, `BoardRelief.detailMetres(1)`). Roads are
1024 pixels over 12 m, so their stones and patches do not line up into a lattice along the road;
a road without `metres` would span one road repeat at its catalogued width. The road shader's own
patterns (wear, mud, loose clumps) are anchored to the ground in metres (`u_worldMetre`), whatever
ground a road texture covers. Road paint that lays a sculpted material takes that material's
catalogued metres too (`GpuAssets.sculptCoverage`), times the paint's own factor
(`GpuRoads.Patch.repeat`): a sandy or snowy verge meets the sand or snow beside it at the same
scale; markings take concrete at 1.5 times, a metal deposit's halo earth at 0.3 times. A terrain
surface's or road's Material Maker project measures its relief and crack shading per repeat, so the
catalogue alone sets its size (mm-data's `tools/materials/README.md`, which also says how to edit
these values safely).

The live list and scale values are in `mm-data/data/models/board/textures/materials.json`.
When replacing a loose surface, update `pixels` to the supplier's width and retain its `metres`.
A constrained map continues to fit its assigned geometry or footprint.

### Plant distance levels

`VulkanTreeProjection` projects the last mesh into 32 views at load time. It stores transient coverage,
vertex light, normal, signed depth and an index into the mesh's material and UV data. Colour comes from
the same original maps as the close branches. `impostor-frames.glsl` selects the views. The fragment
shader uses the same coverage and depth for shadows, selection and lighting. The two winter paths use
the selected GLB or its `mmSnow` overrides. `BoardTreeCoverage` projects the cutout area for planting.
Solid models can provide an authored footprint. Editing an image binding therefore requires no atlas
render. `VulkanCanopyCheck` measures a pine, palms, a winter birch, ferns, shrubs and a fungal cup
across eight bearings.

The cup, pod and mycelium shaders read the emission map separately from the daytime tint,
even when both use the same PNG. `VulkanTextures.modelSurface` supplies the emission colour and
energy to the mesh and distant view. The fourth component of the light record points to the
untinted image. The colony's `mmFittings` controls (26) give the lip, gill and pore strengths.
The midnight check verifies that the rim glows above the darker stem at every level.
See [fungal terrain](gpu-fungus.md) for the cliff and ground effects.

Spray cards with a 0.3 glTF cutoff use filtered coverage for overlapping leaves. The projection tests
the fourth mip for those cards while retaining full-resolution UV addresses. Fine needles and palm fronds
have their own filters. Mesh cutoffs change the packed draw threshold for the current level only.
The quad keeps its own glTF threshold. Snow uses leaf brightness and the upward normal for the same
frost response at both distances.

`VulkanMineralGroundCheck` compares local contrast along both axes at 6, 12 and 24 metres on grassland,
sunken dirt, volcanic and Martian terrain. It also checks mud and scorch at 64 metres. Earthwork
colour uses the same tinted albedo as the board before computing the ratio to ordinary dirt.

## Authoring and export

Use the customized Material Maker's native MCP to edit the graph under
`mm-data/tools/materials/<folder>/<name>/<name>.ptex`. Its Original Maps target has no image outputs.
From the data root, `python tools/materials/export.py relative/path.ptex` chooses the graph's target and
checks the output. Use **Reload assets** in the Tuning panel to pick up changes. See
`mm-data/tools/materials/README.md` and `mm-data/tools/materials/AUDIT.md` for checks and sources.

`GpuBoardMaterialsTest` checks that every shipped material reads, that its maps exist,
and that it is catalogued exactly once, with square maps if it is loose. A `ShaderMaterial`
must assign every map its shader declares, set only parameters it declares, and be exactly
the materials with a `<name>.gdshader`.
