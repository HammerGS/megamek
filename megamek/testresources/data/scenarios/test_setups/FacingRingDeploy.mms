MMSVersion: 2
name: Facing Ring 2 - Deploy and Jump
description: >
  Play Blue. Place the Atlas at 1117 and the Phoenix Hawk at 0817.
  Try facing off the south edge, then face both north before deploying.
  Choose Walk for the Atlas and compare the turns at 1116 and 1114.
  Jump the Phoenix Hawk to 0812. Point at 1213, then hold Shift to
  preview facing that hex. Release Shift to cancel, then Shift+click
  1213 to lock the facing. The landing hex should still be 0812.
  Rotate the camera and try Tactical View before confirming.
map: GrassLands/16x17 Grasslands Open Terrain 2.board

options:
  off:
    - check_victory
    - double_blind
    - simultaneous_deployment

factions:
  - name: Blue
    team: 1
    deploy: S
    units:
      - fullname: Atlas AS7-D
      - fullname: Phoenix Hawk PXH-1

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
