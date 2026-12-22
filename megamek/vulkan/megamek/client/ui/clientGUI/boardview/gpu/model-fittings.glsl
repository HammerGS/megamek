// The model kit stores the original orthographic view coordinates. Keep the scanned finish and
// its mapped normal continuous underneath the cut lines, paint slots and glazing in those views.
float panelBand(float p, float low, float high, float aa) {
    return smoothstep(low - aa, low + aa, p) - smoothstep(high - aa, high + aa, p);
}

float panelBox(vec2 p, vec4 rect, float aa) {
    return panelBand(p.x, rect.x, rect.z, aa) * panelBand(p.y, rect.y, rect.w, aa);
}

#ifdef ROAD_PASS
// Reconstruct the guide rails from the unwrapped road phase, shared by straight and curved decks.
float colonySlab(vec3 spec, vec2 uv, float aa, inout vec3 base) {
    vec2 p = abs(fract(uv) - .5);
    float edge = .5 - p.x;
    float rim = 1.0 - smoothstep(spec.x - aa, spec.x + aa, edge);
    float square = max(p.x, p.y);
    float joint = panelBand(square, spec.y - .008, spec.y + .008, aa)
          + panelBand(p.y, .492, .508, aa) + panelBand(edge, spec.x + .021, spec.x + .028, aa);
    float cross = panelBand(p.x - p.y, -.018, .018, aa) * (1.0 - smoothstep(spec.y - aa, spec.y + aa, square));
    base *= max(.13, 1.0 - .46 * rim - .63 * min(joint, 1.0) - .36 * cross);
    return panelBox(vec2(edge, p.y), vec4(spec.z - .012, .324, spec.z + .012, .347), aa);
}
#else
float safetyBands(float run, float aa) {
    return smoothstep(-aa, aa, abs(fract(run) - .5) - .25);
}

vec4 paintedCar(vec2 uv, vec3 roof, float aa, vec3 metal) {
    // The front of the car is at the left of both the elevation and plan.
    bool end = uv.x > .70, lower = uv.y > .44;
    vec2 p = (uv - vec2(end ? .70 : 0.0, lower ? .44 : 0.0)) / vec2(end ? .30 : .70, lower ? .56 : .44);
    float glass, rubber, lamp, chrome;
    bool rear = lower;
    if (end) {
        float edge = abs(p.x - .5);
        glass = panelBox(vec2(edge + .21 * (.34 - p.y), p.y), vec4(-1, .065, .43, .31), aa);
        rubber = panelBand(p.y, .714, .797, aa);
        if (!rear) { rubber += panelBox(vec2(edge, p.y), vec4(-1, .499, .213, .649), aa); }
        lamp = panelBox(vec2(edge, p.y), vec4(.273, .478, .472, .609), aa);
        chrome = panelBox(vec2(edge, p.y), vec4(-1, .638, .126, .726), aa);
    } else if (lower) {
        float edge = abs(p.y - .5);
        float x = p.x - sign(.5 - p.x) * edge * edge * .11;
        glass = max(panelBand(x, roof.x, roof.y, aa), panelBand(x, roof.z, min(.968, roof.z + .129), aa))
              * panelBand(edge, -1.0, .412, aa);
        glass = max(glass, panelBox(vec2(p.x, edge), vec4(roof.x + .017, .365, roof.z, .407), aa));
        rubber = panelBand(edge, .409, .424, aa) * panelBand(p.x, roof.x, roof.z, aa);
        lamp = panelBand(edge, .299, .456, aa) * (1.0 - panelBand(p.x, .061, .94, aa));
        rear = p.x > .5;
        chrome = 0.0;
    } else {
        float post = roof.y + .132;
        float belt = roof.x < .18 ? .383 : .312;
        float slope = clamp((belt - p.y) / (belt - .067), 0.0, 1.0);
        float start = mix(roof.x, roof.y, slope);
        glass = panelBox(p, vec4(start, .066, roof.z + .076 * (1.0 - slope), belt), aa)
              * (1.0 - panelBand(p.x, post - .013, post + .013, aa));
        rubber = panelBand(p.y, .732, .792, aa);
        metal *= 1.0 - .58 * (panelBand(p.x, post - .004, post + .004, aa)
              + panelBand(p.x, roof.z - .004, roof.z + .004, aa)) * panelBand(p.y, .405, .745, aa);
        lamp = (1.0 - panelBand(p.x, .076, .925, aa)) * panelBand(p.y, .456, .582, aa);
        rear = p.x > .5;
        chrome = (panelBand(p.x, post - .074, post - .021, aa) + panelBand(p.x, roof.z - .075, roof.z - .026, aa))
              * panelBand(p.y, .478, .501, aa);
    }
    vec3 pane = vec3(.031, .057, .085) * (.69 + p.y);
    pane += vec3(.058, .079, .102) * panelBand(p.y + .65 * p.x, .48, .704, aa + .022);
    vec3 body = mix(metal, pane, glass);
    body = mix(body, vec3(.011), min(rubber, 1.0));
    body = mix(body, vec3(.51), chrome);
    body = mix(body, rear ? vec3(.54, .013, .003) : vec3(.84, .88, .9), lamp);
    // Alpha is the paint slot here. All four body shells are opaque.
    return vec4(body, 1.0 - clamp(glass + rubber + lamp + chrome, 0.0, 1.0));
}

vec3 wheelFace(vec2 p, vec3 hub, float aa, vec3 steel) {
    float r = length(p);
    float run = hub.y * atan(p.y, p.x) * .15915494;
    float disk = r / hub.x;
    float bolt = length(vec2(disk - .42, (fract(run) - .5) * .41));
    vec3 alloy = steel * (.72 + .28 * panelBand(disk, .86, .97, aa));
    if (hub.y <= 6.0) {
        float spokes = panelBand(fract(run), .28, .72, aa);
        alloy *= 1.0 - .93 * panelBand(disk, .26, .85, aa) * (1.0 - spokes);
    } else {
        alloy *= .6 + .4 * panelBand(disk, -.2, .58, aa);
    }
    alloy *= 1.0 - .55 * panelBand(bolt, -.2, .068, aa) - .38 * panelBand(disk, .23, .28, aa);
    vec3 rubber = (steel * hub.z + .006) * (.51 + .49 * panelBand(r, hub.x + .052, .94, aa));
    rubber *= 1.0 - .45 * panelBand(r, .875, 1.1, aa) * safetyBands(run * 6.0 + r, aa * 4.0);
    return mix(alloy, rubber, smoothstep(hub.x - aa, hub.x + aa, r));
}

vec3 machinery(int kind, vec2 uv, vec3 cab, float aa, vec3 steel) {
    // Blade, lattice crane, gantry, stacker and yard tractor. These are the view splits in build.py.
    const vec2 split[5] = vec2[5](vec2(.68, .50), vec2(.78, .52), vec2(.70, .63), vec2(.71, .56), vec2(.75, .50));
    vec2 seam = split[kind - 4];
    bool end = uv.x >= seam.x, lower = uv.y >= seam.y;
    vec2 p = (uv - vec2(end ? seam.x : 0.0, lower ? seam.y : 0.0))
          / vec2(end ? 1.0 - seam.x : seam.x, lower ? 1.0 - seam.y : seam.y);
    vec3 dark = steel * vec3(.058, .092, .21) + .012;
    float glass = 0.0, trim = 0.0, stripe = 0.0;
    if (!lower && !end) {
        glass = panelBox(p, vec4(cab.x, cab.z * .34, cab.y, cab.z), aa);
        if (kind == 4 || kind == 8) {
            trim = panelBand(p.y, .645, 1.0, aa);
            if (kind == 4) { trim *= panelBand(p.x, .215, .812, aa); }
        }
        if (kind == 7) { stripe = panelBox(p, vec4(.91, .643, 1.0, .824), aa); }
    } else if (end) {
        if (!lower) {
            float centre = kind == 5 || kind == 6 ? .22 : .5;
            float width = kind == 6 ? .12 : .26;
            glass = panelBox(p, vec4(centre - width, cab.z * .33, centre + width, cab.z), aa);
        }
        if (kind == 7 && lower) { stripe = panelBand(p.y, .66, .86, aa); }
        if (kind == 8) { trim = panelBand(p.y, .49, .815, aa) * panelBand(p.x, .17, .83, aa); }
    }
    if (kind == 8 && !end) { trim = max(trim, smoothstep(.306 - aa, .306 + aa, p.x)); }
    steel = mix(steel, dark, max(trim, stripe * safetyBands((p.x + p.y * .365) * 7.0, aa * 7.0)));
    return mix(steel, vec3(.021, .043, .062) * (.78 + p.y), glass);
}

vec4 fittedFinish(vec4 spec, vec2 uv, float aa, vec4 base) {
    int kind = int(spec.x);
    if (kind == 1) { return paintedCar(uv, spec.yzw, aa, base.rgb); }
    if (kind == 2) { base.rgb = wheelFace(2.0 * uv - 1.0, spec.yzw, aa, base.rgb); }
    if (kind >= 4 && kind <= 8) { base.rgb = machinery(kind, uv, spec.yzw, aa, base.rgb); }
    if (kind == 9) {
        float edge = panelBand(uv.y, 0.0, .4 * spec.y, aa) + panelBand(uv.y, .40, .65, aa);
        vec3 stripe = mix(vec3(.011), vec3(.85, .42, .024), safetyBands((uv.x + uv.y * .41) * spec.z, aa * spec.z));
        base.rgb = mix(base.rgb, stripe * (.57 + base.r), edge);
    }
    if (kind == 10) {
        float ribs = uv.x < .34 ? spec.y : spec.z;
        base.rgb *= .72 + .28 * safetyBands(uv.x * ribs / .34, aa * ribs);
    }
    return base;
}

vec3 impeller(vec3 steel, vec2 p, vec3 shape, float aa) {
    float r = length(p);
    float turn = atan(p.y, p.x) * .15915494;
    float blade = fract((turn + .114 * r) * shape.x);
    float fin = panelBand(blade, .116, .865, aa * 2.0);
    float recess = panelBand(r, shape.y, shape.z, aa);
    vec3 fan = mix(steel, steel * (.086 + fin * (.28 + .87 * blade)), recess);
    fan *= 1.0 - .68 * (panelBand(r, shape.z, shape.z + .05, aa) + panelBand(r, shape.y - .05, shape.y, aa));
    float rivet = length(abs(p) - .884);
    return fan * (1.0 - .75 * panelBand(rivet, .035, .058, aa));
}

// Pipe cladding and service panels share their UV layout across the three plant kit meshes.
vec3 plantPanels(int kind, vec2 p, vec3 spec, float aa, vec3 metal) {
    vec2 bay = abs(fract(p * spec.x) - .5);
    float joint = smoothstep(.469 - aa * spec.x, .469 + aa * spec.x, max(bay.x, bay.y));
    vec3 oxide = vec3(.78, .102, .055);
    vec3 ivory = vec3(1.0, .927, .799);
    vec3 soot = vec3(.249, .242, .237);
    vec3 coat;
    if (kind == 12) {
        coat = p.x < spec.y ? oxide : p.x < 2.0 * spec.y ? ivory : soot;
    } else if (kind == 13) {
        float bands = max(panelBox(p, vec4(.028, .073, .243, .073 + spec.y), aa),
              panelBox(p, vec4(.632, .113, .886, .113 + spec.y), aa));
        bands = max(bands, panelBox(p, vec4(.436, .33, .572, .547), aa));
        coat = mix(vec3(.64, .62, .605), oxide, bands);
    } else if (kind == 14) {
        float ports = max(panelBox(p, vec4(.799, .455, .835, .455 + spec.y), aa),
              panelBox(p, vec4(.934, 0.0, 1.0, .115), aa));
        coat = mix(ivory, vec3(4.65, 1.54, .057), ports);
    } else if (kind == 15) {
        float hazard = panelBox(p, vec4(.542, .283, .542 + spec.y, .358), aa);
        coat = mix(ivory, vec3(2.54, 1.23, .095), safetyBands((p.x + p.y) * 21.0, aa * 18.0) * hazard);
    } else if (kind == 16) {
        float stripe = panelBand(p.y, .42, .42 + spec.y, aa);
        coat = p.x < .69 ? vec3(.42) : mix(ivory, oxide, stripe);
    } else if (kind == 17) {
        float flute = fract(p.x * spec.x);
        coat = mix(ivory, soot, max(panelBox(p, vec4(.252, .468, .591, .605), aa),
              panelBand(flute, .0, spec.y, aa * spec.x) * .54));
    } else {
        float stripe = panelBand(p.x, .447, .447 + spec.y, aa) * panelBand(p.y, .253, .558, aa);
        stripe = max(stripe, panelBand(p.y, .742, .742 + .36 * spec.y, aa) * panelBand(p.x, .104, .493, aa));
        float tank = max(panelBox(p, vec4(.113, .105, .512, .973), aa), panelBox(p, vec4(.55, .258, .861, .958), aa));
        coat = mix(mix(soot, ivory, tank), oxide, stripe);
    }
    return metal * coat * (1.0 - joint * spec.z);
}

// The crate's paint slot stores a ratio to the original olive. Door plates, hinges
// and exposed metal stay independent of it. Coordinates follow the model's 512-unit unwrap.
vec4 crateFinish(vec3 metal, vec2 uv, vec3 pitch, float aa) {
    vec2 p = uv * 512.0;
    float edge = aa * 512.0;
    float roof = panelBox(p, vec4(1, 252, 146, 511), edge);
    float side = panelBox(p, vec4(148, 259, 356, 511), edge);
    float rear = panelBox(p, vec4(148, 120, 251, 258), edge);
    float doors = panelBox(p, vec4(1, 147, 70, 250), edge) + panelBox(p, vec4(253, 154, 322, 258), edge);
    float panel = clamp(roof + side + rear + doors, 0.0, 1.0);
    float rib = mix(p.y, p.x, doors) / pitch.x;
    float groove = panelBand(fract(rib), .28, .48, edge / pitch.x);
    float fold = panelBand(fract(rib), .5, .58, edge / pitch.x);
    float bare = 1.0 - smoothstep(.16, .49, metal.g);
    float paint = mix(.4, .96, panel) * (1.0 - bare);
    vec3 olive = vec3(.147, .156, .060) * mix(.34, 1.0, panel);
    vec3 colour = metal * mix(olive, vec3(.29, .16, .105), bare);
    colour *= 1.0 + panel * pitch.y * (.57 * fold - groove);
    float plate = panelBox(p, vec4(25, 202, 47, 239), edge)
          + panelBox(p, vec4(277, 210, 299, 247), edge)
          + panelBox(p, vec4(224, 284, 244, 333), edge)
          + panelBox(p, vec4(329, 439, 349, 489), edge);
    float diagonal = safetyBands((p.x + mix(p.y, -p.y, side)) / 28.0, edge / 14.0);
    vec3 marking = mix(vec3(.023), vec3(1.13, .59, .027), diagonal);
    return vec4(mix(colour, metal * marking, plate), paint * (1.0 - plate));
}

// Return the lit fraction of this footprint. Material energy, daylight and author overrides
// still run through the common lamp code. The window mask is independent of the paint slot.
float installation(vec4 spec, vec2 uv, float aa, inout vec4 base) {
    int kind = int(spec.x);
    if (kind == 11) { base.rgb = impeller(base.rgb, uv * 2.0 - 1.0, spec.yzw, aa); }
    if (kind == 25) { base = crateFinish(base.rgb, uv, spec.yzw, aa); }
    if (kind >= 12 && kind <= 18) { base.rgb = plantPanels(kind, uv, spec.yzw, aa, base.rgb); }
    if (kind == 19) {
        float p = fract(uv.x * spec.y);
        float bed = panelBand(p, spec.w, 1.0 - spec.z, aa * spec.y);
        float rail = panelBand(p, 1.0 - spec.z, 1.0 - spec.z + spec.w, aa * spec.y);
        float grate = safetyBands(uv.y * 48.0, aa * 48.0);
        base.rgb = mix(vec3(.054 + .04 * grate + .32 * rail), base.rgb, bed);
        return bed;
    }
    if (kind == 20) {
        vec2 pane = abs(fract(uv * spec.y) - .5);
        float glass = 1.0 - smoothstep(.5 - spec.z - aa, .5 - spec.z + aa, max(pane.x, pane.y));
        float bolt = length(pane - (.5 - spec.z * .52));
        vec3 frame = vec3(.111 + .158 * (1.0 - smoothstep(spec.w - aa, spec.w + aa, bolt)));
        base.rgb = mix(frame, base.rgb, glass);
        return glass;
    }
    if (kind == 21) {
        vec2 p = fract(uv * vec2(spec.y, 2.0));
        float lane = base.a;
        float window = panelBox(p, vec4(.112, 2.0 * spec.w - .063, .89, 2.0 * spec.w + .063), aa * 2.0);
        float rib = safetyBands(p.x * 4.0, aa * 12.0);
        base.rgb *= 1.0 - lane * rib * .41 - .49 * window;
        return window * (1.0 - step(.5, uv.y));
    }
    if (kind == 23 || kind == 24) {
        // The jet and pool belong to separate meshes. Weather the stone around their measured opening.
        float d = length(uv - spec.yz) - spec.w;
        float edge = 1.0 - smoothstep(.0, .133, d);
        vec3 mineral = kind == 23 ? vec3(1.26, .976, .634) : vec3(1.61, .70, .32);
        base.rgb *= mix(vec3(1.0), mineral, edge) * (.54 + .46 * smoothstep(-.02, .028, d));
    }
    return 1.0;
}
#endif
