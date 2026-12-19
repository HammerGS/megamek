/*
 * Copyright (C) 2026 The MegaMek Team. All Rights Reserved.
 *
 * This file is part of MegaMek.
 *
 * MegaMek is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License (GPL),
 * version 3 or (at your option) any later version,
 * as published by the Free Software Foundation.
 *
 * MegaMek is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty
 * of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * A copy of the GPL should have been included with this project;
 * if not, see <https://www.gnu.org/licenses/>.
 *
 * NOTICE: The MegaMek organization is a non-profit group of volunteers
 * creating free software for the BattleTech community.
 *
 * MechWarrior, BattleMech, `Mech and AeroTech are registered trademarks
 * of The Topps Company, Inc. All Rights Reserved.
 *
 * Catalyst Game Labs and the Catalyst Game Labs logo are trademarks of
 * InMediaRes Productions, LLC.
 *
 * MechWarrior Copyright Microsoft Corporation. MegaMek was created under
 * Microsoft's "Game Content Usage Rules"
 * <https://www.xbox.com/en-US/developers/rules> and it is not endorsed by or
 * affiliated with Microsoft.
 */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.function.BiConsumer;

import com.badlogic.gdx.scenes.scene2d.ui.Label;
import com.badlogic.gdx.scenes.scene2d.ui.Table;
import megamek.client.ui.Messages;
import megamek.client.ui.gdx.UiButton;
import megamek.client.ui.gdx.UiDialog;
import megamek.client.ui.gdx.UiKit;
import megamek.client.ui.gdx.UiSelect;
import megamek.client.ui.gdx.UiTextField;
import megamek.common.scenario.ScenarioSummary;
import megamek.logging.MMLogger;

/**
 * The server's scenarios in the lobby, browsed as on the start screen's scenario page: a search, a group choice and
 * one row per scenario. A row opens its briefing (title, group and description) with Start and Back; Start asks for
 * the server password first when the server needs it from this player. Opened from the lobby menu's Start Scenario
 * on Server, on a dedicated server only.
 */
final class LobbyServerScenarioView {
    private static final MMLogger LOGGER = MMLogger.create(LobbyServerScenarioView.class);

    private final UiKit kit;
    private final UiDialog dialog;
    private final List<ScenarioSummary> catalog;
    private final boolean passwordNeeded;
    private final float bodyWidth;
    private final BiConsumer<String, String> start;
    private final Runnable close;
    private String query = "";
    private int groupIndex;

    /**
     * @param scenarios      the server's scenarios, each with its path below the server's scenarios folder
     * @param passwordNeeded whether this player must give the server password to start one
     * @param bodyWidth      the width of the dialog's body, for wrapping the description
     * @param start          runs with the chosen scenario's path and the typed password (empty when none was asked)
     * @param close          closes the dialog
     */
    LobbyServerScenarioView(UiKit kit, UiDialog dialog, List<ScenarioSummary> scenarios, boolean passwordNeeded,
          float bodyWidth, BiConsumer<String, String> start, Runnable close) {
        this.kit = kit;
        this.dialog = dialog;
        this.catalog = sorted(scenarios);
        this.passwordNeeded = passwordNeeded;
        this.bodyWidth = bodyWidth;
        this.start = start;
        this.close = close;
        showBrowser();
    }

    /** The search, the group choice and the rows, as the start screen's scenario page. */
    private void showBrowser() {
        Table body = dialog.body();
        body.clearChildren();
        dialog.clearFooter();
        body.top().left();
        if (catalog.isEmpty()) {
            body.add(note(Messages.getString("ScenarioChooser.serverNone"))).growX().left();
            dialog.secondary(Messages.getString("StartScreen.back"), close);
            return;
        }
        Table rows = new Table();
        rows.top().left();
        rows.defaults().growX().left();
        UiKit.TokenSearch search = kit.tokenSearch(Messages.getString("StartScreen.searchScenarios"), false);
        UiTextField searchInput = search.field;
        searchInput.setText(query);
        UiKit.onChange(searchInput, () -> {
            query = searchInput.getText();
            fillRows(rows);
        });
        Table filters = new Table();
        filters.left().top();
        filters.add(search).growX().minWidth(0);
        List<String> groups = groups(catalog);
        if (groups.size() > 1) {
            List<String> names = new ArrayList<>();
            names.add(Messages.getString("StartScreen.allScenarios"));
            for (String group : groups) {
                names.add(StartScenarioPage.groupName(group));
            }
            UiSelect groupSelect = kit.tokenSelect(false, names.toArray(String[]::new));
            groupIndex = Math.min(groupIndex, names.size() - 1);
            groupSelect.select(groupIndex);
            UiKit.onChange(groupSelect, () -> {
                groupIndex = groupSelect.getSelectedIndex();
                fillRows(rows);
            });
            filters.add(groupSelect).width(GpuStartScreen.ROLE_WIDTH + 30).padLeft(8);
        } else {
            groupIndex = 0;
        }
        body.add(filters).growX().row();
        body.add(rows).growX().padTop(8).row();
        fillRows(rows);
        dialog.secondary(Messages.getString("Cancel"), close);
    }

    /** The scenarios of the chosen group, or all of them, that answer the search. */
    private void fillRows(Table rows) {
        rows.clearChildren();
        List<String> groups = groups(catalog);
        String group = (groupIndex == 0) ? null : groups.get(groupIndex - 1);
        for (ScenarioSummary scenario : catalog) {
            String scenarioGroup = group(scenario.fileName());
            if (((group != null) && !group.equals(scenarioGroup)) || !matches(scenario, query)) {
                continue;
            }
            String about = ((group == null) && (groups.size() > 1)) ? StartScenarioPage.groupName(scenarioGroup) : null;
            UiButton row = kit.button("button-quiet", null, name(scenario), about);
            GpuStartScreen.leftAligned(row);
            UiKit.onChange(row, () -> showBriefing(scenario));
            rows.add(row).row();
        }
        if (!rows.hasChildren()) {
            rows.add(note(Messages.getString("StartScreen.noMatches"))).pad(8);
        }
    }

    /** One scenario's title, group and description, with Start (and the password box when needed) and Back. */
    private void showBriefing(ScenarioSummary scenario) {
        Table body = dialog.body();
        body.clearChildren();
        dialog.clearFooter();
        body.top().left();
        body.add(kit.typeLabel(name(scenario), "title", "text.primary")).growX().left().row();
        body.add(kit.typeLabel(StartScenarioPage.groupName(group(scenario.fileName())), "body", "text.muted"))
              .growX().left().row();
        if (!scenario.description().isBlank()) {
            Label description = kit.typeLabel(scenario.description().trim(), "body", "text.secondary");
            description.setWrap(true);
            body.add(description).width(bodyWidth).left().padTop(8).row();
        }
        UiTextField password = null;
        if (passwordNeeded) {
            body.add(kit.typeLabel(Messages.getString("ScenarioChooser.serverPassword"), "body", "text.primary"))
                  .left().padTop(12).row();
            password = kit.password(false);
            kit.tip(password, true).getActor().setText(Messages.getString("ScenarioChooser.serverPassword.tooltip"));
            body.add(password).growX().left().row();
        }
        UiTextField typed = password;
        dialog.primary(Messages.getString("StartScreen.startScenario"), () -> {
            String text = (typed == null) ? "" : typed.getText().trim();
            LOGGER.debug("[ScenarioList] starting {} on the server", scenario.fileName());
            close.run();
            start.accept(scenario.fileName(), text);
        });
        dialog.secondary(Messages.getString("StartScreen.back"), this::showBrowser);
    }

    private Label note(String text) {
        Label label = kit.typeLabel(text, "body", "text.muted");
        label.setWrap(true);
        return label;
    }

    /**
     * @param scenarioPath the scenario's path below the server's scenarios folder
     * @param password     the server password, or an empty text when none is needed
     *
     * @return the chat command that starts the scenario on the server
     */
    static String loadCommand(String scenarioPath, String password) {
        return "/loadScenario " + scenarioPath + (password.isEmpty() ? "" : " " + password);
    }

    /** A scenario's title, or its file name when it has none. */
    static String name(ScenarioSummary scenario) {
        if (!scenario.name().isBlank()) {
            return scenario.name().trim();
        }
        String path = scenario.fileName();
        return path.substring(path.lastIndexOf('/') + 1);
    }

    /**
     * The first folder of a path below the server's scenarios folder ({@code Kell Hounds} for
     * {@code Kell Hounds/Boom/LoweringTheBoom.mms}), or blank for a scenario directly in it.
     */
    static String group(String relativePath) {
        int firstSlash = relativePath.indexOf('/');
        return (firstSlash > 0) ? relativePath.substring(0, firstSlash) : "";
    }

    /** The scenarios in the start screen's order: the ungrouped ones first, then by group and name. */
    static List<ScenarioSummary> sorted(List<ScenarioSummary> scenarios) {
        List<ScenarioSummary> sorted = new ArrayList<>(scenarios);
        sorted.sort(Comparator.comparing((ScenarioSummary scenario) -> !group(scenario.fileName()).isBlank())
              .thenComparing(scenario -> group(scenario.fileName()), String.CASE_INSENSITIVE_ORDER)
              .thenComparing(LobbyServerScenarioView::name, String.CASE_INSENSITIVE_ORDER));
        return sorted;
    }

    /** The groups of the sorted scenarios, in their order, without repeats. */
    static List<String> groups(List<ScenarioSummary> scenarios) {
        List<String> groups = new ArrayList<>();
        for (ScenarioSummary scenario : scenarios) {
            String group = group(scenario.fileName());
            if (!groups.contains(group)) {
                groups.add(group);
            }
        }
        return groups;
    }

    /** Whether every word of {@code query} is in the scenario's name or group, whatever the case. */
    static boolean matches(ScenarioSummary scenario, String query) {
        String text = (name(scenario) + ' ' + group(scenario.fileName())).toLowerCase(Locale.ROOT);
        for (String word : query.toLowerCase(Locale.ROOT).trim().split("\\s+")) {
            if (!word.isEmpty() && !text.contains(word)) {
                return false;
            }
        }
        return true;
    }
}
