/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g2d.BitmapFont;
import com.badlogic.gdx.graphics.g2d.TextureRegion;
import com.badlogic.gdx.utils.Disposable;

/**
 * Named styles, fonts and artwork owned by a HUD theme. Names are local to a
 * resource type, so a button, its label and its background may share a name.
 */
public final class Skin implements Disposable {
    private final Map<Class<?>, Map<String, Object>> resources = new HashMap<>();

    public void add(String name, Object resource) {
        add(name, resource, resource.getClass());
    }

    public void add(String name, Object resource, Class<?> type) {
        resources.computeIfAbsent(type, key -> new LinkedHashMap<>()).put(name, type.cast(resource));
    }

    public boolean has(String name, Class<?> type) {
        return resources.getOrDefault(type, Map.of()).containsKey(name);
    }

    public <T> T get(Class<T> type) {
        return get("default", type);
    }

    public <T> T get(String name, Class<T> type) {
        Object value = resources.getOrDefault(type, Map.of()).get(name);
        if (value == null) {
            throw new IllegalArgumentException("Missing HUD " + type.getSimpleName() + " '" + name + "'");
        }
        return type.cast(value);
    }

    /** Only add() can populate this view, and checks each value against the type key. */
    @SuppressWarnings("unchecked")
    public <T> Map<String, T> getAll(Class<T> type) {
        return (Map<String, T>) Collections.unmodifiableMap(resources.getOrDefault(type, Map.of()));
    }

    public BitmapFont getFont(String name) {
        return get(name, BitmapFont.class);
    }

    public TextureRegion getRegion(String name) {
        if (!has(name, TextureRegion.class)) {
            add(name, new TextureRegion(get(name, Texture.class)));
        }
        return get(name, TextureRegion.class);
    }

    public Drawable getDrawable(String name) {
        if (!has(name, Drawable.class)) {
            add(name, new TextureRegionDrawable(getRegion(name)), Drawable.class);
        }
        return get(name, Drawable.class);
    }

    public Drawable newDrawable(String name) {
        return newDrawable(name, Color.WHITE);
    }

    public Drawable newDrawable(String name, Color tint) {
        return newDrawable(getDrawable(name), tint);
    }

    public Drawable newDrawable(Drawable source, Color tint) {
        if (source instanceof TextureRegionDrawable image) {
            return image.tint(tint);
        }
        if (source instanceof NinePatchDrawable panel) {
            return new NinePatchDrawable(panel, tint);
        }
        throw new IllegalArgumentException("Cannot tint " + source.getClass().getName());
    }

    @Override
    public void dispose() {
        Set<Disposable> released = Collections.newSetFromMap(new IdentityHashMap<>());
        for (var group : resources.values()) {
            for (Object value : group.values()) {
                if (value instanceof Disposable resource && released.add(resource)) {
                    resource.dispose();
                }
            }
        }
        resources.clear();
    }
}
