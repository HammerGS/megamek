# MegaMek Suite design system: gap analysis history

The finished steps of [gap-analysis.md](gap-analysis.md)'s next steps, moved here as they stood so the gap analysis
lists only open work. Code comments and pull requests refer to this numbering (steps 1 to 7, G1 to G6, L0 to L18).
The open items below were copied to the gap analysis and are tracked there; this file isn't updated with them.

## Next steps, as they stood


- ~~Token v0~~: done, see [tokens.md](tokens.md).
- ~~Shared assets~~: static Roboto Medium and Roboto Condensed Medium for Swing are in `mm-data`.
- ~~FlatLaf theme~~: MegaMek Dark and MegaMek Light are built from the tokens and selectable; see
  [tokens.md](tokens.md#swing-themes). Making them the default and hiding the stock themes behind a classic option
  comes after the controls are settled.
- ~~Button spec~~: Primary, Secondary, Quiet, Danger, Toggle, Icon and Special in regular and compact sizes, with
  every state including focus, in Swing and libGDX; see [tokens.md](tokens.md#buttons).
- ~~Focus~~: one keyboard-only ring inside the edge for every Swing control, and on libGDX buttons; see
  [tokens.md](tokens.md#focus).
- ~~Inputs~~: text, password, search, number and text area at button heights, with hover, focus, status, read-only
  and disabled looks, plus the form field (label above, helper or status below), in Swing; libGDX has the in-game
  subset (no number spinner yet); see [tokens.md](tokens.md#inputs).
- ~~Choices~~: check box (with a mixed state), radio button and switch, with hover, focus and disabled looks, in
  Swing and libGDX; see [tokens.md](tokens.md#choices).
- ~~Tabs and segmented control~~: underlined tabs and a segmented control of separate segments with a cream
  selected one, in two sizes, in Swing and libGDX; see [tokens.md](tokens.md#tabs).
- ~~Select~~: an input-faced select in two sizes and an inline one with a dotted underline, sharing one popup list
  (neutral wash, a check on the current value), in Swing and libGDX; see [tokens.md](tokens.md#select).
- ~~Lists and trees~~: inset rounded rows at least 28 high, a neutral hover wash, and a stronger neutral wash plus a
  leading marker for the selection, with two-line rows and an empty state, in Swing; libGDX keeps hud-v3's `UiList` and
  `UiTree` until the developers accept the system; see [tokens.md](tokens.md#lists-and-trees).
- ~~Menus~~: menu bars, menus and context menus on the select's popup, with neutral hover rows, checks and
  radios, and muted shortcuts, in Swing; see [tokens.md](tokens.md#menus).
- ~~Tooltips~~: small cards on the popup surface that wrap at 280, with a key chip for shortcuts and a title over
  secondary detail for info cards, in Swing; see [tokens.md](tokens.md#tooltips).
- ~~Scrollbars~~: a thin pill thumb with no track or arrows of its own, sitting on the content it scrolls, with a
  rail and a brighter thumb under the pointer, in Swing; see [tokens.md](tokens.md#scrollbars).
- ~~Sliders~~: an accent fill up to a cream `surface.inverse` thumb (a round disc in app mode, hud-v3's flat thin bar in game mode) on a pill track, the same with ticks and labels, with an optional
  value readout, in Swing; see [tokens.md](tokens.md#sliders).
- ~~Tables~~: the list's rows across every column with faint zebra stripes, a hover wash over the cells, the
  selection wash and marker, and upper-case overline headers aligned like their column, in Swing; see
  [tokens.md](tokens.md#tables).
- ~~The rest of the gallery~~: progress bars (a thin accent pill with its text above it), section headers (titled
  panels, collapsible sections and separators share one upper-case header with a line) and split panes (a subtle line
  that turns accent under the pointer), in Swing; see [tokens.md](tokens.md#progress-bars),
  [Sections](tokens.md#sections) and [Split panes](tokens.md#split-panes). No view uses a toolbar, so there is none.
- ~~Motion~~: hover that comes in fast and lingers out, instant presses with fading releases, drawn checks, sliding
  switches, the Special button's closing ticks, fading popups and tooltips, opening sections and per-row hover washes,
  from one shared animator with a reduce-motion client setting, in Swing; see [tokens.md](tokens.md#motion).
- ~~Dialogs~~: a corner-ticked modal card over a scrim for messages, confirmations and short forms, and a themed window
  for tools, with centred equal-width buttons (main action first), Enter and Escape, Cancel-first destructive
  confirmations and restyled `JOptionPane` dialogs, in Swing; see [tokens.md](tokens.md#dialogs).
- ~~Status cards~~: the progress of a long task in the dialog's frame, beside the view or over a scrim, with Cancel in
  the header, a percentage on the bar and a failed state with Close and Retry, in Swing; see
  [tokens.md](tokens.md#status-cards).
- ~~Panels and frames~~: the dialog card's corner-ticked frame for anything that isn't a dialog, with an optional
  header, status ticks with their icon, selectable unit cards (hover, selection, focus ring, one at a time),
  plain frames for groups inside a panel and a border for existing panels, with paper-roll edges, in Swing; see
  [tokens.md](tokens.md#panels).
- ~~Chips and badges~~: status chips with their icon and an edge in the status color, filter chips (a check when on,
  one at a time in a group), tag chips removed by their ✕ or Delete, and count and dot badges in the accent or a status
  color on a button's corner, in Swing; see [tokens.md](tokens.md#chips-and-badges).
- ~~Toasts~~: short notices at the top centre of a view, a bar and an icon in the level's color (the Game Master in
  violet with a shield), the newest on top and at most five, paused by the pointer, closed by their ✕, with clicks
  passing through, in Swing; see [tokens.md](tokens.md#toasts).
- ~~All-caps~~ (discussion closed): a game and an app presentation mode, chosen per screen. Game mode upper-cases only
  the short framing labels, with signed-off caps tracking, and sets them and unit names in condensed type (see Type
  width); content stays sentence case in both modes. Both galleries switch between the modes and compare each hud-v3
  font with its token type as a game screen draws them, on a realistic sample for that kind of text. In Swing and
  libGDX; see [tokens.md](tokens.md#presentation-mode).
- ~~Drake's feedback~~: presentation mode (text case plus the slider thumb), violet kept only for the Game Master, standard and color-blind safe palettes as a user setting, paper-roll panel edges, rails
  kept for `panel-rails`, separate segments and the dial's mint hub, in Swing and libGDX.
- ~~Type width~~: game mode sets the framing labels and unit names in Roboto Condensed Medium (a second static face for
  Swing in `mm-data`), the rest regular width, in Swing and libGDX; see [tokens.md](tokens.md#type-width).
- ~~On state~~: cream for every "on" control (toggles, segments, chips, check boxes, radios, switches), neutral
  selection for items in collections, mint only for focus and accents, an outside focus ring on cream faces and a
  faint cream disabled-on look, in Swing and libGDX; see [tokens.md](tokens.md#color-roles).
- A Swing trial: move MegaMek's startup path (everything before the libGDX board opens) onto the themes and the new
  controls, so the developers can judge the system in real use. The startup path is also reorganized where the old
  layout gets in the way. Steps, one screen at a time:
  1. ~~Theme~~: MegaMek Dark is MegaMek's default; settings list the MegaMek themes, the stock ones behind **Show
     classic themes**. Players who picked a theme keep it.
  2. ~~Shared dialog footers~~: `AbstractButtonDialog`, `AbstractValidationButtonDialog` and the Host/Connect
     dialogs put their buttons in `TokenDialogs.footer`, Ok as the primary button first. Dialogs with their own
     footers (settings, game options, scenario chooser, unit and bot dialogs) move with their own steps.
  3. Main menu, in libGDX (a Swing version dropped frames on ordinary machines, and the 2D board that kept the
     startup path in Swing is going away): a full-window game screen over the battle art
     (`GpuStartWindow`, `GpuStartScreen`), opened by a skippable "Welcome, Commander" greeting
     (the same for new and returning players; the player is always Commander, never named) and reveal on app launch (an
     instant cut with reduce motion), with Settings, Help and Tools on screen and Up, Down, Tab and Enter moving
     through the menu. The developers chose the hex reveal: hexes pop open across the art from left to right. The menu
     sits in a column on the right, because the art's main mech stands on the left, with the tip card at the bottom
     left. The window opens maximized the first time and remembers its bounds; it is the one window of the whole run,
     and hosting or joining a game switches it to the lobby scene. If OpenGL cannot start, MegaMek shows an error and exits. The licensing
     notice waits for the reveal to end. The old splash medal is dropped. Its pages replace the menu in the menu's own
     column, with Back (Esc) to return, so the art stays in view. ~~G1, the window and menu~~, ~~G2, the Host
     page~~, ~~G3, the Connect page~~, ~~G4, Load game~~, ~~G5, the scenario browser~~ and ~~G6, the briefing~~ are
     done. **New game** opens the Host page: the player name, then a closed
     **Online options** section
     (password, port, the server browser and the local and public addresses), **Host game** and Back. The section
     opens by itself when the password or port was changed before or the port is wrong; errors show under the
     inputs, and Enter in a field hosts while Tab moves to the next control. The password has an eye button that shows
     it as typed, in both presentations, because a game password is a word shared with friends and there is no
     confirm field to catch a typo. The local address shows at once; the public one is only asked of
     checkip.amazonaws.com when the player clicks **Show**, so it stays off streams and screenshots and MegaMek makes no
     outside request unasked. **Connect to a game** opens the Connect page: a **Player | Bot** segmented control at
     the top, the name, the server address beside its port, a **Strategic BattleForce game** check box for the player
     only (there is no SBF bot), **Connect** (**Connect bot**, which opens the bot setup) and Back; errors show under
     the inputs as on Host. It has no password: joining a game never asks for one, since MegaMek's server password
     only guards game options and server commands, which ask for it when they need it. When `savegames` has a
     save, a **Continue** item tops the menu with the newest save's name and how long ago it was saved, and takes
     the accent from New game. **Load game** opens a list of the saves, newest first, with when each was saved, and
     **Browse files…** for others. Clicking a save (or Continue) loads it at once when the player's last name is the
     save's only human player; otherwise, and from each row's **Options…** and from Browse files, it opens the Host
     form titled Load game, with the save's name and date on top and a **Play as** select of the saved players and
     **Watch as observer**, which asks for an observer name. Sides the save marks as bots come back as default
     Princess bots under their saved names. A save that cannot be read, has no version or comes from another
     version says so in the page instead of a popup. **Scenario** opens the scenario browser: a search field (every
     word must match the name, group or planet) beside a group select (All scenarios or one folder) over a list of
     names, each with its group and planet, and **Open a file…**. Browse files and Open a file use the system's
     open-file dialog: on Windows LWJGL's Native File Dialog, on its own thread and natively owned by the start
     window so it stays in front, and on macOS and Linux AWT's `FileDialog` (step 5.5). If that fails, or with
     `-Dmegamek.nativeFileDialog=false`, they use Swing's chooser. Picking a scenario opens the **briefing**:
     the title, single player or multiplayer, a thumbnail of the map with its deployment zones (step 5.5), the
     description and the players, each with a camo swatch that opens the camo chooser. Scenarios skip the lobby, so
     this is the only place to change the camo. Each side starts in its own colour. In single player you are the
     first player and the others are bots; in multiplayer each
     player has a You | Human | Bot select, the first is You and the rest Bot, an observer name shows when nobody is
     You, and the server password and port show only while a side is Human. **Rules** and **Conditions** lines
     summarise the game options and planetary conditions, with **Change…** opening their Swing dialogs (or "Set by
     the scenario" when the scenario fixes them); Start no longer pops them up. **Start scenario** reads
     "Starting…" while it works and comes back if the start fails, rebuilding the game with the player's choices
     when the server already took it. The load and scenario pages are wider than the menu, so long names fit, and
     their list fills the room left in the column. Ctrl+click on Load game and Scenario still reaches quick load
     and the last scenario. Follow-ups: a **Load anyway** for saves from another version (to propose to the MegaMek
     team) and libGDX camo, options and conditions pickers with the lobby's dialogs (step 8). The map thumbnail and
     the system dialog on macOS and Linux are done (step 5.5). To review a page without clicking through it, set
     `MM_START_PAGE` (such as `host+online+reveal`, `connect+bot`, `load`, `resume`, `scenarios` or `briefing`, with
     `MM_START_SCENARIO` naming the scenario file) before `gradlew :megamek:run`;
     `MM_START_SHOT` saves a PNG from the screen's own frame buffer, `MM_START_SHOT_AT` sets when, and
     `MM_START_QUIT=true` quits afterwards (`StartScreenProbe`). `MM_START_PAGE=lobby` hosts a local game at once
     with the Host page's saved name ("Probe Player" when none is saved) on the first free port from the saved one,
     so the lobby scene shows; `MM_LOBBY_BOTS=n` adds n Princess bots on team 2, `MM_LOBBY_UNITS` loads `.mul`
     files for the player, `lobby+ready` readies the player alone before the shot and `lobby+start` presses Ready once
     the bots have joined. `MM_LOBBY_SIZE=WIDTHxHEIGHT` sizes the window (without saving the size), `lobby+narrow`
     makes it 1100 by 800 so the battlefield folds into its rail, and `lobby+rail` opens the folded battlefield. The
     same `MM_START_SHOT*`
     switches take the lobby's shot, which also logs the open windows (libGDX windows, GPU threads and showing
     Swing windows) to `logs\unified_log.log` (`GpuLobbyProbe`).
  4. ~~Host and Connect~~ as modal cards over the main menu in app mode: form fields with their labels above, the
     main action named for what it does (**Host game**, **Connect**) and errors under the inputs instead of popups.
     Host keeps the password, port and server browser in a closed **Online options** section, which opens when the
     password or port was changed before or one of them is wrong. Bot setup moves with the lobby's dialogs (step 8). The new main menu shows these forms as
     its own pages; the card stays for MekHQ.
  5. ~~The scenario flow~~: the scenario browser and the briefing in the start screen's column (G5 and G6 in step 3).
  5.5. ~~Start screen follow-ups, before the lobby~~. First done on `design-system-start-followups`, then ported onto
     the single-window start screen (the briefing in `StartBriefingPage`, the dialogs in `SystemFileDialog`):
     - ~~A map thumbnail on the briefing~~. Scenarios skip the lobby, so the briefing is the player's first look at
       the battlefield. The developers chose the minimap's look over a 3D render or a static image: it reads at
       thumbnail size and costs a few milliseconds. The map sits under the title line, above the description, in a
       framed panel (`token-panel-plain`) as wide as the column. The frame is 45% of the column's width tall, within
       140 to 240 px. It is sized by the column alone, never by the map, so the briefing shows the empty frame at
       once. `StartMapThumbnail` bakes the map off the GPU thread and it fades in (motion medium on the token
       easing; instant with reduce motion), so nothing moves under the pointer. In a short window the frame gives
       way first, down to 90 px, and then leaves the map out, so Start never runs into the bottom row. Each hex is
       filled in the minimap's terrain colour. Each side's deployment zone is tinted in its colour and outlined in a
       lighter shade; a zone that covers the whole board ("any") is left out. A muted caption under the frame gives
       the size ("16 × 34 hexes") and, when it applies, "random map" or "first of N maps". A random map is drawn as
       rolled. If the start fails, the game is rebuilt with a new roll, so the map is baked again. Sides now take
       MegaMek's player colours in order in single player too, as they already did in multiplayer. A side still in
       the default blue camo takes its colour's camo, so the zones, the swatches and the deployment rings in game
       agree. `StartMapFrame` only draws a texture, so a later 3D render can replace the bake without changing the
       layout.
     - ~~The system's file dialog on macOS and Linux~~. `SystemFileDialog` picks the dialog for every GPU file
       chooser, the start screen's and the lobby's (map setup, load and save lists, game options, loadouts), open and
       save alike:
       - Windows keeps LWJGL's Native File Dialog (`NativeFileChooser`).
       - macOS uses AWT's `FileDialog`, which is the system's NSOpenPanel or NSSavePanel. AWT owns the main thread
         there (GLFW runs on its own thread), so the window should keep drawing while the dialog is open.
       - Linux uses AWT's `FileDialog` under the X11 toolkit, which is the GTK chooser, unless
         `sun.awt.disableGtkFileDialogs` is set.
       - Anything else, a headless session, or a dialog that fails gets Swing's chooser. A failure turns that path
         off for the rest of the session.
       - `-Dmegamek.nativeFileDialog=false` forces Swing's chooser everywhere.

       While the dialog is open the window ignores input; the window listeners leave the AWT dialog unplaced and
       unowned, since it has no window of AWT's. macOS's save panel confirms a replace itself; on Linux the lobby
       still asks, as AWT may draw its own dialog in place of GTK's. Neither platform has been tried on a real
       machine yet. To test:
       - macOS (Intel and Apple Silicon): Browse files and Open a file open the system panel in the right folder,
         with only saves or scenarios selectable. Cancel works. The panel stays in front of the start window. The
         embers keep moving. A second open works, including after returning from a game. Check full screen and
         other Spaces. In the lobby, a save suggests its name and replacing a file asks once.
       - Linux, on GNOME under Wayland (XWayland) and X11, and on KDE: the GTK chooser opens, not the old
         Motif-style one, in the right folder with the filter. It stays in front. No GTK warnings appear in the log.
         A second open works.
       - Both: the switch brings back Swing's chooser.
  6. ~~The lobby in libGDX~~: a briefing room in game mode, as a scene of the one window, for MegaMek and MekHQ alike (see
     the Lobby decision). The Swing version on `design-system-start-followups` settled the layout: a top bar with the
     title, ready count, a BV chip per side and Ready; players by team on the left, with the chat docked under them;
     forces as unit cards or formations in the centre; the battlefield (map, rules, victory, auto-resolve) on the
     right, folding to a rail in a narrow window; and the unit selector as a Requisition view in the centre column.
     The libGDX lobby starts from that and rethinks it where libGDX allows more. It lands in pieces, in one pull
     request:
     - L0 The lobby model. The lobby's state and actions leave `ChatLounge` and its helpers for a model that knows
       neither Swing nor libGDX: players and teams, forces and formations, units, the map and options, readiness and
       its warnings, chat, and every change the lobby sends to the server (adding, removing, moving and configuring
       units, bots, teams, camo, deployment, C3 and transport). It has unit tests, so the view only reads it and
       calls it.
     - L1 ~~The lobby scene~~. When the game reaches the lounge phase, the window switches to the lobby scene
       (`GpuLobbyWindow` on the Swing thread, `GpuLobbyScreen` on the GPU thread, fed immutable `LobbySnapshot`s)
       instead of showing the lobby frame; when the game starts, it switches to the board, and a game that returns
       to the lounge shows the lobby again. The ClientGUI frame stays hidden. `GpuLobbyOverlay` and the dimmed start
       screen are gone. Leave (or the window's close box) exits as the Swing lobby did and the start screen comes
       back. A MekHQ game opens the window at the lobby with its forces already loaded, then the board, and closes
       after the game, as it does now. If the lobby scene cannot start, the native window closes and the Swing
       frame with `ChatLounge` shows instead, so there is still only one window (L9 replaced this with an error). For L1 the screen is minimal: the
       top bar (title, server line, ready count, Ready and Leave), the players by team and the chat. A probe opens
       it without clicking through (see step 3).
     - L2 ~~The shell~~. The lobby screen now has the briefing room's frame on the plain `surface.base`: the top bar
       (title, server and map line, ready count, a BV chip per side, Leave and Ready) over three columns, the players
       with the chat docked under them, the forces, and the battlefield. Below 1280 units wide the battlefield folds
       into a rail at the right edge that opens it in the centre as a view with Back (or Escape), in the forces'
       place; the Swing room opened it over the forces' right side instead. The columns hold placeholders until
       their steps come: each owner's units and BV in the forces, the map's size in the battlefield
       (`LobbyTopBar`, `LobbyColumns`, `LobbyLayout`, `LobbyCentre` and the column panels). The start screen's art
       is not behind it: dimmed enough to read over, almost nothing of it showed, so it only cost loading time.
     - L3 ~~Players and chat~~. The players column now lists each team under a header: an edge bar (the accent for
       your team, danger for the others), the team's name and its BV, tonnage and units, or "hidden" where blind
       drop hides them. Each player is a card with a color swatch, the name with YOU, BOT, GM or Observer chips (and
       Disconnected for a ghost), the start position (with a warning when it is invalid), the forces line, the ready
       state (a toggle on your own card) and a menu button. The menu, also on right-click, holds what ChatLounge's
       player menu offers: settings, camo, team and deployment submenus, game master, bot settings, remove bot, and
       replace a disconnected player with a bot. ChatLounge has no separate "kick bot" action, so neither does this
       menu. The deployment submenu shows no check, because the snapshot carries only the start position's name. Under
       each team "Add ally" or "Add opponent", and "Add on a new team" at the end, open `BotConfigDialog` and put the
       bot on that team once it joins. The actions run on the EDT through `LobbyPlayerController`, which checks
       permissions and calls ChatLounge's `LobbyCommands` (new `joinTeam` and `localBotClient`). Settings, camo and
       bot setup are still the Swing dialogs, owned by the native window. The chat dock colors each sender by side
       (`ChatLine`), shows server lines muted, keeps to the newest line, sends on Enter (so `/who` and the other
       commands work) and recalls sent lines with Up and Down (`ChatHistory`). Escape closes a menu first, then
       leaves the chat field. Not yet checked live: the Swing dialogs opening from the native window, the bot's team
       move after it joins, and the submenus as drawn (the probe opens only the root menu, `lobby+menu`).
     - L4 ~~Forces~~. The forces column has a Units / Formations switch, a compact toggle, ChatLounge's sort choices
       in a select, and Random army, Add unit and a ⋮ menu in its header. In Units view each owner (you first, then
       by team) has a header with an edge bar and the BV, tonnage and units, or "hidden" under blind drop. A unit card
       shows the lobby sprite in the player's camo, the name, number and BV, the tonnage, weight class, role and
       start, the pilot with gunnery/piloting, and up to three tags (C3, carried, transporting, offboard, hidden,
       damage and configuration warnings in the danger or warning tone) with a "+n" for the rest. Compact rows put
       all of that on one line. Formations view is MegaMek's force tree: a header per formation (fold, glyph, name,
       BV, tonnage, units, owner and ⋮), nested units and subformations, and the units outside any formation under
       their owner. Ctrl and shift click select several units. Dragging units onto a formation, or onto the strip
       between rows, moves or reorders them through ChatLounge's force commands; the target rises (`token-card-drop`)
       and the strip lights while the drag is over it. The unit and formation menus (⋮ and right-click) are
       ChatLounge's own `LobbyMekPopup`, read into `LobbyMenuEntry` trees on the EDT (`LobbySwingMenus`) and drawn as
       nested popovers, so their items, submenus, checks and permissions are ChatLounge's. `LobbyForcesController`
       runs the panel's commands on the EDT with ChatLounge's permission rules. `LobbySnapshot` gained `forces`
       (`LobbyForces`, `LobbyUnit`), built in ChatLounge's sort order with blind drop hiding enemy units as the
       Swing tables do. Add unit opens the unit selector, owned by the native window. Not yet checked live: drag and
       drop and multi-select (the probes do not drag), and the Swing dialogs from the menus. A formation change made
       by another client with no unit change fires no game event, so it shows at the next event, as in ChatLounge.
     - L5 ~~The battlefield~~. The battlefield column shows the map card, the map's size and sheets (or "Rolled at
       launch"), Edit map and a ⋮ menu, then Planetary conditions, Rules (the year and tech level, with up to three
       notable rules as chips and a "+n"), Victory, and a folded Auto-resolve section, each with Change. The map card
       is the minimap drawn once per board or zone change (`LobbyMapThumbnail`, from the reference's
       `StartMapThumbnail`): the server's board, or the one the map settings make of their fixed boards, as
       ChatLounge previews it. Your zone is in the accent edged in `text.primary`, your team's in the accent and the
       others in danger. It is baked on a worker after a short pause and uploaded as a texture. A live 3D view was
       left out: `GpuBattleView` is a whole scene with its own camera, input and asset loading, and has no
       offscreen path, so embedding it would cost far more than a summary card needs; the 3D preview is one click
       away in the ⋮ menu. The card and Edit map open ChatLounge's own map tab in a window owned by the native
       window (`ChatLounge.openMapSetup`), so board size, map choice, map settings, surprise boards, the
       non-tileable nag and who may change the map stay ChatLounge's. The ⋮ menu has random map settings, generate,
       load and save map setup, Preview in 3D and Board Editor. Change runs ChatLounge's buttons for the planetary
       conditions, game options and victory conditions, so their dialogs and permissions are its own. Auto-resolve
       shows when the client setting does and blind drop is not real; its switch, runs and parallelism write
       ChatLounge's controls, and Run presses its button, so the SBF and Alpha Strike conversion prompts are
       unchanged. `LobbyBattlefieldController` runs every action on the EDT and refuses what ChatLounge disables
       (conditions and map files in space, generate while a board is unset or a surprise).
       `LobbySnapshot` gained `battlefield` (`LobbyBattlefield`: the map, conditions, rules, notable rules, victory and auto-resolve lines). The 3D
       preview and the board editor take the window, so the lobby shows again when they close
       (`GpuLobbyWindow.reopenFor`). Probes: `lobby+zones` deploys the player west and the bots east, and
       `lobby+autoresolve` turns on the auto-resolve setting for the run and opens it. Not yet checked live: the
       Swing dialogs from the column, the map setup window, and the preview and editor round trip; MekHQ may flash
       its start screen between the preview and the lobby.
     - L6 ~~Ready~~. The top bar's middle shows "n / m ready", counting only the players the server waits for
       (no ghosts or observers, bots included), success-toned once all are; its tooltip names whom the table waits
       for. Then a Battle Value chip per side in the reference's order: your own team or yourself first (accent
       edge), then the other teams (danger), then the other loners (neutral). Only a real blind drop hides the
       others' BV ("BV ?"), as ChatLounge's team overview does, and the Game Master sees all. Above four sides they
       fold into "Teams: n", which opens a popover listing them. Before Leave and Ready come the warning chips with
       icons, as acting status chips (`UiKit.actingChip`): red for `ReadyCheck`'s blockers (deployment zones that
       overlap under exclusive double-blind deployment, forces without a commander when killing the commander
       wins) and amber for no units, units with problems or needing setup (from the force cards' tags), an
       unfinished map or odd-width boards. They cover the local player, their bots and their units only, as a blind
       drop may hide the others. Each tooltip names who or what; a click shows the first player's card, selects the
       first unit in the forces, or opens the map setup. Past three warnings the rest fold into "+n more", and a
       narrow window folds them all into "Warnings: n"; both open a list. Ready, a primary button, turns green
       with a check once you are ready (`UiTheme.DONE_BUTTON`), as the reference; a click stands down, never
       blocked. Ready while a red warning stands lights the red chips for 700 ms instead of ChatLounge's blocked
       dialog; otherwise it runs `ChatLounge.ready()`, with its GIF question and lobby save. The card and the bar
       show the new state at once and follow the server's echo (or give up after 3 s). The DONE key binding
       (Ctrl+Enter) presses Ready outside text fields, and the tooltips name it. "Unbalanced sides" was left out,
       as the reference has none. `LobbySnapshot` gained `readiness` (`LobbyReadiness`: the sides and the
       warnings), `readyTotal`, `waitingFor` and `withLocalReady`; ChatLounge no longer checks readiness when
       standing down. Probes: `lobby+ready` now readies the player alone a second before the shot, `lobby+start`
       presses Ready as before, `lobby+blocked` turns on the commander victory, `lobby+overlap` exclusive double
       blind deployment, and `lobby+blind` the real blind drop. Not yet checked live: the pulse, the popovers,
       the warning clicks and the key, which the probe does not press.
     - L7 ~~The unit selector~~. The forces column's Add unit opens the Requisition view in the centre
       (`LobbyCentre.REQUISITION`, Back and Escape, which first shuts the Filters drawer, then the dossier). Category
       tabs (All, Meks, Vehicles, Infantry, Battle Armor, ProtoMeks, Aerospace, Large craft) in a scroll strip, the
       search field, the weight chips (Light takes in ultra-light, Assault super-heavy; off for Large craft) and a
       Filters button with its count open the results: a count, a BV / PV toggle and a virtualised list
       (`UiVirtualList`) of rows with the unit's sprite, name, "100 t · Mek · Inner Sphere · 2954" and its BV or PV.
       The Filters drawer holds the dialog's main filters: type within the category, tech base, rules level (none above
       the game's), role, canon, published record sheet, era (from the eras file) and source book, with Clear. A
       picked unit opens the dossier beside the list, or over it in a narrow window: name, details, BV,
       the sprite, move, armor, structure, BV, PV, cost, the merged armament and the details (weight class, tech base,
       role, rules level, year, source). The adding strip (7.4 and 7.5) chooses the owner (you or the bots you may add
       for), skills (Default: the file's; Random, preselected as the dialog's average-skills preference does; Set:
       gunnery and piloting steppers, the shown BV then adjusted) and a quantity up to 12, then Add, which reads
       "Added ✓" a moment; below run the visit's units, BV and tonnage, each added unit with × to take it back out,
       and Sources: Load list… (MUL) and Random army…, the forces column's. The catalogue is the unit cache, filtered
       by the toolkit-free `RequisitionCatalog` exactly as `AbstractUnitSelectorDialog`: the game's year, tech
       level (era-based too), canon-only and invalid units, the search over name, model and the asset card without
       case or accents; `RequisitionSearch` runs it on its own thread, newest query only, the typing debounced by
       150 ms. Adding goes through `LobbyCommands.addUnits`, the dialog's own path (Clan pilots, the asset crew,
       names, `sendAddEntity` and the chat line). Timings on this machine: the first open waits for the unit cache,
       about 1.9 to 2 s (10,920 units); afterwards the full list filters in about 45 ms and "Atlas" in 2 to 3 ms.
       Not ported, being Swing-bound: the TRO readout, Alpha Strike card, factions and damage tabs (since L10), and the
       advanced search (since L11). Probes: `lobby+requisition`, with `+atlas`, `+filters` and `+pick`. Not yet checked live: adding,
       taking back, the owner switch, the keyboard, the dossier's slide and the Sources buttons. MekHQ, MegaMekLab
       and the main menu's unit browser keep `AbstractUnitSelectorDialog`.
     - L8 ~~Dialogs~~. Game options, player settings, bot setup, camo, unit customization, C3, map setup and the load
       and save choosers stay Swing, natively owned by the window so they stay in front of it, as the board's are.
       Those the lobby uses most move to libGDX one at a time afterwards. Every dialog the lobby opens goes through
       one path, `GpuSceneDialogs`: players (player settings, camo, bot setup, the bot-connect alert, the bot window),
       forces (random army, skills, random names, C3 network, load, save and print list with the MUL check, the
       unit menu's customize, C3, loadout, readout, BV and cost), battlefield (planetary conditions, game options,
       victory conditions, random map, map setup with its preview and size questions, load and save map setup,
       auto-resolve) and the prompts (`SwingLobbyPrompts`: errors, confirmations, the ready
       warning, force names, squadrons, battlefield support, unit editor, training, SBF and AS stats). Each is owned
       by the hidden client frame or a dialog of it; `GpuSceneDialogs` adopts each one as it shows (also the modal
       questions MekHQ asks with no parent, which Swing gives its shared hidden frame), centres it on the window's
       client bounds rather than the hidden frame, owns it natively (or keeps it on top where it can't), blocks the
       lobby's input while a modal one is open (the floating path did not before), and gives the window the focus
       back when the last one closes if a dialog had it. `ClientGUI.doAlertDialog` sizes its text from the window,
       not the hidden frame. `GpuSceneDialogsTest` covers the path, `LobbyDialogEntryPointsTest` that no lobby file
       opens a dialog any other way. Probe `lobby+dialog=name` opens one (`gameoptions`, `conditions`, `victory`,
       `randommap`, `mapsetup`, `loadmapsetup`, `camo`, `playersettings`, `botconfig`, `addbot`, `customize`, `c3`,
       `randomarmy`, `skills`, `names`, `loadlist`, `alert`) and photographs the window and its dialogs from the
       screen: all 17 checked on Windows, centred within a pixel, modal ones blocking, the focus back on closing.
       MekHQ needs nothing more: its lobby use is the client API and the parentless questions above. Not checked
       live: the prompts, the save choosers and auto-resolve (the same path, by the source
       test); native ownership and focus on macOS and Linux; dialogs opened from within dialogs, which stay where
       their owner puts them.
     - L9 ~~Removal and checks~~. `ChatLounge` and the Swing lobby's view code are deleted: its player and unit
       tables, force tree, renderers, popups (`LobbyMekPopup`, `PlayerTablePopup`), team overview, key dispatcher and
       `LobbySwingMenus`, 15 files and about 9,200 lines. What the new lobby still took from them moved. The unit and
       force menus are built from the model in `LobbyUnitMenu`, with `LobbyMekPopup`'s items, submenus, checks and
       permissions (a parity test compared the two before the deletion). The sort orders are in `LobbyUnitOrder`,
       and the clean-up of quirks, implants and ammunition when options change is in `LobbyUnitCleanup`. Map setup
       is `MapSetupDialog`, a standalone Swing dialog opened through `GpuSceneDialogs` with the old map tab's board
       size, map choice, surprise and random boards, generator, previews, load and save and the non-tileable nag.
       Ready (with its GIF question and lobby save), auto-resolve, the battlefield's commands and the menu bar's
       burst-fire and hot-load items are in `SwingLobbyServices`. The commands the unit menus run (customize, C3,
       camo, load, delete, names, skills) are in `SwingLobbyUnitActions`. Copying and pasting units as text (Ctrl+C,
       Ctrl+V in the old table) is gone. ClientGUI no longer builds a lounge panel. If the lobby scene cannot start,
       an error (`Lobby.failure`) shows and the start screen comes back, or MegaMek exits if the window itself
       failed. MekHQ and MegaMekLab use only `LobbyUtility`, `LobbyErrors` and `UIUtil.DOT_SPACER`, which stay, and
       both compile against this MegaMek.
       Checks:
       - A MUL (`MM_LOBBY_UNITS`) loads for the player and a bot.
       - `lobby+start` with a bot readies, answers the GIF question and the bot's readme and reaches the board.
       - `lobby+blind` hides the bot's units and BV.
       - The Game Master's menus and view are covered by `LobbyUnitMenuTest`, `LobbyForcesTest` and
         `LobbySnapshotTest`.
       - A client joining a running game opens the board, and the lobby comes back when the game returns to the
         lounge (`ClientGUIBoardLifecycleTest`).
       - MekHQ's `GameThread` and `AtBGameThread` use only the client API (options, map, conditions, `sendDone`), so
         preloaded games and auto-resolve need no lounge panel, and `CommanderGUI` never had one.
       Not checked live: a real MekHQ game, and a second client reconnecting over the network.
     - L10 ~~Requisition dossier tabs~~. The dossier keeps a slim header (name and details cut with an ellipsis,
       the full name in a tooltip, BV or PV, close; the strip's Add is the only add) over compact `UiTabs`: Overview, Readout, AS card,
       Factions and Damage. The tab picked stays from unit to unit; only the tab in view is built, and it is rebuilt
       only when the unit, its record or the tab's own data change. Once the pointer or keys stay on a unit for
       130 ms, its full record (`MekSummary` to `Entity`) loads on a thread of its own, the newest unit winning
       (`RequisitionLoader`); the stat strip keeps its height meanwhile. The data is built away from libGDX in
       `megamek.client.lobby`:
       - Overview (`RequisitionDossier`): the sprite beside the stat strip (move, heat, armour bar, weapons), then
         role, rules level, introduced, source and cost.
       - Readout (`RequisitionReadout`): the Summary is `EntityReadout`; the TRO is `TROView`'s HTML template
         flattened to the same heading, label and value rows. Both are kit text in a scroll pane. The token
         segmented switch between them is remembered as the client preference `RequisitionReadoutTro`.
       - AS card (`RequisitionAlphaStrike`): built from the summary's Alpha Strike values (type, size, TMM, move,
         damage S/M/L, OV, armour and structure, specials, PV), so it shows at once. It is a kit-built card: the
         Java2D `ASCard` leans on Swing's `UIUtil`, so it was not reused.
       - Factions (`RequisitionFactions`): the Force Generator's (`RATGenerator`) availability for the model, merged
         per era and read on a second thread. It is shown era by era (only the eras that field it), each with the
         factions that field the unit and their rarities as chips. Swing's grid was too wide for the dossier; the
         faction logos are not shown.
       - Damage (`RequisitionDamage`, from `DamageProfile`): maximum, expected and heat-sustained damage at gunnery
         4, or at the adding strip's set gunnery. It shows as a targeting display: a step chart (`UiStepChart`, a
         new kit piece) over S, M and L bands, a readout tile per band, and an arc diagram (`UiArcDiagram`) of the
         expected damage by firing arc round the unit's sprite, after Swing's radar.
       The narrow slide-over and the keyboard still work (LEFT and RIGHT move through the tabs). Checks:
       `RequisitionRowTest`, `RequisitionRecordTest` and `RequisitionFactionsTest`. The on-demand
       `LobbyDossierTabsSmokeTest` clicks the tabs and the switch, and checks that tabs are built lazily, the
       debounce, that the tab stays, that the newest load wins, and the keys. The probe's
       `lobby+requisition+pick+tab=<overview|readout|tro|summary|ascard|factions|damage>` clicks through the Stage,
       photographed at 2560x1400 and narrow. Not checked live: the Force Generator's first load on a slow disk
       (the tab shows a loading line until it is done), and very long TRO texts.
     - L11 ~~Requisition advanced search~~. The old unit selector's Advanced search (Total Warfare, Alpha Strike and
       Battlefield Support) is rebuilt in libGDX rather than opening the Swing dialog. The matching the Swing panels
       held moved out of them into toolkit-free filters, `ASSearchFilter` and `BFSSearchFilter`, which the panels now
       fill and use, so the dialog behaves as before for MekHQ and MegaMekLab; Total Warfare reuses
       `MekSearchFilter` (`allowingAll()` is new). `RequisitionAdvancedSearch` in `megamek.client.lobby` is the
       immutable criteria (field to value: range, level, flag, picks, movement, minimums, equipment expression), with
       its labels and tag texts; it builds the three filters, and `RequisitionCatalog`'s `Filters` carries it, so
       the results and their count honour it. In the Filters drawer, "Advanced search…" (with " · N" while
       criteria are at work) opens `LobbyAdvancedSearchView` in the results' place, under the toolbar and tags; Done,
       Back or Escape (after the drawer) shows the results again. It was picked over a drawer because the criteria
       need the full centre: the view has its title, the live count of matching units, Clear (the tab's criteria)
       and Done over compact `UiTabs` (Total Warfare, Alpha Strike, Battlefield Support), then the tab's titled
       blocks laid out in as many columns as fit (`control.lg` × 8 each, at most three: two at 2560x1400, one narrow),
       in a vertical scroll. With three columns a block can name its column, so Total Warfare balances as movement
       and construction, unit types and equipment, quirks and unit flags; fewer columns fill the shortest first.
       Filter chips wrap into a grid across the column. The controls are kit only: `UiRangeInput` for from–to numbers, selects, Any/Yes/No
       segmented flags, filter chips for short choices, `UiPickList` for long ones (quirks, specials, engines,
       cockpits), All/Any segmented where the filter supports both, steppers, and the equipment editor (a search over
       the weapons and equipment with their groups, ≥ or <, a count, Add, AND, OR, brackets, Undo and Clear; the
       expression only applies once it is complete). Covered: Total Warfare walk, run, jump, tonnage, year, BV,
       armour level, unit type, tech base and level, motive, armour, structure, engine, cockpit and gyro types,
       quirks and weapon quirks, the unit flags (omni, military, industrial, Clan engine, patchwork, support vehicle,
       mounted infantry, water only, Franken-Mek, official, invalid, failed equipment, the doomed environments) and
       the equipment expression; Alpha Strike unit type, role, size, TMM, move (mode and range), armour, structure,
       threshold, damage S/M/L/E, OV, PV and specials; Battlefield Support all of its panel's (type, move mode, MP,
       TMM, skill, damage, damage per hit and hits, long range, artillery, specials and the minimum counts). Each
       criterion shows as a removable tag beside the drawer's, counts in the Filters button, and goes with Reset
       and Clear filters; a new game gets a new lobby and so none, as the dialog. Same-named Inner Sphere and Clan
       equipment is told apart by its base and internal name. Left out, being costly or rare: tank turrets, lower
       arms and hands, transport bays, doors and carried units, source text, rules references, MUL ID, a separate
       quirk-exclude mode (a quirk chip switches to must-not-have instead), the equipment table's tech and unit-type
       filtering, and saved searches (since added, below). Kit: `UiRangeInput`, `UiPickList` and the select list's
       type-ahead. Checks: `RequisitionAdvancedSearchTest`, `AdvancedSearchParityTest` (the Swing panels and the lobby
       model agree on representative criteria), and the on-demand `LobbyAdvancedSearchSmokeTest` and
       `UiPickListSmokeTest`, which click the real actors. Probe `lobby+requisition+advanced` (`+as`, `+equip`) clicks
       Filters, Advanced search
       and the walk field through the Stage: 6,533 units, then 2,857 with walk ≥ 5, then 50 with Alpha Strike size 4
       or 481 with one PPC; photographed at 2560x1400 and 1100x800. Not checked live: every control on the Battlefield
       Support tab, the expression's brackets, and very long pick lists on a slow machine. The Swing dialog's own
       quirks stay: `MekSearchFilter`'s copy constructor copies only some fields, and its weapon-quirk exclusion
       reads the include list. Its saved Alpha Strike damage choices used to fail to load (`ASDamage` wrote a string
       that Jackson could not read back); `ASDamage.parse` is now its `@JsonCreator`.
       Follow-up, saved searches: the view's header has **Save / Load** (before Clear), a popover (subtitled as shared
       with the unit selector) with a "Save these criteria" section, a name field with Save, or Replace when the name
       is taken (either closes the popover, without a message), then "Your searches" with
       its count (recently used first, a bookmark and hint while empty), per-row
       rename and two-click delete, and **Open file…** under a divider for a search elsewhere; its content is `md`
       from the sides, as the header and the gap between the name and Save, and one Escape closes it, even from the
       name field. Loading one replaces every tab's criteria and shows the
       first tab that has some. The files are the Swing dialog's (`AdvSearchState` JSON in `mmconf/searches/`, with
       its recent list), so a search saved here opens in the unit selector of MegaMek, MegaMekLab and MekHQ, and
       back; `AdvancedSearchFiles` holds the file handling both use, and `SavedAdvancedSearches` in
       `megamek.client.lobby` converts between the dialog's state and `RequisitionAdvancedSearch`. A search with
       criteria the view has no controls for (those left out above) loads without them and shows a warning icon
       beside Save / Load whose tooltip says so (its room is kept, so nothing moves); replacing the file it came
       from keeps them. Checks: `SavedAdvancedSearchesTest` (with two searches
       saved by the Swing dialog) and `LobbyAdvancedSearchSmokeTest`'s saved-search walk.
     - L12 ~~Chat fold and kept filters~~. The chat docked under the players gets a header (Chat, a count badge and,
       folded, the latest line cut with an ellipsis) and a fold chevron at the end of the input row, as the
       reference's `ChatDock` (6.5): folded, only the header and the input stay and the players list takes the
       height; the input row never moves, so neither does the button. Lines that arrive while folded tint the title
       `accent.primary` and count on the badge until the chat opens; as in the reference, everything but the local
       player's own lines counts, server and MegaMek notices included. The fold state is the client preference
       `LobbyChatFolded`. `ChatFold` in `megamek.client.lobby` is the toolkit-free state (the first snapshot is
       taken as read; new lines are found by overlap, so the 200-line cap does not miscount). Requisition keeps its
       weights, tech bases and rules levels as the preference `RequisitionFilters` (reference 7.2, format
       `W:…;B:…;L:…`, `Filters.kept()` and `withKept()`): saved on each user change, restored when Requisition
       opens (levels the game does not offer and unknown names are dropped), cleared by Reset and Clear filters;
       type, canon, record sheet, roles, era, source and the advanced search reset each game. Kit: `UiCountBadge`
       (`UiKit.countBadge`). Checks: `ChatFoldTest`, `RequisitionCatalogTest` (round trip and bad input), and the
       on-demand `LobbyFoldAndFiltersSmokeTest`, which clicks the fold and a weight chip. Probe `lobby+chat+fold`
       clicks the fold through the Stage, then the player and both bots chat: 2 unread, the own line not counted;
       photographed at 2560x1400 and narrow. Not checked live: the kept filters across a real restart (unit tested
       only).
     - L13 ~~Lobby dialogs to libGDX~~, one at a time (step 6's `GpuSceneDialogs` list, most used first).
       - L13a ~~Camo picker and player settings~~. Kit: `UiDialog`, the token dialog surface every later port
         reuses: a `UiModal` layer on `surface.scrim` (no dismissal on the scrim: a form wants an answer) holding
         the `UiKit.dialog` card (title, close button, a vertical-only scrolling body, a footer of leading tools and
         centred primary/secondary buttons), sized `dialog.sm`/`md`/`lg` or the window less `xxxl` margins, faded in
         over `fast`; Enter presses the focused button or the primary, Space the focused button, Escape and the close
         button cancel, Tab and Shift+Tab cycle inside the card only, and the lobby takes no key or click behind it.
         `LobbyNativeDialogs` is the lobby's one entry point for these (the only `new UiDialog` in the lobby, which
         `LobbyDialogEntryPointsTest` enforces, along with no `CamoChooserDialog`/`PlayerSettingsDialog` left in
         `GpuLobbyWindow`). Camo (`LobbyCamoView`, models `CamoCatalog` and `CamoChoice`): the category tree with
         colour camos first, a search of three letters or more, Include subcategories, a virtualised `UiCardGrid` of
         thumbnails read on a daemon thread and uploaded as textures (at most 320 kept), the preview of up to two of
         the units (or the camo itself), rotation and scale sliders, the asset overlay's colour, direction and style
         for Battlefield Support Assets, Refresh directory, and Reset to the owner's camo for units with their own.
         Opened from the player card (swatch and menu), the unit menu's camo action (`LobbyCommands.camoPicker`, so
         `individualCamo` no longer goes through `LobbyPrompts.chooseCamo` while the lobby shows) and the probe. The
         player swatch now shows the camo picture. Player settings (`LobbyPlayerSettingsView`, model
         `PlayerSettingsForm`): every section of the Swing dialog in its order (camo and name; automatic ammunition
         configuration with faction, Autoconfig/Randomize/Restore, Truly random, No nukes, Save/Load loadout; Bot
         settings for bots; deployment area with the start grid, other players' marks and invalid positions, offset,
         width, walk-on and width-restricted notes, the custom NW/SE corners and Apply; initiative modifier;
         minefields when allowed; fortified hexes; ground objects; skill generation; email for humans), sent through
         the same `Player` setters and `Client.sendPlayerInfo` and `sendProxyUpdates`. Differences from Swing:
         numbers are checked (a non-number or a negative, or a corner off the board, marks the field and disables
         OK and Apply, where Swing read 0); ground objects are applied on OK rather than at once; the overlay colour
         is a palette (the starting colour, caution yellow and the player colours) instead of a colour chooser; Use
         Ruler is left out. Still Swing: the loadout file choosers and the start screen's
         briefing camo (`StartBriefingPage`). The Swing dialogs stay for their other users. Checks:
         `CamoCatalogTest`, `CamoChoiceTest`, `PlayerSettingsFormTest`, `LobbyCommandsTest` (a picker answering
         later), `LobbyPlayerControllerTest`, `LobbyDialogEntryPointsTest`, and the on-demand
         `LobbyNativeDialogsSmokeTest` (the scrim blocks the lobby, Enter, Escape and Tab; a camo click and OK; a
         start click, an empty number disabling OK, then OK sending). Probes `lobby+dialog=camo` and
         `lobby+dialog=playersettings` now open these and click through the Stage (a colour camo, then OK: the
         player's and the snapshot's camo change and the swatch shows it; start SE and offset 2, then OK: the game
         and the snapshot read "SE, 2, 3"), photographed at 2560x1400 and 1100x800.
       - L13b ~~Bot setup~~. `LobbyBotSetupView` (models `BotSetupForm` and `BotTargetPicker` in
         `megamek.client.lobby`) replaces the Swing `BotConfigDialog` in the lobby, for a new bot (Add ally, Add
         opponent, Add on a new team, a ghost's replacement) and an existing bot's Bot settings (its card menu and
         the player settings' button, over which it stacks). Every field of the Swing dialog: the name (new bots
         only: blank or taken marks the field and disables OK) and the AI (radios, locked with its tooltip for an
         existing bot, CASPAR only when its preference is on); the Behavior tab with the presets list (previous
         configuration, the stored presets, the other local bots), Save (enabled once a stored preset's fields
         differ), Delete preset and Save as new (a taken name marks the field), all written through
         `BehaviorSettingsFactory` on the Swing thread while the buttons wait; the sliders in two columns (bravery,
         self preservation, aggression, mutual support, piloting caution, facing awareness and precision, and with
         the experimental preference anti-crowding and favour higher TMM) on the kit's token slider; combat posture;
         Exclusive mutual support, I am a pirate, Ignore damage output (and Experimental); forced withdrawal and its
         edge, auto flee and its edge (each select disabled while its switch is off). The Strategic targets tab:
         the priority units picker (owners, forces and units folding, a search, force and unit ticks, a 1-5
         priority select, enemy convoy units always ticked at 1, other targets for picked units not listed, the
         count line) and the hex targets (typed as x, y counted from 1, or chosen from the board's buildings, fuel
         tanks and bridges; a hex without one shows in `status.warning`; each removable). Help opens the Swing
         Princess help. OK on a new bot connects it as the Swing lobby does and puts it on the chosen team; on an
         existing bot it sets the settings on the local bot client and says so in the chat, as Swing does; the
         answer is dropped if the bot left meanwhile. The connect failure alert is a libGDX message
         (`LobbyNativeDialogs.message`). `LobbyNativeDialogs` now keeps a stack: camo and player settings replace
         what shows, the bot setup and a message stack over it, and closing the top one gives the one below its
         focus back. Differences from Swing: Delete preset is a button rather than the list's right-click, with no
         confirmation as in Swing; the name is checked as typed; the add-unit-by-ID field is left out (the picker
         lists every unit of the game). The Swing `BotConfigDialog` stays for the start screen, the in-game bot
         settings and MekHQ; its building description now comes from `BotSetupForm.buildingInfo`. Checks:
         `BotSetupFormTest`, `BotTargetPickerTest`, `LobbyPlayerControllerTest` (settings dropped once the bot
         left), `LobbyDialogEntryPointsTest` (no `BotConfigDialog` or `doAlertDialog` in `GpuLobbyWindow`), and the
         on-demand `LobbyNativeDialogsSmokeTest` (a stored preset, a slider click, the pirate switch, a typed name,
         a force tick and a typed hex, a message stacked over the setup, then OK handing all of it back). Probes
         `lobby+dialog=botconfig` and `lobby+dialog=addbot` (with `+targets` for the targets tab) click through
         the Stage: COWARDLY, the pirate switch, bravery to 10, a unit and a hex, then OK; the log shows the
         existing bot with those settings and the chat line, or the new bot on a new team (3) with them,
         photographed at 2560x1400 and 900x700.
       - L13c ~~Planetary conditions and game options~~. `LobbyConditionsView` (model `PlanetaryConditionsForm`)
         replaces the Swing `PlanetaryConditionsDialog` in the lobby: the general section (temperature, gravity,
         light, atmospheric pressure, taint, EMI, terrain affected by weather), the weather section (weather, wind,
         wind direction, fog, blowing sand) and the dynamic wind section (shifting direction and strength, the
         strength's range), with the Swing dialog's dependent-field rules (a vacuum clears and locks the weather,
         wind, taint, fog and sand; trace or thin air the weather and fog; storms force their wind; blowing sand
         raises the wind to a moderate gale; the range only while the strength shifts and clamped to it) and its
         validation messages, shown live on the field and disabling OK; OK sends through
         `Client.sendPlanetaryConditions`. `LobbyGameOptionsView` (model `GameOptionsForm` over a new toolkit-free
         `GameOptionsCatalog`, which the Swing `GameOptionsPane`/`GameOptionsPresentation` now share) replaces the
         Swing `GameOptionsDialog`: a `dialog.lg + dialog.sm` card with the search (narrowing the group tree, a
         match count), the group tree (categories and pages, the landing page with the rules system's guidance),
         the unofficial and legacy switches (hiding asks first, as Swing does), the password, and on the right the
         chosen page: its sections and every option type (boolean check box, choice select, int, float and string
         fields) with its tooltip and its Important, Unofficial, Legacy and Changed chips, the rules system's
         description, and the Swing dialog's enabling rules between options; Defaults, Save and Load (the Swing
         file chooser; load into a copy that shows as changes), then OK, which sends the changed options through
         `Client.sendGameOptions` and saves them with `GameOptions.saveOptions` as Swing does; the BA grab bars option
         sets the units' grab bars as it changes, as in Swing. A server change of the options reloads the open dialog (the edits dropped,
         the search and password kept), as `ClientGUI.gameSettingsChange` does for Swing. Choices: one page shown
         at a time in a scroll pane rather than a `UiVirtualList` (which takes the focus from text fields); numbers
         are checked and a bad one disables OK and Save, where Swing sent it; the victory options are left to the
         Victory Conditions dialog, as in the Swing lobby; the important mark is a chip. Known gap: a bad number on
         a page not shown is not flagged in the tree. Both are routed through `LobbyNativeDialogs` from the
         battlefield column's Change buttons, the menus and the `lobby+dialog=conditions`/`gameoptions` probes;
         the Swing dialogs stay for the start screen, the game, MekHQ and MegaMekLab (whose API did not change;
         `GameOptionsDialog` only gains a static `selectGameOptionsFile`). Checks: `PlanetaryConditionsFormTest`,
         `GameOptionsFormTest`, `LobbyPackageToolkitFreeTest`, `LobbyDialogEntryPointsTest` (no
         `PlanetaryConditionsDialog`/`GameOptionsDialog` in `GpuLobbyWindow`), the Swing panel tests, and the
         on-demand `LobbyNativeDialogsSmokeTest` (the weather and a vacuum chosen with the pointer and keys, the
         weather locked, 500 degrees disabling OK, then OK sending; a search, a page click, the double blind check
         box marking Changed, hiding the unofficial rules asking, then OK sending only that option). Probes click
         through the Stage: light two down and weather one down, then OK, and the snapshot's battlefield reads
         "Full Moon Night · Light Rain"; a search for double blind, its page and check box, then OK, and the server
         echo shows the Double blind rules chip; photographed at 2560x1400 and 1100x800.
       - L13 is done for the lobby's own dialogs. Still Swing in the lobby, as follow-ups: unit customization
         (`CustomMekDialog`, including the multi-unit edit), C3 network setup, map setup (board selection, map
         size, random map settings, load and save map setup), the Victory Conditions dialog, the random army,
         random skills, random names and the load list dialogs, the Princess help, the unit read-out and other
         unit-action prompts through `SwingLobbyPrompts`, and every file chooser (game options, loadouts, unit
         lists, map setups).
      - Review fixes after L10–L13 (the user's review):
        - Players: "+ Add on a new team" reads "Add a new team" (the + icon stays).
        - Requisition strip: Qty sits right before Add at the strip's right end, on one row with For, Skills and the
          G and P steppers when it fits, which wrap in narrow windows. `UiStepper` takes a caption with equal `xs` gaps, groups `md` apart.
        - Filter chips (weights and the Filters drawer): the check's reserve is kept at both ends, so labels are
          centred; a group is as wide as its widest label (Assault fits), and the search field gives up width.
        - Forces unit cards: a wide card shows a second block (movement, armor and structure, heat sinks, weapons cut
          at three with "+n" and a tooltip) from `LobbyUnit.Sheet`; it drops when narrow; compact rows stay one line.
        - Requisition results: aligned columns (move, armor, role, rules level) between the name and the BV, under a
          header, dropping right to left as the list narrows (`RequisitionRow.Column`), virtualised as before.
        - Dossier Readout: every table shares column widths, the first wide enough for "Center Torso (rear)"; long
          fluff (Overview, Capabilities, Deployment, History) shows as an overline heading over full-width text; the
          blocks reveal in sequence with `UiReveal` on a unit's first show (`RequisitionReadout.blocks`).
        - AS card: MegaMek's own `ASCard` drawing, rendered off the GPU thread at the pixels the tab takes and
          redrawn when they change (`RequisitionCardImage`), with the kit card while it draws or if it fails.
        - Factions: the abbreviation is its own column (no tooltip), and an open era reads "3150–".
      - Review fixes, round 2:
        - Forms: every select, text, range input and pick list in a labelled form column fills the column
          (`UiKit.fillsFormColumn`, `UiKit.formRow`, `UiFormField`), so right edges line up: advanced search, player
          settings, bot setup (the posture takes the presets column's width, the retreat edges share theirs) and
          planetary conditions; the Filters drawer's role, era and source share its width equally. No maximum width
          was needed at 2560 wide.
        - Dossier header: "+ Add to force" is gone; the strip's Add (owner, skills, quantity) is the single add, and
          double click and Enter on a row still add.
        - Damage tab: a targeting display. Expected damage is an accent area, heat-sustained a bright line and the
          maximum a faint dashed ceiling, over S, M and L bands with the hexes below and a light grid; three readout
          tiles (short, medium, long: expected large, maximum and heat-sustained small) replace the range table, and
          an arc diagram round the sprite (six arcs, intensity by value, a segmented S/M/L switch) replaces the
          direction table. The blocks reveal with `UiReveal`, the chart sweeps in and the arcs fade in turn; reduce
          motion shows all at once.
        - Factions tab: the eras reveal one after another on the first show; eras without the unit are hidden;
          several rarities show as wrapping token chips within at most 45% of the row, never over the name; the
          code column is as wide as the widest code, with an `lg` gap.
        Checks: `UiArcDiagramTest`, `UiStepChartTest`, `UiFormRowTest`, `RequisitionRecordTest` (range bands) and
        `RequisitionFactionsTest` (hidden eras, ratings); the on-demand `LobbyDossierTabsSmokeTest` checks the tiles,
        the arcs and their band switch, the factions reveal and chips, and the strip's single Add. The probe takes
        `search=<text>` (underscores for spaces) to pick a given unit. Not seen on screen: an era hidden between two
        shown (the units photographed had none), and a capture of the factions reveal mid-way (its data arrives at a
        varying time).
     - ~~No lobby flash before a scenario~~ (reported by exeea after #34). Every client used to open the lobby scene
       as it initialised, before the server had sent a phase, and the board replaced it once the phase arrived; a
       scenario, which starts in `STARTING_SCENARIO` and never enters the lounge, showed the lobby for about 0.7 s
       between the briefing and the board (and its battlefield logged a null-board warning, as no map had arrived).
       Now `ClientGUI` opens no scene until the server's first phase: the window keeps what it shows (the
       briefing's "Starting…", or nothing yet for MekHQ), the lounge then opens the lobby and any other phase the
       board, and between the lounge and the first board phase the lobby stays as before. Checks:
       `ClientGUIBoardLifecycleTest` (a scenario goes straight to the board, and nothing opens before the first
       phase). Live: the start screen's `briefing+play` probe (it presses the briefing's Start once the scenario has
       loaded) on Final Exam goes from the start screen to the board's own loading card with no lobby frame between
       (window titles and frames captured from MegaMek's window only), with no null-board warning; `lobby+start`
       still goes from the start screen to the lobby and on to the board. The lobby probe now readies only once the
       bots' units have reached the game, as a unit arriving later un-readied the player and left the game waiting.
     - ~~The Game Master seat~~ (Hammer missed ChatLounge's GM buttons). The Game Master is a seat at the table,
       not a form: the top bar's first control, a special button with the violet shield (`status.gamemaster`), says
       what the seat is doing. Locked (the game options do not allow a Game Master), open ("Game Master"), a vote
       ("GM vote" with a ballot pip for each voter: a violet check for yes, a red cross for no, an empty ring for
       waiting), the player's own (lit, the shield in the lit face's ink), or someone else's ("GM · name"); it
       flashes when the seat changes hands, unless reduce motion is on. Clicking opens the seat card: what the role
       can do and Claim when open; the ballot, the threshold and Deny / Allow when the vote waits on the player (the
       card then opens by itself, once per vote) or Withdraw when it is the player's ask; Step down when it is the
       player's. The player card's GM chip is violet too (`UiKit.gameMasterChip`, the `gamemaster` chip frame), and
       the Swing vote and appointed dialogs no longer open while the lobby shows. The model is toolkit-free
       (`LobbyGameMaster`, read from the game and the client's running poll into `LobbySnapshot.gameMaster`); the
       window sends `/gm`, `/allowGM`, `/denyGM` and `/cancelGM` (`LobbyCommands`) and refreshes on the client's
       poll events. Checks: `LobbyGameMasterTest`, `LobbySnapshotTest` (a running vote), `LobbyCommandsTest`; the
       on-demand `LobbyGameMasterSeatSmokeTest` clicks claim, the card opening by itself with Allow and Deny,
       Withdraw, Step down, the locked and held faces, and the flash against reduce motion. Live, through the
       stage with the probe's `lobby+gm` (and a windowless second human with `+second`): claiming alone takes the
       seat at once; with the second human, the claim becomes a vote they pass; their own ask opens the card by
       itself, and Allow gives them the seat (held, with their GM chip) while Deny leaves it open; Step down frees
       it. The in-game Game Master controls stay as they are for now.
     - ~~L14 Settings check~~. What the Swing lobby read, and where it stands now:
       - Client Settings opens from the lobby: a gear in the top bar, before Leave, and the client settings key
         (Alt+C), as from the old lobby's menu. It opens over the lobby through `GpuSceneDialogs`, centred and modal,
         and the lobby takes no input until it closes.
       - The settings take effect at once, as the Swing lobby's listeners did. The auto resolve panel refreshes the
         lobby; the camo overlay redraws the unit sprites; the GUI scale rescales the stage.
       - Unit ids: L14 added a `#` toggle and a `LobbyShowUnitId` setting for them; the review polish below took
         both out, and the cards always show their ids.
       - Still read and kept: save the lobby on start, the GUI scale, the camo overlay, the auto resolve panel, the
         ruler colours, the custom unit dialog's size (L15) and the odd-sized board nag (L16). The lobby draws the
         warning and my, ally and enemy colours from the tokens now, but the game still reads those settings, so they
         stay. The Swing lobby's unit table columns had already gone with it.
       - Removed: the unit selector's column toggles (`MekSelectorInclude*` and `MekSelectorShowAdvanced`), which
         nothing read since the Requisition replaced the selector. MekHQ and MegaMekLab do not read them either.
       - Other settings no code reads, outside the lobby and left for the step 7 check: the game summary minimap,
         the entity owner label colour, the minimap colours, scroll sensitivity, the GPU report panel width, the board
         editor's load sizes, the bot commands size, and in the client settings the data and unit directories, the
         unit hit location log, the goal player count and the GUI name.
       - Token tooltips (`UiKit.tip(actor, true)`) now fit their text and wrap at the style's width, instead of
         always taking that whole width. A lobby that a Swing dialog blocks hides its tooltips.
       Checks: the on-demand `LobbyTogglesSmokeTest` clicks the top bar's gear. Live, through the stage: the probe's
       `+saveprefs` saves the settings on quit, as quitting MegaMek does; `lobby+dialog=settings` clicks the gear and gets Client
       Settings, centred and modal, with lobby input blocked until it closes.
     - ~~L15 Unit dialogs~~. Unit customization and the C3 network manager are native, as centre views that take
       the forces' place (with Back), laid out as game screens rather than forms:
       - The unit bay replaces `CustomMekDialog` in the libGDX lobby. Configure, Configure All, a double-click on a
         card and the probe all reach it through one hook, `LobbyCommands.setUnitConfigurator`, after the existing
         checks (owner, permission, `validateUpdate`); with no hook set, as in MekHQ and MegaMekLab, the Swing dialog
         runs as before, and Battlefield Support Assets keep their prompt. The header shows the unit's sprite, name,
         BV and tonnage with Prev/Next (the Swing dialog's order); several units show stacked sprites and "N units".
       - Tabs appear only when they apply, as in the Swing dialog: Pilot (portrait, name and callsign with their
         random buttons, gunnery and piloting as large steppers, the RPG and LAM skills, toughness, fatigue,
         aptitudes as chips, commander, backup, unit number swap, personal equipment), Abilities (a searchable grid
         of ability chips by category, with the specialist choices inline and the Swing dialog's implant,
         neural interface, prosthetic and wing rules), Equipment (ammo bins as cards with munition, shots,
         half and hot loading; weapon feeds; a bomb loadout with its point bar; mines, rapid-fire MGs, VRT, AP
         weapons, BA manipulators, infantry armor and SRMs, small support vehicle munitions; ECM, probe, C3 and comms
         modes; ejection, searchlight, cockpits, the damage interrupt circuit and the starting sensor), Deployment or
         State (the zone as a compass grid, custom zones, round, offset and width as steppers, the Any box, stances as
         chips, aero speed, altitude and fuel, height, starting mode, off board), Quirks (unit and weapon, positive
         and negative) and Partial Repairs. Several units share only the Deployment tab: the Swing dialog's equipment
         panel then edits the first unit only, so the bay leaves it out.
       - The logic is in `megamek.client.lobby`: `UnitConfigForm` reads the units on the EDT and applies them in the
         Swing dialog's order (crew, abilities, repairs, quirks, equipment, deployment, then the design check), and
         `UnitEquipmentForm`, `UnitAbilitiesForm` (with `OptionEntry`), `UnitQuirksForm` and `PartialRepairsForm`
         hold the tabs. A bad number shows inline and disables OK and Apply, instead of a message box.
       - Differences on purpose: the C3 choice of an unlinked slave opens on "Not connected" (the Swing dialog joins
         the first network on an untouched OK); two ECM suites in use show an inline keep-one choice rather than a
         dialog; implant changes reach the equipment only on OK, so Cancel drops them; the Partial Repairs tab is
         hidden when nothing can be repaired. The Swing dialog's dump box (never shown) and command-detonated mines
         (not implemented) stay out. The portrait picker is native too (`LobbyPortraitView`, through
         `LobbyNativeDialogs.portrait`).
       - The C3 network manager replaces `C3NetworkManagerDialog` in the lobby, from the unit and forces menus. Each
         network is drawn as an org chart (company master, lance masters, slaves, joined by connector lines; C3i, NC3
         and Nova as a linked row; open slots as ghost chips), the free units sit in a tray grouped as masters,
         slaves and C3i, and the template buttons, Plan Force, the staged plan cards with Build, Discard and
         Auto-assign, Form peer network, Disconnect and Reset all apply through `LobbyCommands` as before. Units move by
         dragging, or by clicking them and then a slot. `C3FormationPlanner` moved to `megamek.client.lobby`, and
         `C3NetworkBoard` is the toolkit-free model the view draws.
       Checks: `UnitConfigFormTest`, `UnitEquipmentFormTest` (munitions, bombs, an untouched OK keeps a weapon's feed
       and a slave's C3 link, the ECM choice), `UnitAbilitiesFormTest`, `C3NetworkBoardTest` and the moved
       `C3FormationPlannerTest`; the on-demand `UnitBaySmokeTest` (steppers, the zone grid, Next, OK with bad input,
       stances and ability chips clicked through the stage). Live: the probe's
       `lobby+configure` (`+multi`, `+bayrules`, `+bayclick=...`) opens the bay and clicks through it, and an OK after
       Next customizes both units; `lobby+c3+c3plan+c3build` plans a ten-unit force into two lances and builds them
       (two C3 networks, team BV 17,879 to 20,845). MekHQ and MegaMekLab compile.
     - ~~L16 Map setup~~. The map setup and the random map settings are native; the Swing `MapSetupDialog` is
       deleted (see step 6) and `RandomMapDialog` stays for other callers:
       - Edit Map and the Battlefield menu open a "war table" centre view (with Back) in place of `MapSetupDialog`:
         the map type (ground, low altitude, space) as a segmented choice; boards across and down as steppers; the
         board size picker with a custom size; the board grid as tiles with their previews, where a click selects a
         slot. The selected slot shows its rotation, theme and level offset (with Reset), and a searchable board
         browser with a preview that places a board, places it rotated, or makes a random or a surprise board from
         several picked ones (Pick All selects every slot at once). Load and Save Map Setup, the board browser's Filters
                  (tags, folders and boards of any size, in place of the Swing advanced map search), the planetary
                  conditions, the map assembly help, the 3D
         preview and Generate Battlefield sit in the view's header and footer.
       - Random Map Settings is a native dialog: the normal view sets each feature as None, Low, Medium or High by
         theme tab; the advanced view shows every generator field as sliders and steppers; the board size and theme
         sit above. Load, Apply and Save, OK and Cancel send the settings to the server as the Swing dialog does,
         and the normal or advanced choice is kept in the preferences.
       - The odd-sized board warning is a native dialog, shown when odd-width boards are joined across; "Don't show
         again" turns its preference off.
       - Loading and saving a map setup or random map settings use the system file dialog through
         `SystemFileDialog`, which wraps the start screen's `NativeFileChooser` (now able to save too); the start
         screen uses the same helper. Lobby input is blocked while it is open, and saving asks before replacing a
         file.
       - The logic is in `megamek.client.lobby`: `MapSetupForm` (size, slots, boards, search, generate, load and
         save, the odd-board check) and `RandomMapForm` (levels, advanced fields, apply and save).
       - Differences on purpose: boards are placed by a click (or double-click) rather than drag and drop; the Swing
         2D preview and its deployment overlay are gone, as the 3D preview stays; positive advanced fields are
         capped at 999; saving random map settings applies them and closes the dialog. `LobbyDialogEntryPointsTest`
         learned `HelpDialog`, which takes its owner last.
       Checks: `MapSetupFormTest`, `RandomMapFormTest`; the on-demand `LobbyMapSetupSmokeTest` (a slot and a board
       clicked and placed, the map grown, space chosen, a surprise board, random map settings changed and sent, the
       warning's "Don't show again"). Live: the probe's `lobby+mapsetup` and `lobby+randommap`, with
       `+mapclick=...` to click named controls; the log shows the setup after each click and the server's map
       settings at the end. MekHQ and MegaMekLab compile.
     - ~~L17 Lobby dialogs~~. The other dialogs and prompts the libGDX lobby opened are native, through
       `LobbyNativeDialogs`, with `GpuLobbyTools` as their EDT controller:
       - Victory Conditions (the Battlefield column's Change) shows objective cards, one per master switch (Battle
         Value destroyed and ratio, turn limit, kill count, objectives) with its values, and a General card; a card's
         switch arms its fields, numbers keep `VictoryOptionLayout`'s bounds, and OK sends the changed options (with
         the server password) and saves them as the last used ones, as the Swing victory dialog did (it is gone
         now).
       - The random army deals unit cards with their sprites from a random assignment table: Roll fills the hand to
         the unit count, each card can be kept, rerolled or discarded, the totals show BV and tonnage, and Add sends
         them to the chosen player as `RandomArmyDialog.commitChosenUnits` does. The generators beside the tables
         are native too (see "Random army generators" below), the Force Generator among them. The tables load on a
         thread of their own; the lobby waits for them.
       - Random skills and random names are small cards over the lobby with the Swing dialogs' choices (client,
         method, type, level, force close; faction, female share, ethnicity), Save and Randomize.
       - Load list opens the system file dialog through L16's `SystemFileDialog`, and
         `ClientGUI.loadListFile(Player, File)` loads the list as before.
       - The unit readout (unit menu View, BV and Cost) is a dossier: the sprite, name and line, tabs for the summary,
         the TRO, the BV and the cost calculations, and Prev/Next through several units. The Princess help opens in
         the chaptered document view (see below).
       - `LobbyCommands` asks through `LobbyAsks`, an asynchronous version of `LobbyPrompts` set with
         `LobbyCommands.asks(...)`, as L15's unit configurator is; with none set, as in MekHQ and MegaMekLab,
         `LobbyAsks.of(prompts)` answers through the blocking prompts (`DecliningLobbyPrompts` since the Swing
         prompts were removed, see step 6). The
         libGDX lobby's asks are native for the error and ready-blocked messages, confirmations, force and squadron
         names (the force name with suggestion chips), a Battlefield Support Asset's crew and damage, and the train
         order.
       - Still Swing, through `GpuSceneDialogs`: Add Unit (the Requisition supersedes it), the unit damage editor
         (`UnitEditorDialog`) and the GIF recording consent. The SBF and Alpha Strike stats, the unit's sprite and
         camo picker, the bot facing and role and auto-resolve are native now, and the readout has its Alpha Strike
         and Factions pages and stays live (see below).
       Checks: `VictoryConditionsFormTest`, `RandomArmyFormTest`, `RandomSkillsFormTest`, `RandomNamesFormTest`,
       `TrainOrderFormTest`, `AssetFormTest` and `LobbyAsksTest`; the on-demand `LobbyDialogsL17SmokeTest` (victory
       switch and count, roll, keep, discard and add, skills save, readout units, the prompts' suggestion, stepper and
       order buttons). Live: `lobby+victory`, `+randomarmy`, `+skills`, `+names`, `+readout`, `+princesshelp` and
       `+prompt=name`, with `+click=name,name` (see `LobbyToolsProbe`).
     - ~~L18 File choosers~~. Every file chooser the libGDX lobby opens is the system file dialog, through
       `SystemFileDialog` (as the start screen and the map setups use it). The routes' logic is in the toolkit-free
       `megamek.client.lobby.LobbyFiles` (which folder, title, filter and default name each route asks with, what is
       saved or loaded, the error messages), with the dialog injected as a `LobbyFiles.Chooser`:
       - Game options Save and Load (the native game options view) open in `mmconf` with the "GameOptions" XML
         filter, instead of `GameOptionsDialog`'s JFileChooser; ".xml" is added to a saved name as before.
       - Loadouts (Save and Load in the player settings view, the unit menu's Save/Apply configuration) open in the
         user loadouts folder with the "adf files" filter; an unreadable file gives the ADF read error as before.
       - Save List opens the system dialog with the player's name as the file name instead of
         `ClientGUI.saveListFile`'s JFileChooser; Load List (L17) now goes through `LobbyFiles` too. ".mul" is
         added unless the name ends with ".mul" or ".xml", as the Swing client does.
       - The unit menu's sprite export asks for a PNG through the system dialog instead of an AWT `FileDialog`.
       - The game options and player settings views' hosts are asynchronous (they get a callback), so the lobby
         keeps drawing while the dialog is open; `LobbyUnitActions` takes the `LobbyFiles` to use.
         `GameOptionsDialog`, `ClientGUI.saveListFile` and the other Swing choosers that MekHQ, MegaMekLab and the
         in-game screens open are unchanged.
       - Bot presets have no file chooser: `BotSetupForm`'s named presets are kept in the bot behaviours file, so
         there is nothing to move.
       Differences on purpose: the system dialog filters by extension only, so the game options load shows every
       XML file and refuses one without options with a message (the Swing chooser hid it); the native dialog has no
       title of its own (the OS shows "Open" or "Save As"; the lobby's title is logged); Windows may open the
       folder it last used instead of the given one; the unit list folders are remembered while MegaMek runs, not
       across runs; a save asks before replacing a file; the sprite export opens where the system last saved.
       Still Swing: the SBF and Alpha Strike stats dialogs' export and Add Unit's advanced search (through their
       Swing dialogs). Checks: `LobbyFilesTest` (each route's folder, filter and default name, save and load
       round-trips, a cancel, a non-options XML refused, a file that is no loadout, a unit list that fails to load, the
       sprite's extension); the on-demand
       `LobbyFileChoosersSmokeTest` (with a fake chooser: the options view's Save and Load round-trip a game option,
       the player settings' loadout Save and Load round-trip, a unit list saves and loads back, a cancelled sprite
       export writes nothing). Live, through the real Windows dialog: the probe's `lobby+gameoptions`,
       `+playersettings`, `+savelist`, `+loadlist` and `+sprite` with `+click=options-save` and similar; the log
       shows `[LobbyFiles] The system file dialog opens: ...`, the answer, and what was saved or loaded.
     - ~~Review polish~~. From a live review of the branch:
       - Top bar: the warnings chip moved into the status chips in the middle, so the right holds only actions, Game
         Master first and Ready last as the primary one.
       - Unit ids always show, on cards and compact rows; the `#` toggle, the `LobbyShowUnitId` client setting and
         its Client Settings checkbox are gone (the board's own unit id setting stays).
       - Compact rows show as many facts as their width holds, each in a column of its own width so they line up down
         the list like a roster: tonnage and weight class (`LobbyUnit.weight`), movement, pilot, skills and the most
         important tag. A narrower list drops the tag first, then the pilot, movement and weight; the skills stay
         longest.
       - Readouts (TRO, BV and cost): consecutive table rows share one table, so values line up in columns (the TRO's
         mass and tonnage, the BV report's results), and the last column takes a shared width instead of wrapping its
         text (the "rn" at the end of Base Unit BV). Empty report rows are dropped.
       - The unit menu drops View BV Calculation and View Cost Calculation; the unit's View has both as tabs.
       Checks: `LobbyForcesTest` (the weight text), `LobbyForcesPanelTest` (how many facts a width holds), the
       on-demand `LobbyTogglesSmokeTest` (cards and compact rows show their ids; a wide compact row shows every
       fact, a narrow one keeps the skills and drops the tag). Live: `lobby+compact` at 1920 and 1300 wide, and the
       new `lobby+readout=tro`, `=bv` and `=cost` pages for the readouts.
     - ~~Review polish 2~~. From the second live review:
       - Pilot tab: the name and callsign fields are the same length (both random buttons share one width), Random
         Skill sits on the row of skill dials, and the aptitudes list gunnery before piloting, as the numbers do.
       - One footer order everywhere, as tokens.md says: the main action first, the buttons centred and of one width.
         `UiDialog` enforces it (`footerButton` puts the main button first whatever the call order); the unit bay's
         status now sits above OK / Apply / Cancel, and the C3 manager's above its centred actions, the main one
         first. The Swing dialogs the lobby still opens already put OK first.
       - Deployment: a picture of the current board (`LobbyZoneMap`) chooses the zone. Its thirds are the compass
         zones and the middle is the centre; the chosen zone's hexes (`UnitConfigForm.zoneHexes`, from
         `Board.isLegalDeployment` with the form's offset, width and Any box) are tinted over the terrain and follow
         every change. Player's start, Any, Edge and custom zones stay as chips beside it. The offset and width
         steppers only apply to edge zones and Any (as in Swing), and a hint now says so, or that the rules fix the
         width, instead of leaving them silently disabled. Without a board the old grid of buttons stays.
       - Nested cards (the unit bay's sections, the equipment bins and the options cards) use the plain frame; only
         the outer frame has corner ticks.
       Checks: `UnitConfigFormTest` (the compass thirds, the zone hexes following offset and width), the on-demand
       `UnitBaySmokeTest` (a click on the picture chooses the zone, the offset steps it in, the hint). Live: `lobby+configure+bayclick=bay-tab-deployment,bay-zone-<id>` and `lobby+c3`.
     - ~~Review polish 3~~. From the third live review:
       - Start screen welcome: the Swing licensing dialog is now `StartWelcome`, a token card that unfolds from a
         line at its centre while the screen behind darkens (`UiDialog.unfold`), then reveals its bands: the
         version, the unofficial-software callout in `body.strong`, overline sections for the open-source rules and
         for help and community (wiki, Discord), and the trademark line in muted text. "Don't show this again" and
         Acknowledge keep `NagForReadme`; Quit (and Escape) leave. Without a live start screen the Swing dialog
         still shows.
       - Requisition: the category tab (Meks, Vehicles, ...) is kept with the other filters in the
         `RequisitionFilters` preference (`C:<CATEGORY>;`), so reopening it shows the tab and filters last used.
       - Readouts: label/value rows share one label column, as wide as the widest label (at most half a
         `dialog.sm`) and the same as the tables' first column, so values such as the year and the C-bill cost line
         up with each other and with the tables below. A two-column table (the summary's availability) is label and
         value pairs, so its values start there too instead of where wider tables put their last column.
       - Firing arcs: the gaps between sectors are an even `space.md` band, so each sector's sides are straight and
         parallel to the divider instead of fanning out from the centre.
       - Pilot tab: Random Skill is top-aligned with the skill dials.
       - Full panels (unit bay, C3 manager, map setup) end in a game-style command bar: the status on the left, the
         buttons bottom right with the main one in the corner (Cancel, Apply, OK; the C3 actions then Build). Cards
         keep their centred footer, main action first.
       - Map setup: Preview 3D has a cube icon, and closing the preview returns to map setup instead of the lobby.
         On a 1080-high window the drawer no longer overflows under the command bar: it scrolls, and its board list
         keeps at least four rows.
       Checks: `RequisitionCatalogTest` (the kept category), `UiArcDiagramTest` (the even gap), the on-demand
       `StartWelcomeSmokeTest` (unfold timing, the blocked screen, links, checkbox, Enter, Quit and Escape),
       `UnitBaySmokeTest`, `LobbyMapSetupSmokeTest` and `LobbyDossierTabsSmokeTest`.
       Live: `main+welcome`, `lobby+readout`, `lobby+c3`, `lobby+mapsetup` and the pilot tab.
     - ~~Random army table browser~~. The random army's table was one select listing all ~8,600 random assignment
       tables. It is now a browser on the dialog's left, beside the hand:
       - Folders open one at a time: source, faction, command, unit type. Each folder row shows its years
         ("3076–3100", taken from the "(3076 - 3100) - FM 3085" folder name) and its table count in aligned columns.
       - A back arrow goes up a folder, and the line under the open folder's name shows where it is.
       - A search finds tables across all folders when every word is in the table's name or its folders. A
         four-digit year also matches every source whose years cover it, so "davion heavy 3067" works. The search
         shows up to 80 results, each with its path, and counts the rest.
       - The dialog opens on the folder of the last chosen table. The right side shows the table being rolled on
         ("Rolling on", with its path) above the count, Roll and the hand.
       The browsing is the toolkit-free `RatBrowser` in `megamek.client.lobby`, built from the generator's
       `RatTreeNode` tree.
       Checks: `RatBrowserTest`, plus the on-demand `LobbyDialogsL17SmokeTest`, which opens a folder, picks a
       table, goes back, searches, picks a result and ends the search.
       Live: `lobby+randomarmy`. The probe's click list now takes a `type:text` step that types into the focused
       field.
     - Review fix after #35: while a roll ran on the Swing thread, the random army's Keep, Discard and Clear
       could still change the hand, so discarding mid-reroll threw in `RandomArmyForm.reroll()`. They are now
       disabled and ignored while busy. The map setup no longer attaches a new tooltip to Generate on every
       refresh.
       Checks: `LobbyDialogsL17SmokeTest`, which holds a reroll on the Swing thread and clicks the locked
       controls, and `LobbyMapSetupSmokeTest`, which refreshes 20 times and counts Generate's listeners.
     - Drake's review: the Requisition's "For" picker moved from the source row to stand beside Add, with the
       recipient's camo or colour as a swatch. While the Requisition is open, the roster and the picker follow
       each other: clicking your own card or your bot's card makes it the recipient, the recipient's card is
       highlighted, and other players' cards are ignored. "Add a new team" became "Add opponent on a new team",
       because it adds a bot; the server can't hold an empty team, so there is no client-only placeholder.
       Checks: `LobbyRecipientSmokeTest`. Live: `lobby+requisition+atlas+pick+pickbot` with `MM_LOBBY_BOTS=1`.
     - Illiani's bug, loaded save: after closing a game loaded from the start screen, the start screen took no
       input and couldn't be closed. The save's first phase changes asked their questions (turn sound, GIF
       recording) about a second before the board was presented. They fell back to app-modal Swing dialogs that
       stacked inside each other and outlived the game. Now `GpuBoardWindow.route` waits in a nested event loop,
       for at most a minute, while the client's board is starting, so those questions are asked in the board. A
       client GUI that has died answers any remaining question as closed, without showing it: the event whose
       question closed the game would otherwise go on to its next listener and ask in Swing over the start
       screen. The turn-sound and GIF questions also stop asking twice when a phase change arrives while they're
       open. Checks: `GpuDialogRoutingTest` (a startup prompt asked natively, a dead client's prompt) and
       `GpuChoiceRoutingTest`. Live: Illiani's save, closed from the board, back to a working start screen.
     - More Swing dialogs made native:
       - The lobby's own questions:
         - The GIF recording consent at Ready is now a native yes/no card (`LobbyNativeDialogs.yesNo`) with its
           "remember" box. The answer is recorded (`MinimapPanel.recordGifRecordingDecision`), then Ready goes
           on. Escape now cancels the Ready and records nothing; Swing's close counted as No.
         - The bot readme nag, when a bot joins, asks natively over the lobby (`GpuLobbyWindow.nagBotReadme`),
           and Yes opens the native Princess help. It no longer blocks the bot's thread. Without a lobby on show,
           the Swing nag stays.
         - A lobby that fails leaves its message for the start screen, which shows it as a native notice
           (`GpuStartWindow.notice`). When MegaMek exits, or no start screen exists (under MekHQ), the Swing
           alert stays.
       - The start screen briefing's Swing dialogs:
         - The camo chooser is the lobby's native one.
         - The game options are the lobby's native dialog. A scenario's locked options show greyed with a
           Locked chip and take no change (`GameOptionsForm.lock`). As before, no options are saved as last used.
           Save and load go through the system file dialog.
         - The planetary conditions are the lobby's native dialog.
       Checks: `GameOptionsFormTest` (locked options), `LobbyNativeDialogsSmokeTest` (the yes/no card's box and
       Escape, a locked option that takes no click) and `GpuDialogRoutingTest`. Live: `briefing+rules`,
       `+conditions` and `+camo` (with `MM_START_SCENARIO` pointing at a scenario that leaves them open), and
       `main+notice`.
     - Lanceman's round:
       - The wheel scrolls a list anywhere over its rows, not only over its bar. A list inside another scrolling
         pane (the camo tree and grid in the dialog's body, the board list in the map setup's drawer) lost the
         wheel to the pane round it, which took the scroll focus last as the enter bubbled up.
         `UiKit.wheelWhileHovered` now leaves the focus with the innermost pane that can scroll.
       - A right click (and a click) anywhere on a unit's card, or a player's card, reaches it. A `Table` takes
         only its children's hits by default, so a press between the labels went nowhere.
       - The camo picker's categories start folded; only the way to the current camo is open.
       Checks: `UiGallerySmokeTest.aListInsideAScrollingPaneTakesTheWheelOverItsRows` and
       `LobbyTogglesSmokeTest.aRightClickAnywhereOnACardOpensItsMenu`. Live: `briefing+camo`, the wheel over the
       tree.
     - Drake's map setup round, after #36 (pushed straight to `UI`):
       - The board browser has thumbnail and list views, and each slot has its own rotate, theme and level
         controls. A generated slot shows a preview. Inspect in 3D, and Inspect's "Point to inspect hexes"
         (`GpuHexHover`, `GpuMapHexCard`) shows each hex's terrain on a card. Thumbnails read only the terrain
         (`BoardFile.readTerrain`).
       - The preview shows the planetary conditions, in the lobby and in the Swing `MapSetupDialog`
         (`GpuBoardWindow.openPreview(frame, board, conditions)`).
       - Board stacks: a slot can hold several boards (Add to stack). The game rolls one of them, or keeps it a
         surprise until the game starts, and another can be rolled or revealed. `MapSettings` keeps the stacks
         (`getBoardStack`, `setBoardStack`) and `MapSetup` saves them as `<STACK>` elements; older setup files
         still load. When only a stack changes (`equalBoardConfiguration` and `!equalBoardStacks`), the server
         keeps the lobby's generated board. `removeUnavailable` now builds a surprise from the boards that are
         still available, not the full list, and prunes the stacks.
       - `MapSetupForm` holds pending local edits, so a late server echo doesn't undo a newer change.
       - `LobbyCommands.applyMapSetup` takes `(MapSettings, MapSetup)`. MekHQ doesn't call it; MekHQ and
         MegaMekLab still compile.
       Checks: `MapSettingsTest`, `MapSettingsDataTest`, `MapSetupFormTest`, `LobbyMapSetupControllerTest`,
       `MinimapTerrainTest` and `LobbyMapSetupSmokeTest`.
     - Tester feedback round on `lobby-followups`:
       - Camo chooser (Illiani): the tiles shrink from 104 to 72 px, so a `dialog.lg` dialog shows six columns.
         The grid's height now follows the window (`LobbyNativeDialogs.camoGridHeight`, 240–560 px) instead of a
         fixed 300 px.
       - Saving in the lobby: the top bar gains a ⋮ game menu next to the settings gear, with "Save game…" (the
         system file dialog, in `savegames`, `LobbyFiles.Route.SAVE_GAME`) and "Quick save". Ctrl+S
         (`LOCAL_SAVE`) and Ctrl+Shift+S (`QUICK_SAVE`) do the same. Both send the `/localsave` command that the
         Swing menu bar sends (`LobbyCommands.saveGame`, `quickSave`). The chat then says where the game was
         saved, or that it was not (`AbstractClient.setSaveCompletionCallback`).
       - Add unit (Lanceman): a new "Other" tab and type filter hold the four unit types no tab had: handheld
         weapons, mobile structures, advanced buildings and battlefield support assets
         (`RequisitionCatalog.Category.OTHER`). A test checks that every `UnitType` has a tab.
       Checks: `RequisitionCatalogTest`, `LobbyFilesTest`, `LobbyCommandsTest`,
       `LobbyTogglesSmokeTest.theGameMenuInTheTopBarSavesTheGame` and `LobbyNativeDialogsSmokeTest`.
     - Second tester feedback round on `lobby-followups`:
       - Dialog footers: the buttons are centred on the card, as tokens.md says, while the leading side (a tool
         or check box) stays `xxl` clear of them. A wider leading side, such as the Welcome dialog's "Do not
         bother me again", sends them to the right edge rather than crowding it. The first button no longer
         takes the button gap as a left margin. The same "gap before the first" slip is fixed
         in the C3 view's buttons and the crew tools' first field.
       - Camo chooser: a new `dialog.xl` width (960) for picture browsers fits eight columns of 72 px tiles.
         Like every dialog, it shrinks to the window less `xxxl` on each side.
       - Loading from the lobby: the ⋮ game menu adds "Load game…" (the system file dialog, in `savegames`,
         `LobbyFiles.Route.LOAD_GAME`) and "Quick load". Ctrl+L (`LOCAL_LOAD`) and Ctrl+Shift+L (`QUICK_LOAD`)
         do the same. Each asks first, as the Swing menu did (`ClientGUI.LoadFromLobby`), then leaves the lobby
         quietly and loads the save (`ClientGUI.leaveLobbyAndLoad`). A MekHQ game offers no loading
         (`GpuHost.keepsOpen()`), since MekHQ loads its own campaigns.
       - Add unit: the Type filter row offers only the types that hold a unit the game's rules allow
         (`RequisitionCatalog.types`, carried in `RequisitionSearch.Result`). A chosen type stays so it can be
         cleared.
       Checks: `RequisitionCatalogTest.theTypeRowOffersOnlyTypesWithAnAllowedUnit`, `LobbyFilesTest`,
       `LobbyTogglesSmokeTest` (the game menu saves and loads; a MekHQ lobby only saves) and
       `LobbyNativeDialogsSmokeTest.theFooterButtonsStayCentredOnTheCardWithAToolBesideThem`.
     - Menu polish on `ui-work`, so the lobby has fewer nested menus and fewer Swing dialogs:
       - Leaving the lobby asks "Save before leaving?" in a native dialog (`LobbyNativeDialogs.saveFirst`)
         instead of the Swing "Save First?" question (`AbstractClientGUI.handleExit`). Save… opens the system
         file dialog and leaves once the game is written; Don't save leaves (`AbstractClientGUI.exitWithoutAsking`);
         Cancel or Escape stays. No "Don't ask again" box: it pushed the footer past the card, and Settings →
         Advanced already turns the question off (`AdvancedNoSaveNag`). The battle window asks too, in its own
         window, and picks the save file in the system file dialog (#39).
       - A system menu, as a game's pause menu (`LobbyNativeDialogs.systemMenu`): Resume, Save game…, Quick save,
         Load game…, Quick load, Settings and Leave lobby, one column of buttons in groups, with each shortcut in its
         tooltip. Esc opens it once nothing else is left to close, and closes it again. The top bar's gear, ⋮ game
         menu and Leave button become one ☰ button that opens it, so the bar ends with the Game Master's seat, Ready
         and ☰ in the corner, as a game's menu button. The shortcuts stay (Alt+C, Ctrl+S, Ctrl+Shift+S, Ctrl+L,
         Ctrl+Shift+L). A MekHQ lobby offers no
         loading here either.
       - Player cards without a menu (`LobbyPlayersPanel`): the ⋮ button, the right click and the player menu's
         submenus are gone. On the local player's own cards and their bots' cards, the team and the deployment area
         are quiet buttons on the second line: Team opens a flat list of teams with the current one checked, and
         the deployment button opens the start positions as the player settings' compass, with the map's custom
         zones under it. A rail under the ready mark holds icons for the player settings, a bot's own settings and
         Remove bot; a disconnected player's card offers Replace with a bot. The rail keeps the forces line's full
         width; on the line itself the icons cut "3 units" short. The swatch still opens the camouflage and a
         double click the player settings. The Game Master item left the card for the top bar's seat
         (`LobbyPlayersPanel.Actions.toggleGameMaster` is gone). `lobby+menu` now opens the deployment picker.
       - The battlefield column without its ⋮ menu (`LobbyBattlefieldPanel`): a cube icon beside Change map previews
         the map in 3D, and a map rolled at launch shows a die (Generate battlefield, enabled when no surprise
         board stops it) and the random map settings beside its line (`LobbyBattlefield.rolled`). Loading and
         saving the map setup were already in the map setup's footer; the Board Editor joins them there
         (`LobbyMapSetupView.Action.BOARD_EDITOR`).
       - Unit cards act in place, and the unit menu no longer cascades (`LobbyForcesPanel`). A wide card of the local
         player's unit shows Configure, C3 (for a unit with C3, opening the network manager on it) and Delete as icons
         beside its ⋮; a compact row keeps only the ⋮. In the menu, a submenu replaces the list in the same popover,
         under the submenu's name and a Back row (Left and Esc go back too), instead of opening up to four
         popovers side by side. `lobby+unitmenu+unitsub` shows a submenu.
       - Every kit dialog answers Esc, even with a text field focused (`UiDialog`): libGDX's `TextField` takes every
         key, so Esc never reached the modal and the player settings, which open on their name, stayed open. The
         dialog's first focus is now its first text field, else its primary button, else its first control outside
         the title bar, so the system menu starts on Resume rather than the title bar's ×.
       - A tidier player card (`LobbyPlayersPanel`): the swatch, name, chips and ready mark share the first line, so
         YOU and the ready circle line up; the team and deployment pickers run the card's full width under it,
         starting under the swatch; and the card's icons (settings, bot settings, Remove bot, Replace with a bot)
         end the totals line, in the ready mark's column, rather than a rail that left space under the swatch. A
         bot's card no longer cuts its team short.
       - The random map settings keep one size (`LobbyRandomMapView`): the page takes the size of the largest tab,
         measured once for the normal view and once for the advanced view, so the tabs no longer jump.
       - More of a unit's actions on its wide card: View (eye) and Alpha Strike stats for any unit the local player
         can see, and for their own Configure, Camouflage, C3 and Delete, at most four to a row with the ⋮ last in
         the corner. An icon runs the unit menu's own command on the unit (`LobbyUnitMenu.unitCommand`, through
         `GpuLobbyWindow.unitCommand`), and the card's ⋮ leaves those items out (`LobbyUnitMenu.of(…, omit)`). A
         right click, a compact row's ⋮ or a menu for several units keeps them all. Edit Damage stays in the menu,
         since only the menu knows when a Game Master takes it away.
       - The card's icons settle into two rows (`LobbyForcesPanel`): the first always holds the main actions, View,
         Configure, Delete and the ⋮; the second, under it, the secondary ones a unit may lack: Edit Damage (when the
         local player may edit it, now carried on `LobbyUnit.damage` from `LobbyCommands.canEditDamage`; under a Game
         Master everyone else finds it, greyed with the reason, in the ⋮ menu), Camouflage and C3. Alpha Strike
         stats, a Swing dialog, go back into the menu.
       - The team picker's icon lines up with the swatch and the totals: its row starts the quiet button's inset to
         the left (`LobbyPlayersPanel`).
       - A dialog that loses its keyboard focus takes it back (`UiDialog`): a slider or a closing popover drops the
         stage's focus, and Esc then fell through to the lobby, which ignores it while a dialog is open, so the
         random map settings never closed on Esc. The random map settings no longer pin the page's width to the
         widest tab either, which pushed the advanced view's Theme out of the card; only the height is pinned.
       - Edit Damage is a libGDX dialog (`LobbyDamageView`, through `LobbyNativeDialogs.damage`) for every unit the
         Swing editor takes, which the lobby no longer opens: the unit's paperdoll on the left, coloured live by the
         edits with the change from the unit as read, and the picked location's values on the right, or the unit's
         general ones (`SI` on the doll, or Whole Unit, picks those).
         - Armour, rear armour, structure, ammunition shots, a platoon's troopers and a bay's capacity are health
           bars (`UiHealthBar`): a drag or a click sets the value in one go, the field types it, and − and + still
           step it. Systems and equipment take hit boxes; breached, blown off, jammed and the like are switches.
         - The location dropdown went: the doll picks, and ‹ › chevrons step through the locations. A unit with no
           doll (battle armour, buildings, capital fighters, gun emplacements) picks from a list of its locations
           instead; a conventional platoon has only its own values, so the list and chevrons hide.
         - The damage roller is a row of level tiles (`UiLevelTiles`: None, Light, Moderate, Heavy) under both
           columns, each with a pip meter in its colour (`status.success`, `accent.primary`, `status.warning`,
           `status.danger`); the rolled one lights up, and the die rolls it again. Each roll starts again from the
           unit as read.
         - A Mek shows its record sheet's three dolls, as the board's unit sheet does: front armour, and rear armour
           over structure beside it, each under its caption, and any of them picks a location; with the structure
           on its own doll, the front doll shows the armour alone. The dialog is extra-large for those; other units
           keep one doll. The values pane is taller (348), as high as the dialog can grow and still fit a 900 pixel
           window at the shipped scale.
         - The lobby's dolls are vivid (`GpuPaperdoll.vivid`): a critical location's red is stronger, with its
           numbers in `text.primary`, so it stands apart from a damaged amber one, and an exposed location's change
           takes the dark ink its number does. The board's dolls are unchanged.
         - Large craft add their systems (CIC or FCS, K-F drive parts, grav decks, docking collars, sail, K-F boom)
           and their transport bays, a place of their own with each bay's doors; a building edits its power and
           gunners (stunned turns, killed per hex) instead of a crew.
         - The values live in the toolkit-free `UnitDamageForm`, which writes a partial `DamageEditSpec` through
           `DamageEditApplier`, so what it does not show stays as it was. More… (the way to the Swing editor) is
           gone, and with it the bug where More → Apply closed both dialogs and dropped the damage.
         - The Game Master's skill modifiers are only on the board's native editor, with a game in play; the lobby
           has none yet.
         - `lobby+unitdamage` opens it for a shot, `+next` steps on a location and `+heavy` clicks the Heavy tile.
       - Game options moved to the top bar, because testers did not find them in the battlefield column: a
         `button-special` Game options button with a gavel stands before the Game Master's seat, its tooltip naming
         the era, tech level and notable rules that the column's Rules section showed. It keeps its name while the
         whole bar fits, and folds to its gavel when the bar has no room for it. The Rules section and its chips are
         gone from the column.
         - Planetary conditions and Victory are summary cards (`UiSummaryCard`, `UiKit.summaryCard`): the whole card
           opens the setting, its edge strong under the pointer and a › chevron by the title, instead of a quiet
           Change button beside the overline. In space the conditions card is disabled, muted and without a chevron.
       - The damage editor became the Unit Status dialog and took in the unit menu's Deploy submenu. The Whole unit
         values end with a Deployment section (`UnitDamageForm.deployment()`): heat at start (moved off a Mek's
         centre torso), prone, hull down (TacOps hull-down rule; tanks only if hull-down capable), hidden (hidden
         units rule), wanted for scanning (a Game Master's, in a game with objectives)
         and the deployment round, a select from pre-game (walk-on rules only) and game start to round 40. These are
         written straight to the unit, and neither Restore Unit nor a roll touches them. A unit already hull-down or
         hidden keeps its toggle with the rule off, so it can be cleared.
         - The card's wrench opens it for every unit the player configures. Under a Game Master, a player who isn't
           one sees the damage read-only (`UnitDamageForm.Options.damage`), with a note in place of the roller and
           Restore Unit disabled, and the dialog opens on the Deployment section. An asset's damage is still the
           Game Master's alone.
         - A single wide card's ⋮ leaves Deploy out, because a submenu can now be omitted by key (`LMP_DEPLOY`).
           An asset's card keeps it, since its status dialog has no deployment (`LobbyUnit.statusDeploys`).
           Compact rows and multi-select menus keep it, and the item is renamed Unit Status... in every menu.
         - Checks: `UnitDamageFormTest.theDeploymentReachesTheUnitAndRepairAndRollsLeaveIt` and
           `readOnlyDamageWritesOnlyTheDeployment`, `LobbyAsksTest.readOnlyDamageIsRefusedBySwing`,
           `LobbyUnitMenuTest.theUnitStatusIconLeavesTheDeploySubmenuOut` and
           `LobbyDamageSmokeTest.underAGameMasterTheDamageShowsAndTheDeploymentEdits`.
       - Unit Status and card polish. Each value row is its own Table (`LobbyDamageView.line`), because one Table
         mixing full-width bars with label/control rows squeezed the control column until toggles and hit boxes
         were clipped. Controls now end on one right edge: a label-less `UiChoice` has no trailing gap and a
         `UiHealthBar` ends on its "/ max". The deployment round is a ‹ › selector (`UiKit.selector`, a
         `UiStepper` over named choices), not a 40-entry dropdown.
         - The card's second icon row is Unit Status, Camo, Randomize (a die opening Name, Callsign or Skills) and
           C3, up to eight icons. The ⋮ leaves out Randomize and C3, which are now omitted by key
           (`LMP_RANDOMIZE`, `LMP_C3`); the C3 network manager has the rest of that submenu.
         - Warning chips keep their size in a `UiChipRow` (`UiKit.chipRow`). Those that don't fit fold into "+n",
           instead of squeezing until the icon and text spill out.
         - Checks: `LobbyUnitMenuTest.theRandomizeAndC3IconsLeaveTheirSubmenusOut`,
           `LobbyUnitCardActionsSmokeTest.theRandomizeIconOffersNameCallsignAndSkills` and
           `chipsThatDoNotFitFoldIntoACountWhole`, and `LobbyDamageSmokeTest` stepping the round.
       Checks: `LobbyNativeDialogsSmokeTest.theSaveQuestionBeforeLeavingSavesLeavesOrStays`,
       `LobbyTogglesSmokeTest.theMenuButtonInTheTopBarOpensTheSystemMenu`,
       `gameOptionsInTheTopBarOpensTheGameOptionsNamedOrFolded`,
       `theSystemMenuSavesLoadsOpensTheSettingsAndLeaves` and `aLobbyThatCannotLoadOffersOnlySaving`;
       `LobbyPlayerCardSmokeTest` (the rail's icons, the team list and the deployment compass, clicked through the
       stage; another player's card has no controls) and `LobbyRecipientSmokeTest`, whose card click now lands on
       the name line; `LobbyMapSetupSmokeTest` (Board Editor) and
       `LobbyBattlefieldTest.generatedRandomAndSurpriseSheetsAreRolled`; `LobbyUnitCardActionsSmokeTest` (the card's
       icons and the submenu's Back, Esc and Left, clicked through the stage);
       `LobbyNativeDialogsSmokeTest.escapeClosesADialogWhoseTextFieldHasTheFocus` and
       `theFirstFocusIsTheFirstButtonNotTheTitleBarClose`; `LobbyMapSetupSmokeTest.theRandomMapSettingsKeepTheirSizeAcrossTheTabs`;
       `LobbyUnitMenuTest.aCardsIconsLeaveTheirItemsOutOfItsMenu` and `aCardIconRunsTheMenusCommandOnItsUnit`, and
       `LobbyUnitCardActionsSmokeTest` (every icon clicked, the main and secondary rows, the ⋮'s menu without them,
       no damage icon when a Game Master keeps it); `escapeClosesADialogWhoseTextFieldHasTheFocus` (Esc with no
       focus) and `theRandomMapSettingsKeepTheirSizeAcrossTheTabs` (Esc closes it, Theme inside the card);
       `UnitDamageFormTest` (a Mek's, vehicle's, VTOL's and fighter's places and values, repair, the partial spec
       written to the unit, ammunition and weapon switches, the roller, and every kind of unit the Swing editor
       takes read unchanged and applied: a platoon's troopers, each battle armour trooper, a DropShip's systems and
       bays, an emplacement, a building's power and gunners) and `LobbyDamageSmokeTest` (the doll's left arm
       clicked, a bar dragged and a hit box, the chevrons, a roll lighting its tile, the rear armour and structure
       dolls clicked, Restore Unit, and OK writing the armour to the
       unit; a squad's location list and a platoon's troopers clicked through the stage).
     - ~~Random army generators~~ (phase 1). The Swing random army dialog's generator tabs are native. A strip of
       mode tiles over the random army's left pane picks where the hand comes from: Tables (the browser above),
       Battle Value, Balanced, Faction and Formation. The hand, Roll, the totals and Add stay the same on the right;
       a generator is a `RandomArmyForm.Dealer` in `megamek.client.lobby`, toolkit-free:
       - Battle Value (`BattleValueArmy`, the Swing BV tab): steppers per kind (Meks, vehicles, battle armour,
         infantry) with the available count or a warning when there are none, a line on how the budget is split
         (by count × average BV per kind, infantry last), the BV budget and design years as ranges, canon units
         only and padding spare BV with infantry. It deals through `RandomArmyCreator.generateArmy`, whose kept cards
         count toward their kind. The count field hides, since the kinds set the size.
       - Balanced (`BalancedArmy`, the simple lance): balance by BV or tonnage, a target and a tolerance, dealt
         through `SimpleRandomLanceCreator.buildForce` against what the kept cards leave.
       - Faction (`RatGeneratorForm` over `FactionChoice`): year, faction (minor ones on a switch), command and
         rating (segments for short codes, a select for named ratings), then the options (unit type, weight
         classes, roles, role strictness, network, motive) and under them a table preview, shown on demand, which
         lists the generated table's units with their share and BV and takes one into the hand.
       - Formation (`FormationForm`): the same faction block, unit type, a formation of those the type can head or
         join, extra units (a select) and their type, and network. It deals a whole hand, so its cards are not kept or
         rerolled alone.
       - The Battle Value and Balanced generators share the Requisition's advanced search
         (`LobbyAdvancedSearchView`) as a filter, which swaps into the dialog's body with a match count.
       - The RAT Generator loads in the background; the Faction and Formation panes show it loading and Roll waits.
         A generator's faction, year and rating are noted with the dealt units (`GenerationContext`) and the last
         faction and unit type are remembered for the next opening, as is the mode, kept as the Swing random
         army's last tab so either opens on the same generator.
       - Every card and every unit row of the Faction table preview opens the unit's readout (summary, TRO, BV,
         cost) over the random army, as the Swing tables' View, View BV and View Cost did.
       - ~~Still Swing: the Force Generator~~ (phase 2, below).
       Checks: `ArmyGeneratorsTest`, `RandomArmyFormTest` (a dealer, a whole hand, counts of its own, the context)
       and the on-demand `LobbyDialogsL17SmokeTest.theRandomArmyGeneratorsDealByTheirChoices` (the remembered
       mode, Battle Value's stepper and roll, the filter opened and closed, Balanced's roll, Faction's and Force's
       loading state) and `theRandomArmyRollsKeepsAndAdds` (a card's readout, shown over the army).
       Live: `lobby+randomarmy+click=army-mode-battleValue`.
     - ~~Random army Force Generator~~ (phase 2). A sixth mode tile, Force, rolls a whole command as its faction
       would field it; the Swing "Force generator…" footer button is gone. The model is `ForceGeneratorForm` in
       `megamek.client.lobby`, toolkit-free, and the edits and the summary it shares with the Swing generator are
       `ForceEdits` and `ForceComposition` in `megamek.client.ratgenerator`, which the Swing generator now calls too:
       - The left pane has the Swing generator's options: year, faction, command, unit type (or combined arms),
         size, rating, option, experience, weight class or infantry class, roles, and the transport block
         (detachments, DropShip, JumpShip, WarShip and cargo shares, carriers' fighters).
       - In the hand's place (`LobbyForceGeneratorPane`): the command's organisation, faction, rating, units, BV
         and tons; Generate, which rolls on the Swing thread and processes off it, as `GenerateTask` does, each roll
         folded into the command by echelon (`ForceEdits.accumulate`); Export, a .mul through `LobbyFiles`'
         `EXPORT_FORCE` route; the organisation as a searchable tree whose rows' eye leaves a branch out of the game
         or brings it back.
       - The chosen node's orders: its readout, Reroll ship, and change the formation to, or add a formation of,
         the type picked in the formation mix (the Swing mix's sampled palette, used as a brush; each type's tip says
         what it needs and how often the sample built it). An order that cannot run says why; a change that lands
         as another type or finds no units says so after.
       - The composition by unit type and weight class, as the Swing summary.
       - Add sends the included units for the chosen player as the Swing generator's Okay does: wired (C3, force
         strings), carried units loaded, the context noted, the command cleared.
       Checks: `ForceGeneratorFormTest` (folding rolls by echelon, the formation template, the tree's children,
       leaving out, the markup dropped), `LobbyFilesTest.aGeneratedForceExportsAsAUnitListAndRemembersTheFolder`,
       `ForceGeneratorSummaryRowKeyTest`, and the smoke test's Force loading state. Live:
       `lobby+randomarmy+click=army-mode-force`, then `army-force-generate`.
     - The follow-up round after #34 (steps 0 and 0.5, L14–L18, review polish 1–3 and the random army browser
       above) is done. Still open, as the next lobby work:
       - Live checks: a real MekHQ game, a network reconnect, a password-protected game, and a second human
         player in a second MegaMek window. Already checked: saving and loading game options, a loadout and a
         unit list through the real system file dialog (L18), and a second human as the Game Master seat (a
         windowless client). Bot presets have no file to save.
       - The last Swing dialogs the lobby opens, to move into libGDX: none from the forces column. The random
         army's Force Generator is native now, Add unit opens the native requisition, and the Swing forces
         commands the lobby once fell back to (`SwingLobbyServices.forcesCommand`) are gone. The Swing random army
         stays for the start screen, a battle's reinforcements, the Game Master's player setup, MegaMekLab and
         MekHQ.
       - Done: auto-resolve is native, one briefing card (`LobbyAutoResolveView` over the toolkit-free
         `AutoResolveRun`). With the odds setting on, the staff simulate the battle in the background while the
         card cycles their chatter and counts the battles fought, then shows the chance of victory as a big colored
         percent with Victories, Defeats and Draws (the Swing chance dialog never counted draws) and Resolve battle.
         The battle resolves on a worker with an asymptotic bar, and the after-action card names Victory, Defeat
         or Draw, the winner, and opens the ACAR log as a battle report (see the document view below). Closing
         during the
         odds cancels the simulation; closing while resolving reopens the card with the result. The dead Swing
         battlefield commands (`SwingLobbyServices.battlefieldCommand`, `runAutoResolve`) and the Swing
         `VictoryConditionsDialog` are removed; the Swing auto-resolve dialogs stay for MekHQ. The lobby now opens
         no Swing dialog except Client Settings (`CommonSettingsDialog`, below) and the startup-failure message.
         Checks: `AutoResolveRunTest`, the smoke test's
         auto-resolve briefing. Live: `lobby+resolve` (with the odds; `+click=autoresolve-proceed,autoresolve-report`
         goes on through the battle and its report) and `lobby+resolve=quick` (without them).
       - Done: help documents and the battle report read a chapter at a time (`LobbyDocumentView` over the
         toolkit-free `HelpDocument`). A rail on the left lists the chapters, with Prev/Next and "n of m" in the
         footer; each chapter opens on its free text, then its topics as cards (two by two for a guide). Lists of
         short items read as tags, a command as a code chip. A guide's h2s are its chapters; its navigation, "Back to
         Top" links and layout pictures are dropped. The ACAR report becomes Summary, Starting Scenario Phase, one
         chapter per round and End of Combat: each phase is a card, each action an event with its team's color at
         its edge and its rolls and damage as indented details; the victory is a banner. The bot readme nag is a
         game card ("Know the bot before you fight it": Read the guide / Not now) instead of three plain lines.
         Fixed on the way: the report's `acar.short_range` key and its `&ensp;` indents. Checks: `HelpDocumentTest`,
         `MapSetupHelpTest` and the smoke test's document and nag. Live: `lobby+princesshelp` (with
         `+click=document-chapter-1`), `lobby+maphelp`, the auto-resolve report above.
       - Done: the Game Master's board damage editor is native. In a running game, Edit damage on a unit opens the
         lobby's damage card over the battle (`GpuBoardWindow.editDamage`, `LobbyNativeDialogs.gameMasterDamage`)
         with the in-play tools the Swing editor used to offer: edits commit through the server, temporary skill and
         target modifiers, ejection settings, equipment settings, a bot unit's forced withdrawal order, owner change,
         and Explode, Withdraw and Destroy (with eject crew), each confirmed. The toolkit-free `GameMasterUnitTools`
         builds the server commands. The Swing `UnitEditorDialog` stays only for MekHQ and MegaMekLab; the board no
         longer opens it, and its Game Master mode is removed, so these tools have one copy. Checks:
         `GameMasterUnitToolsTest`, `BattleDamageCardSmokeTest`. The SBF and Alpha Strike stats dialogs are gone (the
         lobby's are native, see below); nothing on the board opened them.
       - Still Swing from the lobby: Client Settings (the gear in the top bar opens `CommonSettingsDialog`, about
         4,900 lines; its port is several PRs).
       - Stays Swing: the startup-failure message falls back to a Swing dialog only when the OpenGL window never
         opened or there is no start screen to return to (MekHQ); when the start screen returns it is native.
       - Done: the battle menu's dialogs that have native lobby views open them over the battle
         (`GpuBattleTools`, which drives `GpuLobbyTools` through its `Surface`): Game Options (read-only, as the
         Swing dialog is once the game starts; Save still works), Player Settings, the Game Master's random
         reinforcements (the Force Generator; `Reinforcements` makes the units arrive next round, as the Swing
         random army does) and Help (the Readme and the skinning guide in `LobbyDocumentView`). In the lounge these
         menu items behave as before. `GameOptionsDialog`, `PlayerSettingsDialog`, `MMReadMeHelpDialog` and
         `HelpDialog` left `SWING_DIALOGS`. Checks: `ReinforcementsTest`.
       - Done: the Game Master's small editors and notices are native cards over the battle (`GpuBattleTools`, views
         in `LobbyGameMasterViews`, models in `megamek.client.lobby`), and their Swing dialogs are deleted:
         - Map note (`MapNoteForm`): its text and who reads it; hot keys are ignored while it shows.
         - The Game Master vote (`LobbyGameMaster`): the ballots, a voter's Yes/No and Send (`/allowGM`,
           `/denyGM`), and Withdraw for the requester (`/cancelGM`, also on closing). The open card is filled again
           on each poll update and closes when the poll ends. The appointment notice follows a passed vote.
         - Command form (`ClientCommandForm`): built from the command's arguments (kick, and the Game Master
           commands with the target hex) and confirmed before it sends the same chat command.
         - Player setup (`GameMasterPlayerSetup`): player, team and deployment zone, sent as before. Reinforce from
           file uses the unit file chooser; Reinforce from the generator opens the native Force Generator for that
           player (`GpuLobbyTools.randomArmy(player)`), so `RandomArmyDialog` left the allowlist too. The Swing
           class stays for the lounge.
         - Building (`BuildingEditForm`): structure, type, class, basement, CF, armor, height, fuel magnitude and
           the fluff image with a tileset preview; Apply, Remove and Restore send the same `BuildingEditSpec`.
         - Hex terrain brush (`HexBrush`, `GpuHexBrushPanel`): a panel beside the board, not a card. While it
           paints, board clicks paint hexes (one or seven), marked on the board, and the phase ignores them. Apply
           and Undo send the same `HexEditSpec`.
         - Checks: `MapNoteFormTest`, `ClientCommandFormTest`, `GameMasterPlayerSetupTest`, `BuildingEditFormTest`,
         `HexBrushTest`, `LobbyGameMasterTest`.
       - The board's remaining Swing dialogs, the `SWING_DIALOGS` allowlist (R6/U2), by size of the port:
         - Medium: the Nova network view (`NovaNetworkViewDialog`), Network information
           (`NetworkInformationDialog`) and the accessibility window (`AccessibilityDialog`).
         - Small: the cache progress (`UnitLoadingDialog`) behind File > Refresh and Rebuild Unit Cache.
         - Big: Client Settings (`CommonSettingsDialog`, several PRs; also the map editor's), and the map editor's
           About.
         - Developer only: the conditions editor behind the Tuning utility (`PlanetaryConditionsDialog`).
       - Done: the Game Master's reinforcements come from the lobby's Requisition, shown as a card over the battle
         (`GpuBattleRequisition`): from Reinforce from the Requisition in the Game Master menu, or from the player
         setup for that player. It offers the players `UnitRecipients` allows in game, refreshes as players and
         units change, and its units arrive next round as reinforcements (`Reinforcements.prepare`, now also in
         `LobbyCommands.addUnits`). Added units show as plain chips, since a sent reinforcement is not taken back
         from the card. Its Load list and Random army sources open the unit file chooser and the native Force
         Generator. The Swing `MegaMekUnitSelectorDialog` is deleted. Covered by `LobbyCommandsTest`
         and `LobbyRecipientSmokeTest`.
       - Done: Edit Bots is a native card over the battle (`LobbyEditBotsView`, from Game > Edit Bots). Each seat is
         a panel with its type chip and a segmented action bar: a ghost is kept or replaced with Princess (or CASPAR
         when it is on), defaulting to its saved bot; a local bot gets No action, Edit or Kick; a remote bot No
         action or Kick. Bot Settings opens the native bot setup (`LobbyBotSetupView`) over the card, and its OK
         sets the seat to Edit; a saved configuration can be restored. The toolkit-free `EditBotsForm` holds the
         choices and builds the result, which `ClientGUI.applyBotEdits` applies as the Swing dialog's OK did, so
         `EditBotsDialog` and `BotConfigDialog` left the allowlist. Both Swing classes stay for the lounge, the
         start screen and the Swing player settings. Covered by `EditBotsFormTest`.
       - Done: the medium group of the board's Swing dialogs.
         - Network information (View > Network Information) is a native card (`LobbyNetworkInfoView`). It shows the
           local address, the public address and the host, each hidden behind a reveal eye like a password, so a
           shared screen or stream doesn't show them; an address not found says so. The card opens at once, and the
           slow lookups (the public address asks a web service) run off the GL thread in the toolkit-free
           `NetworkInformationForm`, then fill the fields in place.
         - The Nova network view (View > Nova Networks) is a native card (`LobbyNovaNetworkView`).
           Your units and your allies' units are listed as panels, each with its ID, a Linked / Full / Unlinked chip
           and its partners; an ally's unit also names its commander. The toolkit-free `NovaNetworkForm` builds the
           list, and the Swing `NovaNetworkViewDialog`, kept for the lounge, now uses it too.
         - The accessibility window (`AccessibilityDialog`) is deleted, with its menu item, which was always
           disabled, and its messages. A screen reader cannot read a libGDX window, so accessibility needs its own
           work for libGDX (see the open list).
         - All three left the allowlist; the Swing `NetworkInformationDialog` stays for the lounge. Covered by
           `NetworkInformationFormTest`, `NovaNetworkFormTest`, `GpuSwingDialogGateTest` and
           `NetworkCardsSmokeTest`, and both cards were tried by hand in a game.
       - Done: About is a native card (`GpuAbout`). It opens from the map editor's and the map preview's Menu, from
         Help > About in a battle and from the lobby's system menu, and shows the name, the version and the same
         legal notice as the start screen's welcome: the open source callout, the rules, wiki and Discord links and
         the trademark fine print. The welcome and About share that notice (`SuiteLegalNotice`). About left the
         kept message boxes in `GpuBoardWindow`; the Swing `MMAboutDialog` stays for the lounge and the Legacy 2D
         preview. Covered by `GpuSwingDialogGateTest`,
         `StartWelcomeSmokeTest` and `GpuBoardWindowSmokeTest`, and it was tried by hand in the game.
       - The "Save First?" question when leaving a battle is native since #39.
       - Done: the portrait chooser is native (`LobbyPortraitView`). It shares its search, category tree and
         thumbnail grid with the camo chooser (`LobbyIconBrowser` over `IconCatalog`), so the next icon chooser
         only adds its own preview and footer. The Swing `PortraitChooserDialog` stays for the Swing pilot view.
       - Done: the advanced map search is folded into the map setup's board drawer. A compact filter bar under the
         search holds Tags and Folders drop-down checklists (popovers that scroll on their own, with a find field
         for a long list and Match all tags) and the board size (this size, or any size on a one-board map off
         space, with width and height ranges on a second row). Active tags and folders show as removable chips with
         Clear, and the faces count them, so the drawer never needs a second scrollbar. Automatic tags read as words
         ("Light forest", not "LightForest (Auto)") and merge with a manual twin. Any size lists the whole board
         library (`BoardClassifier`, read once off the Swing thread when Tags first opens) with each board's size;
         Place makes such a board the whole map at its own size, as the Swing dialog's OK did, and Add to stack
         refuses it. The lobby window's Swing branch is gone; the Swing
         `AdvancedSearchMapDialog` stays for the board window. Covered by `MapSetupFormTest`
         and `LobbyMapSetupSmokeTest`. The library is not re-read after the board editor saves a board.
       - Done: the map setup's help (the ? in Map setup) opens in the lobby's native document view, as Princess's
         help does (`GpuLobbyTools.helpDocument`). Its text is new, in `MapSetupHelp.html`,
         written for the libGDX map setup: the map type and size, the slots and the board drawer, stacks and
         surprise boards, each slot's controls, finding boards with the filter bar, saving and previewing. The old
         `MapAssemblyHelp.html` is deleted with the Swing `MapSetupDialog`. Covered by `MapSetupHelpTest`; probe
         `+maphelp`.
       - Done: Print list runs natively (`GpuLobbyTools.printList`). The lobby writes the player's units in force
         tree order (`LobbyFiles.writeUnitList`, shared with Save list) and starts MegaMekLab's print dialog through
         `MegaMekLabPrint`, which `ClientGUI.printList` now uses too. The chat says MegaMekLab is opening, and the
         forces menu shows "Printing in MegaMekLab…" (disabled) until MegaMekLab exits. When MegaMekLab cannot be
         found or run, a native notice says why and offers Open settings. With no path set, MegaMek looks for
         MegaMekLab.jar in its own folder, where the launcher installs the suite. Covered by `MegaMekLabPrintTest`
         and `LobbyTogglesSmokeTest`.
       - Done: the unit menu opens no Swing. Its commands run in the toolkit-free `LobbyUnitActions` (which
         replaces `SwingLobbyUnitActions`), with the windows behind a `LobbyUnitActions.Host`:
         - Bot facing is one card with two compasses, while moving and when stopped, each with Auto at its middle
           (`BotFacingForm`, `LobbyBotOrderViews`).
         - The lance role is a card with None, Convoy and Escort tabs; a convoy picks its exit edge, an escort its
           convoy and its places round it (Surround takes them all), and OK waits until an escort has one
           (`LanceRoleForm`).
         - Alpha Strike stats are element cards with stat tiles, PV and specials, sortable, with Copy cards, Copy
           stats, Print and Save (`AlphaStrikeStatsForm`, `LobbyStatsView`); SBF stats are formation cards with
           their units, Show elements, and Print with the sheet's header and value fonts (`SbfStatsForm`). Save
           goes through the system file dialog (`LobbyFiles.exportStats`).
         - The sprite export asks for the camo in the native camo chooser.
         The dead Swing classes are deleted: `SwingLobbyUnitActions`, `SwingLobbyPrompts` (the client's blocking
         prompts outside the lobby decline with a logged warning, `DecliningLobbyPrompts`), `ForceNameChooser`,
         `C3NetworkManagerDialog`, `LanceRoleDialog`, `BotFormationsMenuBuilder`, `ASStatsDialog`,
         `ASStatsTablePanel`, `SBFStatsDialog` and `SBFStatsTablePanel`; none of MekHQ or MegaMekLab used them.
         The readout gains an Alpha Strike page (the card over its conversion report) and a Factions page (era by
         era availability, from the toolkit-free `UnitAvailability` that the Swing `AvailabilityPanel` now uses
         too), and an open readout of the lobby's units reads them again when the lobby changes, on the same unit
         and page. Checks: `LobbyUnitActionsTest`, `LobbyBotOrderFormsTest`, `UnitAvailabilityTest`,
         `ReadoutPagesTest`, and the smoke tests' facing, lance role and stats cards.
       - Done: the Swing map setup is gone. `MapSetupDialog`, `MapListPopup` and `MapPreviewButton` are deleted, with
         the old 2D preview beside the 3D one; what the lobby still used from them (the 3D preview, its refresh and
         close, the board editor's saved-board settings) is in `LobbyBoardPreviews`. `SwingLobbyServices` is
         `LobbyServices`, so no lobby class is named after Swing. The lobby's 3D preview no longer offers Legacy 2D in its
         Renderer menu (file and start-screen previews still do), and the map size commands nothing called are gone. Unused map setup messages are dropped from every
         language. Checks: `LobbyBoardPreviewsTest`, `LobbyServicesTest`, `ClientGUIBoardLifecycleTest`.
       - A Swing modal that a dead client leaves open could still block the start screen; the routing above
         covers the questions found so far.
       - The settings check across the startup path, step 7 below.
       - Each Swing dialog the lobby stops using stays while MekHQ, MegaMekLab or the in-game screens still open it;
         retire it once its last user moves.
  7. A settings check across the startup path (the lobby's part is L14 in step 6).
- If the developers accept it, move hud-v3 onto the tokens and the new libGDX controls (including the `UiTheme`
  rename pass). Until then, hud-v3 code does not change.
