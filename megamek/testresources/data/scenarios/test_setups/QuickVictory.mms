MMSVersion: 2
name: Quick Victory
singleplayer: true
description: >
  The last convoy is clear. Your Atlas only needs to stay on the field
  until the end of this round. Team 1 wins automatically, even if you
  hold position and skip firing. Move or fire to add action to the summary GIF.

map: AGoAC Maps/16x17 Grassland 2.board

factions:
  - name: Rear Guard
    team: 1
    victory:
      - trigger:
          type: roundend
    units:
      - fullname: Atlas AS7-D
        at: [ 12, 13 ]
        facing: 5

  - name: Pursuit
    team: 2
    bot:
      ai: PRINCESS
    units:
      - fullname: Locust LCT-1V
        at: [ 5, 5 ]
        facing: 2
