# MegaMek Data (C) 2026 by The MegaMek Team is licensed under CC BY-NC-SA 4.0.
# To view a copy of this license, visit https://creativecommons.org/licenses/by-nc-sa/4.0/
#
# NOTICE: The MegaMek organization is a non-profit group of volunteers
# creating free software for the BattleTech community.
#
# MechWarrior, BattleMech, `Mech and AeroTech are registered trademarks
# of The Topps Company, Inc. All Rights Reserved.
#
# Catalyst Game Labs and the Catalyst Game Labs logo are trademarks of
# InMediaRes Productions, LLC.
#
# MechWarrior Copyright Microsoft Corporation. MegaMek Data was created under
# Microsoft's "Game Content Usage Rules"

MMSVersion: 2
name: Bot Pause
planet: None
description: >
  Test setup for pausing a game only bots play. You command no units; an allied Princess lance
  fights an enemy Princess lance. Pause the game, give the allied lance orders and continue.

map:
  cols: 2
  boards:
    - file: Map Set 2/16x17 Scattered Woods.board
    - file: Map Set 2/16x17 BattleTech.board
    - file: Map Set 2/16x17 Desert Hills.board
    - file: Map Set 2/16x17 Scattered Woods.board

options:
  off:
    - check_victory

factions:
  - name: Commander
    team: 1

  - name: Allied Lance
    team: 1
    bot:
      ai: PRINCESS
    units:
      - fullname: Archer ARC-2R
        at: [ 13, 30 ]
        facing: 0
      - fullname: Marauder MAD-3R
        at: [ 15, 30 ]
        facing: 0
      - fullname: Wolverine WVR-6R
        at: [ 17, 30 ]
        facing: 0
      - fullname: Hunchback HBK-4G
        at: [ 19, 30 ]
        facing: 0

  - name: Enemy Lance
    team: 2
    bot:
      ai: PRINCESS
    units:
      - fullname: Atlas AS7-D
        at: [ 8, 4 ]
        facing: 3
      - fullname: Warhammer WHM-6R
        at: [ 14, 3 ]
        facing: 3
      - fullname: Griffin GRF-1N
        at: [ 21, 3 ]
        facing: 3
      - fullname: Locust LCT-1M
        at: [ 26, 4 ]
        facing: 3
