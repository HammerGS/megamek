# Orchard trees

[Docs index](README.md) · [Complete class responsibilities](gpu-code-map.md)

## What does what

| Owner | Responsibility |
| --- | --- |
| `BoardFeatures` | Recognize orchard appearance, choose a species and place deterministic rows with road clearance. |
| `GpuAssets` | Resolve the authored orchard tree and snow variants. |
| `GpuTreeInstances / TreeLod` | Choose each tree's detail and list the stands that `GpuIndirectInstances` draws in colour, depth and shadow passes. |
| `mm-data tree assets` | Own the silhouettes, proportions, textures and authored mesh levels. |

`WOODS` with `FLUFF:12` selects the orchard models in the shared 3D board scene.
The marker takes precedence over ordinary biome trees and level-one shrubs;
jungle retains its own vegetation. Removing woods removes the trees even if the
cosmetic fluff remains. The hex's `FOLIAGE_ELEV` still determines their height.

Light orchards contain six trees in two planted rows that align across adjacent
hexes, heavy orchards nine, and ultra-heavy orchards sixteen. Coordinates
deterministically select and rotate the variants. Road clearance uses the same
trunk relocation as other woods.
Orchard fluff allows native ground materials; the Tactical View still shows the
orchard's tileset artwork.

The six forms are round, spreading, upright, vase, leaning and young. Each GLB
holds bark, folded leaf sprays and apple geometry at all three mesh levels.
The `mmSnow` material override and the canopy shader provide winter foliage.
The distant quad projects the last mesh, including its fruit, onto the current view.

All levels share a ground origin and a 30-unit authored height. The existing
`GpuTreeInstances` and `TreeLod` select the meshes at 80/48/24 framebuffer pixels
with 10% hysteresis, including the colour, depth and shadow passes, and below
24 px the impostor (`-lod3`, 2 triangles) described in
[gpu-board-performance.md](gpu-board-performance.md); below 4 px a tree draws
nothing and the ground takes its crown's colour.

The sibling `mm-data` repository holds the six models in
`data/models/board/vegetation/orchard-*.glb`. The shared materials are
`vegetation/bark`, `vegetation/orchard-cutout`, the procedural
`vegetation/apple-skin` and the winter override. See the
[board material guide](gpu-board-materials.md) for map handling.
