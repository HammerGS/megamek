# Grass and shared vegetation wind

`GroundCoverPlan` selects the visible tiles of grass, tundra sward, tussocks,
wheat and maize. `VulkanCover` draws the blades using a top-down map of the
installed ground. The vertex shader places each plant as it draws, so there is
no per-blade state to save. Wetland reeds use the plants placed with each chunk
([fields and marsh](gpu-fields-marsh.md)). Trees belong to `GpuTreeInstances`.

## Where to change what

| Owner | Responsibility |
| --- | --- |
| `GpuGroundMap`, `map.vert`, `map.frag`, `ground-map.frag` | The ground under the view, drawn top-down: its height and how much of each kind grows on it. |
| `GroundCoverPlan` | The tiles each kind draws for the view, where on the board each kind can grow at all, projected density and blade templates. |
| `terrain-grass.glsl` | A blade's placement on the map (`groundCover`), blade shape, bending, a lip blade's hang, a tussock's tuft. |
| `terrain-crops.glsl` | The crops' colours and sizes, and a field's parcels (`fieldParcel`), shared by the ground and the plants. |
| `terrain-meadow.glsl`, `board-fields.glsl` | Age, density, clump placement, turf pigment, fine normal detail and contact shadows. |
| `terrain-hexes.glsl` | `meadowShift` adjusts both grass cover and planting where dry earth breaks through. |
| `terrain-tundra-sward.glsl` | Earth tundra's sward: its stands' colours for blades and ground. |
| `terrain-vegetation-wind.glsl` | World-space gust used by grass, crops and marsh plants. |
| `cover.frag` | Plant surface lighting, elevation and wetness. |
| `GpuBiomeSurface` | The board's hex table, whose blue channel also marks hexes that grow no cover. |
| `BoardPlants`, `BoardPlanting` | The reeds a chunk plants, and a game's record of what was planted. |
| `VulkanBoardRenderer`, `VulkanCover` | Wind phase, draw order, ground map updates and instanced draws. |

The **Grass blades** control under Tuning → Display hides the grass and the
tussocks; the crops' plants stand either way. The choice is saved across
sessions (`GUIPreferences.BOARD_GRASS`, on until chosen).

The **Grass height** slider under Tuning → Terrain (50-200%, not saved)
multiplies the height of every blade but a field's plants (`u_grassHeight`).

## The ground map

The ground pass draws one 1024 × 1024 map straight down over the visible area.
It stores plant coverage, height and the owning object ID. `VulkanCover.prepare`
uses the same installed meshes as the scene.

- The sculpted ground writes its height and four shares by what it is drawn
  as. Red, the meadow: the grass in its family or in a blended triangle's
  weights, with the turf's thresholds for mixtures and slopes, less the biome
  stencil's cover (`biomeCoverage`). Green, earth tundra's sward: the tundra's
  coverage on earth families, between the sward's openings
  (`swardOpenings`) and clear of the Snow theme's remnants.
  Blue, the ground a tussock can stand on: the same without the openings.
  Alpha, a field's crops: the field's coverage on level ground.
- A hex the board's hex table marks grows none: frozen land, and bit 2 of the
  table's blue channel (`GpuBiomeSurface`) where a building stands or stood and
  on scorched, airless, zero-gravity or new-formed ground. This is how a game's
  history holds without stored plants.
- What lies on the ground takes its alpha's share of every kind away: a road by
  its mask, paint by its image, water (raised 15 cm, which leaves the wet toe
  bare), and what stands in a chunk (authored buildings, placed objects, bridge
  decks, rails) where it is within a blade's height of the ground, so a raised
  deck or a wire leaves its ground alone. A kit building's pieces are not
  drawn: its hex grows none by the hex table.

Texels align to the world at 12.5 cm or a power-of-two multiple of that size.
`GpuGroundMap.Window.fit` reuses the map while it still covers the visible ground
at the required detail. It recentres the map when the view leaves it, zooming in
requires smaller texels or a new survey resets the window. Each blade reads
damage in the vertex stage, so adding a scorch does not require a redraw.

## Blades

`GroundCoverPlan` groups visible 8 m squares into runs by row and projected
density. `VulkanCover` draws a tile per instance, taking a prefix of the
candidate ribbons by rank. In perspective the nearest part of the run sets the
count, then the vertex shader thins the more distant plants. The plan skips
tiles that cannot grow the requested kind of plant.

A blade shows in the first frame at its size: there is no worker, no chunk
detail to wait for and no grow-in. A zoom draws a longer prefix of the same
candidates and a pan other tiles, so neither moves a blade.

| Kind | Candidates a tile | Grows where |
| --- | --- | --- |
| Grass (part 0) | 448 tall blades and up to 3,584 shorter meadow leaves | Red controls the meadow. Green controls the tundra sward, which uses only the first 448 candidates. |
| Tussock (part 10) | 2 tufts of 112 blades, a blade of each in turn | A tuft stands anywhere in its half of the tile, carried up to 5 m by a slow drift (`coverNoise`) that gathers tufts into loose clusters, where the map's blue is over one half. |
| Wheat (part 1) | 448 stalks | The map's alpha is .6 or more, in a wheat parcel, clear of its headland. |
| Maize (parts 2 to 8) | 50: two a cell of 1.6 m, the cells in an order of the tile's own | The two plants of its parcel's planted rows nearest the cell's centre, each if it lies in the cell. |

The ground map supplies the root height and rejects steep steps. Tall grass
appears between 120 and 500 pixels per hex. Each square metre gets a clump
whose inner shoots can carry seed heads. As a hex grows from 500 to 2,390 pixels,
shorter leaves fill the half-metre cells between clumps. The order varies by cell.
Only the fine template needs these leaves. Both templates of all four kinds
must fit together in the same unsigned 16-bit index range.

The fine template takes over at 280 pixels per hex. Its extra knots unfold
through 360 pixels. Tussocks appear from 100 pixels, with fewer, wider leaves
below 400 pixels. Wheat and maize thin out over 24 to 40 pixels per hex
(`GpuBiomeVegetation.cropDensity`, `terrain-crops.glsl`).

A meadow blade on a lip, where the ground a metre and a half on falls away by
more than the slope under it, leans out that way and hangs as far as the ground
falls: standing behind the lip, arching over it, hanging down a face. This
replaces the planted rim blades; there are no blades on a bank's earth face.

Earth tundra's sward lies over, combed one way, in stands of straw, russet and
green (`terrain-tundra-sward.glsl`); its tussocks are tufts of finer blades that
stand at their centre and lean out towards their rim.

## Lighting

The same world-space fields place straw-coloured stands and vary the density
of the lower leaves. These fields control pigment and growth. Shading their
gradient like a surface normal makes level ground look corrugated in low sun.
Only the short contact shadows follow the light across individual clumps.

At close range the turf resolves the finer flattened stems using the grass
photograph and its matching finish and normals. Upright blades follow the
ground slope with a small tilt per leaf. The meadow's elevation grade uses the
root height so a tall tip cannot change level. Subpixel leaves share their colour
with the underlying turf in proportion to their width to prevent sparkling.
Tussocks shade as mounds and
crops use their own faces. Blades receive shadows and cast none into the shadow map.

## Wind

`VulkanBoardRenderer` integrates a wrapped gust phase. Changing strength changes its
speed without jumping its position. Zero strength leaves the plants still.
Grass blends angular poses around its root; crop plants keep their leaves on
their swaying stalks; marsh plants form a deeper arch. A blast's wind flattens
blades away from ground zero as its front passes (`terrain-shocks.glsl`).

## Limits

- The map's height is the installed mesh's, without tessellation's
  displacement.
- Every vertex of a candidate places it again, and a candidate that grows
  nothing still runs that far: a kind costs the Iris Xe no more than stored
  roots only while most of its candidates stand.
- Sand's turf windows and mineral soil patches do not thin the meadow.
- The old thinning band towards open water is gone: blades stand wherever the
  ground draws turf.
- At 3840 x 2160 the farthest grass zoom uses 2 m texels; a capture pair there shows no difference from planted roots.
