# Level-one foliage

[Docs index](README.md) · [Complete class responsibilities](gpu-code-map.md)

## What does what

| Owner | Responsibility |
| --- | --- |
| `BoardFeatures` | Interpret woods/jungle foliage height and choose the biome's low-vegetation family. |
| `BoardVegetation` | Supply placement inputs against the finished terrain. |
| `GpuAssets / GpuTreeInstances` | Load and instance shrub/cactus/reed assets using the shared foliage drawing path. |
| `TreeLod` | Select visual detail while preserving common placement across the asset's mesh levels. |

Level-one woods and jungle use nine purpose-built understory GLBs. `BoardFeatures`
chooses a family from the existing terrain and theme. `GpuTerrain` scales these
models uniformly to the foliage height, preserving their authored proportions.
They use the existing tree placement, asset cache, instancing and colour/depth/shadow
LOD selection. Taller woods continue to use the tree catalog.

The meshes and their textures are in the sibling `mm-data` repository:

- `data/models/board/vegetation/foliage-{family}.glb` and the numbered variants have
  three mesh levels followed by a `-lod3` quad. The game projects the last mesh and
  samples the live material at a distance.
- `data/models/board/textures/vegetation/` holds the original foliage and bark maps.
  The [board material guide](gpu-board-materials.md) describes leaf selection,
  opacity and mesh-specific cutoff thresholds.

Tundra's tussocks are tufts of blades in the grass engine ([grass](gpu-grass-rendering.md#tundra-sward)), not models.

## Families

| Family | Selection |
| --- | --- |
| Temperate | Grass and paved parks |
| Highland | Elevated grass or tundra |
| Rocky | Rock theme |
| Volcanic | Volcanic woods and jungle |
| Wetland | Swamp, mud, water or dirt |
| Desert | Desert theme |
| Jungle | Jungle terrain or tropical theme |
| Barren | Lunar theme |
| Snow | Snow terrain or theme |

See `mm-data/data/models/board/README.md` for current mesh budgets. The validator
`mm-data/tools/validate_board_assets.py` checks the installed models.

The [Mars coral kit](gpu-mars-corals.md) supplies Martian cover at every foliage
height, including on snow. Volcanic themes likewise retain cinder trees and their
low thickets on snow and pavement. For the other themes, snow takes precedence; jungle
or the tropical theme then selects jungle understory, followed by desert,
barren and wetland overrides. Existing light/heavy/ultra-heavy counts and deterministic
placement remain shared with the tree path. Foliage is only added for actual woods or
jungle terrain.

The three meshes share the same root and scale. Leaf cards use the same supplier
maps at all levels. Their thresholds account for the number of overlapping sprays.
Folded leaf geometry has explicit back faces.

## Desert topology

The prickly pear has eleven thick pads on branches extending in both horizontal
directions. Each pad has its own orientation. Child bases overlap their parent's rim;
Blender Boolean unions produce one welded, closed body, including the basal stem.
Lower-detail meshes retain the basal stem's ground contact without moving the
crown. Position-equivalent UV/normal seams may have separate vertices, but the
welded surface must remain closed, with every pad in one connected body.
