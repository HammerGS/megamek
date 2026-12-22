# Tropical terrain

The `tropical` hex theme selects a distinct forest-floor material and tropical
vegetation in the shared 3D board scene. It does not add jungle rules: woods,
jungle density, foliage elevation, water, roads and movement remain game data.

`BoardFeatures` selects the existing palms and broadleaf trees for tall tropical
woods and jungle, plus low `foliage-jungle` plants between the canopy trees.
Level-one cover uses only the existing jungle understory model. Orchards retain
their orchard models, snow uses the existing snowy vegetation, and clear tropical
hexes do not gain tree cover. Placement, road clearance, grounding, wind, shadows
and tree LODs use the existing feature path in both camera views.

`BoardSurfaceBlend` preserves TROPICAL independently of GRASS, including
`ground_fluff:3` transitions. Each of the Racice River Delta map's 24 tropical
hexes has `ground_fluff:1:3`: half tropical forest floor and half desert ground.
Those proportions are retained by native material blending. SAND remains its
separate surface cover; snow, pavement and magma keep their existing precedence.
Tropical mixtures use the height-and-noise contacts to keep visible patches of
forest litter among the other material; a whole-material color fade would wash out
the dark moss against bright desert ground. Other authored gradients keep their
existing interpolation. Contacts between neighboring themes use the
shared wider, softened gradient. The tropical exception fades with its actual
material contribution, rather than switching on for an entire triangle palette.

Tropical terrain shares meadow soil-bank and granite-bedrock geometry. Its
forest-floor albedo/height and normal/AO maps are layers of the shared sculpt
texture array, alongside the dirt, soil mantle and bedrock maps it reuses. It has
no separate renderer, animation timeline or picking geometry.

## Assets in mm-data

The `terrain/surfaces/tropical-ground` and `terrain/surfaces/tropical-floor` projects in
`tools/materials` use [Mud Forest](https://polyhaven.com/a/mud_forest) and
[Forest Leaves 03](https://polyhaven.com/a/forest_leaves_03). Each spans 12 m at 1024 pixels.
Material Maker references the original maps in `data/models/board/textures` and exports
the Godot descriptor. The [board material guide](gpu-board-materials.md) describes how
the game samples them across hex boundaries.

## Verification

`BoardTropicalTest` captures the real Racice map and checks its tropical material,
authored desert mixture, vegetation, original terrain rules, density, foliage
height, road clearance and material precedence. Shore regression tests in
`GpuSurfaceBlendTest` exercise authored water mixtures at depths zero and one;
they also check banks zero, one, two and four levels above the water.
`BoardSurfaceBlendTest` checks water-bed continuity across all six hex directions.
Aligned pure desert, pure tropical and 50/50 material samples also check that the
mixed image retains visible patches of both sources.

```shell
.\gradlew.bat :megamek:test --tests '*BoardTropicalTest' --tests '*BoardFeaturesTest' --tests '*BoardGroundCaptureTest' --tests '*BoardSurfaceBlendTest' --tests '*BoardOrchardTest' --tests '*BoardScatterTest'
```
