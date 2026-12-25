MMSVersion: 2
name: Airborne 2 - VTOL movement preview
description: >
  Play as Flight Test. In the 3D view, select the Cobra at 0621. Hover 0817, then move
  the pointer to another hex before clicking. The markers should follow the preview
  around each bend, with one connector at the hovered hex. Click 0817 and move the
  pointer away. The connector should disappear. Rotate the view and try the higher
  Cobra at 2322 over the ridge.
map: unofficial/Derv_Maps/35x35 Mars Surface.board
options:
  off:
    - check_victory
factions:
  - name: Flight Test
    units:
      - fullname: Cobra Transport VTOL
        at: [ 6, 21 ]
        facing: 0
        elevation: 3
      - fullname: Cobra Transport VTOL
        at: [ 23, 22 ]
        facing: 0
        elevation: 5
  - name: Ground Patrol
    bot:
      ai: PRINCESS
    units:
      - fullname: Atlas AS7-D
        at: [ 30, 8 ]
        facing: 3
