MMSVersion: 2
name: Facing Ring 1 - Stand Up
description: >
  Play Blue. The prone Atlas at 0810 already faces the enemy at 0806.
  Stand up, preview the opposite side, then move the pointer away.
  The prone Wolverine at 0508 faces away from the enemy at 0503.
  Stand, face north for free, then walk to 0507. Try Careful or Undo
  before confirming. On a replay, click 0507 directly from prone.
map: GrassLands/16x17 Grasslands Open Terrain 2.board

options:
  on:
    - tacops_careful_stand
  off:
    - check_victory
    - double_blind

factions:
  - name: Blue
    team: 1
    deploy: S
    units:
      - fullname: Atlas AS7-D
        at: [8, 10]
        facing: 0
        status: [prone]
        crew:
          piloting: 4
      - fullname: Wolverine WVR-6R
        at: [5, 8]
        facing: 3
        status: [prone]
        crew:
          piloting: 2

  - name: Red
    team: 2
    deploy: N
    bot:
      ai: PRINCESS
    units:
      - fullname: Hunchback HBK-4G
        at: [8, 6]
        facing: 3
        status: [shutdown]
      - fullname: Griffin GRF-1N
        at: [5, 3]
        facing: 3
        status: [shutdown]
