# Modular buildings

[Docs index](README.md) · [Complete class responsibilities](gpu-code-map.md)

## What does what

| Owner | Responsibility |
| --- | --- |
| `TilesetScenery.customBuildingFile` | Resolve native building assets in the building catalog. |
| `GpuAssets.building` | Assemble native kits and own shared loaded assets. |
| `ConnectedKit` | Read and check a kit's pieces; place base, floors, roof and connection pieces for a hex's exits. |
| `GpuBuilding` | Upload a kit, choose stable base/floor/roof recipes, instance their placed pieces and expose picking geometry. |
| `GpuBuildingInterior` | Generate shared floor sheets and supports from the roof's occupied footprint. |
| `BoardIndustrial` | Lay out a heavy-industrial plant from the plant kit's pieces, to its hex's industrial level, with pipes to neighbouring plants. |
| `BoardWall` | Choose a wall family from its weight and assemble its layered components for drawing, picking and clearance. |
| `GpuIndirectInstances / GpuTerrain` | Draw module ranges instanced from shared pools; install chunks and retire unused recipes/interior buffers. |

A building hex draws its explicit look or, without one, the standard kit of its gameplay class and weight
(`TilesetScenery.genericBuilding`): `data/models/buildings/standard/<class>-<weight>.json`, for example
`standard/hangar-light.json`. The classes with a look of their own are the ordinary building (`building`), the hangar
and the gun emplacement. A fortress is a rule, not a look: its class stays in the board for the rules, and it draws its
weight's ordinary building (`TilesetScenery.ordinaryLook`); the former light fortress kit is the light building's
variant `battlements`, which an author chooses as any variant. The weights are civilian, light, medium, heavy, hard and castle-brian
(`TilesetScenery.buildingWeight`). The rules know the four in the middle: a building's `BUILDING` type is its weight as
they see it (a civilian building is light, a Castle Brian hardened), and only those two store their own in
`BLDG_WEIGHT`. A look's kit is `data/models/buildings/<look>/<look>.json`; the kit file's format is
described in `data/models/buildings/README.md`. A structure asset names its file (`TilesetScenery.customBuildingFile`):
`buildings/fuel_tanks/fuel_tank_light` is `data/models/buildings/fuel_tanks/fuel_tank_light.glb`. A fuel tank's kit follows
its weight (`TilesetScenery.genericFuelTank`), as a generic building's does; the Classic model tileset has no entry for it.

A kit's level of detail follows a hex's width on screen (`GpuTerrain.Prop#detail`, `TreeLod.prop`: the near level above
80 pixels, the next below), whatever its own bounds, so every hex of every kit building switches at one zoom. Every bays kit but the placeholders (the standard building, hangar and light fortress kits, and the civic,
Utopia, frontier, imperial and heritage looks) draws a closed outer hull there (`tools/buildings/far_levels.py`, the kit
README's "Far level"): each wall piece one face on its storey's outer face (sloped where the storey is battered), a roof
edge a profile of up to three faces round its section (an eave's or a mansard's slope) and a face towards the roof, a
turret or a spire a loft of octagonal frusta, a fitting a box or such a loft (or its near mesh where that is fewer
triangles), all on the kit's 512-pixel far atlas, which carries the tint mask (`GpuColorTexture.paintLevels` keeps its
painted share in the mip levels), a sharpened albedo and the faces' normals, and which `ModelTextures` samples with
anisotropic filtering; each lit window pane stands on its face as geometry in its own near material, so it lights as
it does near. Their JSON's `hull` leaves out the roof body past the near level (`BayKit`); every level seats its roof
at the same height (`GeneratedKit.seated`). A lone far hex of four storeys of the standard kits draws 515 to 873
triangles instead of 5,963 to 24,732; every kit's hexes are in `docs/gpu-board-performance.md`, "Building far levels".
The switch at 80 pixels is not invisible: relief, sun shadows and aliased edges of the near level become a flat face,
so it dissolves (same section).

Every kit may carry connection pieces (`data/models/buildings/README.md`). The hex's own exits pick them
(`ConnectedKit.reach`): a connected side runs the structure's whole height, lowered to the top of a neighbour of the
same structure terrain (building or fuel tank) that connects back where their vertical spans overlap. An exit edit
rebuilds the hexes within two of it. The fuel tanks connect by ground pipes, which stand in their base module only.

`GpuAssets.building` loads native building and fuel-tank kits. Retired tileset model selections and files under
`data/models/board/buildings/...` are not a fallback for missing kits. Classic ground also excludes their old structure
sprites. Industrial terrain uses its generated equipment layouts. Malformed kits are reported under their own asset name.

Generated `buildings/wall-<exits>` uses `data/models/buildings/walls/<family>/` in both
the game and editor. The wall's weight (`BLDG_WEIGHT`, `TilesetScenery.buildingWeight`, in `Cover.wallWeight`)
selects civilian, light, medium, heavy, hardened or Castle Brian; its CF plays no part, so damage cannot change the
family. A legacy `.board` wall has no weight: its conversion gives it the one its CF belongs to (1–10 civilian, 11–15
light, 16–40 medium, 41–90 heavy, 91–150 hardened, 151+ Castle Brian). An editor edit of the weight invalidates
geometry and selects a different cached layout. Explicit wall model overrides retain their authored appearance.

Each wall component has base/floor/roof modules and two internal LODs. The shared
module-role selection grounds one base and repeats 18-unit floors for the remaining
rules levels, then adds the roof above them. Picking and vegetation clearance use the
same assembled geometry and scale. Civilian connectors use the narrower junction footprint.

## Asset contract

One building kit per GLB, with identity root groups:

```
fuel_tank_light-lod0
  fuel_tank_light-lod0-base0
  fuel_tank_light-lod0-floor0
  fuel_tank_light-lod0-floor1
  fuel_tank_light-lod0-roof0
fuel_tank_light-lod1     (optional; same module roles)
  ...
```

Author buildings with `lod0` and, when useful, `lod1`. Consider `lod0` alone for a simple kit, especially below
200 triangles. The fortress ships with two levels. This is an authoring budget, not a loader rejection rule:
if a GLB also supplies `lod2`, the loader uses it. Other asset types retain their existing LOD rules.
Each child is a rigid mesh node; multiple material primitives in that mesh are fine. Variant numbers may be
sparse. At least one `base#`, one `floor#`, and one `roof#` are required; each role supports multiple variants,
including variant 0. Do not add helper mesh nodes.

Opaque materials may set glTF `doubleSided: true`. The shared rigid importer adds reverse-facing triangles with
reversed normals, preserving colours and UVs, so both sides use the existing lighting and shadow paths.
Only double-sided primitives gain reverse faces; their additional vertices count toward the rigid asset's 65,535
vertex limit. Single-sided materials remain unchanged. Explicit inner walls remain useful when the inside needs
different geometry or textures. Alpha-blended and alpha-masked rigid materials remain unsupported.

Author each base and floor exactly one model level (18 units) high in Blender's Z-up space. The GLB exporter converts to
standard glTF Y-up. For enterable buildings, LOD0 has hollow walls with inward-facing geometry; runtime generates the interior slabs and
struts. LOD1 floor walls are flat, with oppositely wound faces so both sides remain visible, without thickness or
edge caps. The inside retains the shared concrete texture. Outside, a padded 2048x256 atlas combines concrete,
windows, doors and slab bands on the same surface, avoiding nearly coplanar accent meshes and their z-fighting.
The three small rooftop vents are omitted from LOD1. The fortress uses 32 triangles per distant floor and 262
for the complete distant kit. The atlas adds a shared texture; lower triangle counts alone do not establish an FPS gain.
Author the modules as a readable stack: this kit's base0, floor0, floor1 and roof0 stand at Z=0,18,36,54.
Both LODs share the same XY origin and are superimposed; hide one LOD when inspecting the other in a viewer.

The loader preserves each module's authored XY coordinates, including node transforms and baked vertex offsets.
It removes only the module's minimum Z, over its core and connection pieces, so modules can be stacked vertically. Author all modules and
LODs relative to the same horizontal origin; do not offset them sideways for display. Asymmetric protrusions do
not recenter a piece or shift its alignment with the other modules. Group transforms remain identity, as required
by the rigid importer. Rendering, picking, interiors and obstacle clearance use the same authored placement.

For N levels, select one random `base#`, then N-1 random `floor#` modules (including `floor0`), then one random
`roof#`. A single variant is always used when it is the only choice for that role. A placement seed derived from
the hex and selected artwork makes choices stable across camera movement, LOD changes and reloads. Base and roof
selection are independent of height, and a height edit preserves existing lower-floor choices. Offsets are `index * 18`.
Scale the assembled stack only by the board's configured level size; the roof is an additional cap, not a reason
to compress the floors. A five-level building has one base, four floor modules and its roof; a one-level building
has only a base and roof.

## Interiors and picking

Only `FeatureKind.BUILDING` requests an interior. Industrial terrain is captured separately as
`FeatureKind.INDUSTRIAL`, using the authoritative `Terrains.INDUSTRIAL` height. Its base/floor/roof names are
assembly roles for machinery, not occupiable storeys. Industrial and fuel-tank assemblies allocate no interior
and do not require closed wall outlines. Wall footprints are computed lazily when a real building requests them.

The full roof projection preserves notches, courtyards and disconnected wings; its lowest underside alone may
be only a border around an inset panel. The generated interior is clipped against closed mid-storey wall
sections of the pieces placed on each storey, using the external wall boundary so wall thickness remains included.
Sections come from the simplest authored wall LOD (all LODs must share the same envelope), independently of
camera distance. This keeps detailed window recesses and facade seams out of the floor geometry.
Roof overhangs, sidewalks and horizontal decorative ledges do not enlarge those wall sections. The common
footprint is extruded through the stack height and passed to `GpuBuildingInterior`; differing floor outlines
therefore use their intersection rather than allowing full-height columns to extend outside any storey.
Supports require their center and all four corners to lie inside the footprint. The roof cap's furniture does
not increase occupied floor height. Only a building that stands open has an interior: it builds its floors with its
chunk and always draws them, one prop a hex, which shows all of them. That is a kit building where a hex, or a hex it
joins, has an exit with nothing connecting back, such as a collapsed neighbour (`ConnectedKit#open`); an authored
building where a hex of it beside the hex, or beside a hex of it the hex adjoins, has collapsed
(`GpuAuthoredBuilding#open`). A closed building has none, and a building without a kit (a generated multi-hex
building, or a kit that cannot load) never stands open. The interior's struts draw nowhere. A floor's
edge keeps 0.2 units off any outward wall face beside its slab (`GpuBuildingInterior#keepClear`), in kit and authored
buildings, so it never lies on a facade or a wall's cut end and flickers through it. Each kit caches its storey outlines by the placements of the
pieces that shape them; repeated storeys cost a lookup. They do not enter the exterior shadow pass, which retains the authored opaque shell.
No building fades around a unit inside, which shows by its outline; in the Tactical View a building a unit stands in
goes whole, so none of it covers a token.

Picking keeps one triangle set per LOD0 piece and moves the ray into each placed piece's frame. It does not retain
expanded triangles for every possible building combination. Picking is independent of the displayed LOD.

A unit on a generated kit's roof is drawn on the roof's own surface (`GpuTerrain#roofLift`, `GpuBuilding.Assembly#roof`
over the roof parts keyed `GeneratedMesh.ROOF_DECK`): a vault's sheeting, a raised deck. Parapets, fittings and aviation
lights are other parts and never raise it. The lift is looks only, at most half a level, and fades out within a quarter
level of the roof's game height. A unit on an authored building stands at the game's height, its volumes' top.

Industrial pointer selection passes through equipment to the underlying terrain in both camera presentations,
as it does for foliage. Physical effects still hit the equipment's authored triangles. Industrial shells never
receive occupant fading or hover cutouts, including when a real building coexists in the same hex. The renderer
does not create or modify movement/LOS rules: industrial height already supplies cover without granting floors.

### Heavy industrial plants

The four standard `misc/heavy_industrial_a` through `d` assets use `BoardIndustrial` instead of a whole-hex GLB stack.
The asset's letter chooses the family: a reactor house with a cooling tower, process vessels with a column, a smelter
with its stack, or a works bay with its stack. Each machine is stacked from the plant kit's pieces
(`models/buildings/industrial/plant-pieces.glb`): a base, a course a level and a top, at full size and never scaled. A
plant tops out at exactly its hex's industrial level, from where it stands. The tower, column or stack reaches that
height; set-back houses and vessels end lower. A plant on a building's hex stands on its roof, its height still the
hex's industrial level; where the roof is as high, nothing of it shows. A seeded placement turns and shifts the
composition on the hex's top and keeps 6 units around the hex centre clear for a unit. Where the top is small, it falls
back to fewer machines: the round machines, a group, or one machine. There are no rooms, stairs or full-width decks.

Adjacent plants on the same ground each route a half to their shared side's middle at the run height, so the halves
meet; a side that either half cannot route, or that is not level on both tops, is left out. A plant's machines stand
by its own hex alone, so a neighbour's removal or edit never moves them; it changes the sides next to it, which of
them keep their whole bundles (a side takes one pipe where either plant cannot lay all its sides whole) and their
halves' routing. A change or a removal reaches the plants' layouts no further than four hexes
(`BoardIndustrial.REACH`; a roof plant's side reads its neighbour's shade), which the terrain rebuilds round a change by a plant. A pair's seed chooses its bundle of one
to three pipes. Roof plants keep their pipes inside the
roof's outline; an interior roof plant lays only its halves, a hidden one none.

Machines and fittings draw as instances of three shared kit levels. The middle models use continuous walls with
matching rims at the joints. They keep the cooling tower and chimney mouths open, the reactor's coolant risers and
octagonal cap, and the works bay's three roof vents. Baked panels and bands carry the smaller details. At the far
level, repeated courses form one shaft prism. The two farthest plant levels share this kit on the GPU.

Each plant has its own pipework mesh. The four levels follow the hex width on screen with hysteresis. Below 80 px
the runs become strips, below 24 px the strips straighten, and below 16 px the pipes disappear. Near pipework has
an 8 MB board budget (`BoardIndustrial.NEAR_PIPEWORK_BYTES`), spent on the chunks nearest the focus first.
Outside the budget the machines keep their level and only the pipes switch to strips. Near pipework is fine from
300 px a hex (`BoardIndustrial.NEAR_FINE`) and coarse below. `BoardIndustrial.model` (the near level) is the
plant's solid for physical picking: a worker makes it at a plant's first pick, which meets the machines' boxes until
it lands. A plant's prop keeps its placement alone (`BoardIndustrial.placement`); the placement and the routing of its
sides and pipes (`BoardIndustrial.routed`) are made on the terrain's preparation workers and memoised by the scene's
tiles and the terrain settings' revision; a plant's runs are routed once a layout by whichever asks first (usually a
pipework worker) and kept (a scar or a decal on a plant whose runs are not kept yet routes them on the render thread).
The frames that first draw a commit's terrain wait for their chunks' pipework. Later a chunk keeps its list until
the replacement is ready, installed within 4 MB a frame (`GpuTerrain#install`). In a live shaded view the two lists
then dissolve over 0.25 s using complementary coverage in depth and colour. Further zooms take the latest requested
level after that pair finishes. Shadows use the destination geometry. Wireframe and settled captures switch directly.
The machines clear cosmetic
obstacles (rim rocks, scatter); where a biome's plants grow on its hex (crops, reeds) its pipe runs too. A roof plant
shares a side only where the side's middle stands on both roofs. The materials are the seven
`structures/industrial/plant-*` atlases (pipes, process, reactor, shafts, smelter, tower, works), baked from the
modelled pieces; their Material Maker projects are in mm-data's `tools/materials/structures/industrial/`.

## Cache and ownership

- A kit owns its shared module models and one triangle set per piece. Every key resolving to one kit file shares
  them. Textures use the existing `ModelTextures`/`GpuAssets` cache. Concrete trim and wall tints use vertex colors,
  sharing one embedded concrete image; the roof uses the second image, and LOD1 exteriors use the padded facade atlas.
- An assembly cache holds the selected modules and connection heights, its kit reference and shared interior
  reference. Its key also includes whether an interior was requested; the same kit can serve both terrain semantics
  safely. Placements are derived per LOD when an instance is made. There is no cached expanded Model per combination.
- Live scene instances are constructed during terrain preparation/load/edit. LOD transitions replace lightweight
  node/material instances while borrowing the same GPU buffers. A single-LOD kit never switches models.
- Floors and struts are shared by roof footprint and level count. Scene commits discard recipes and interior
  buffers no installed or cached chunk uses. Native resources have explicit GL-thread disposal.
- New buildings bypass the whole-building chunk mesh merger. `GpuIndirectInstances` draws building module
  ranges instanced: each range's geometry once in a pool of its vertex layout, shared by every placement and pass;
  a chunk's modules are one list of placements, written when its snapshot changes. The GPU stores ordinary
  instance transforms in addition to the small recipe; total rendering memory is not a few bytes.
- Unchanged frames upload no instance data; a visibility or LOD change writes the changed chunks' lists again. There is no per-frame building assembly or interior generation.

Adding or replacing a GLB in an already-open viewport requires the existing asset reload or reopening the view;
missing kits and loaded kits are cached for that renderer's lifetime. Editing a building's height uses the cache.
