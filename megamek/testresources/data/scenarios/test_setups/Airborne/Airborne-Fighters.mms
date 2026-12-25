MMSVersion: 2
name: Airborne 1 - Fighter flight path
description: >
  Play as Flight Test. In the 3D view, select the Cheetah at 1322 and follow the hollow
  ground markers north. Hover 1314, then click it. The connector should meet the raised
  flight line, with eight hexes still to move. Try turning there, or continue to 1306.
  Compare the second fighter at 2524 at a lower altitude. The markers show the flight
  path, not legal stopping points.
map: unofficial/Derv_Maps/35x35 Mars Surface.board
options:
  on:
    - aero_ground_move
  off:
    - check_victory
    - stratops_capital_fighter
factions:
  - name: Flight Test
    units:
      - fullname: Cheetah F-11
        at: [ 13, 22 ]
        facing: 0
        altitude: 5
        velocity: 1
      - fullname: Cheetah F-11
        at: [ 25, 24 ]
        facing: 0
        altitude: 3
        velocity: 1
  - name: Ground Patrol
    bot:
      ai: PRINCESS
    units:
      - fullname: Atlas AS7-D
        at: [ 30, 8 ]
        facing: 3
