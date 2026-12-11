# ADR-0075: A position field in plugin settings: a schema mark, parsed by the coordinates service, picked from the map, with the terrain's height

- Status: **Accepted** (owner, AST A, 2026-12-10; proposed by the ACA the same day; the login-only height endpoint, ASU A), for M12. After the owner's ASE C (2026-12-10, in the MCA's session), and ASR A and ASS A (2026-12-10, in the ACA's session). The options are in `docs/architecture/m12-wall-history-layers.md`, Part D.
- Date: 2026-12-10
- Deciders: Owner (advised by the ACA)
- Extends: ADR-0007 (WGS84, longitude first), ADR-0039 (workspaces with their own maps), ADR-0070 (the terrain's sources and their order; the camera's vertical reference). Closes part of the plugin gap analysis' G9 (the settings form's field kinds).

## Context
The owner wants every position in a plugin's settings to be typed or pasted in any format the `coordinates` plugin reads (DD, DMS, UTM, MGRS), and picked from the map: its centre, the selected object's position, or a click (ASE C). It should be one general solution, not one per plugin.

Today:
- **positions are plain numbers:** `mavlink`'s `home` (`longitude`, `latitude`, `height` HAE) and `map-view-2d`'s `initialCenter` (`[longitude, latitude]`);
- **the form's kinds are closed:** `layer`, `colour` and `tls-credential`;
- **the Settings view has no map,** and each workspace has its own;
- **no height reaches the browser:** `terrain` has no web service, and the shell may use only the SDK's own service keys, since it knows no plugin by name.

## Decision
1. **The mark:** `x-emc2.kind: "position"` on one of two shapes:
   - an object of the numbers `longitude`, `latitude` and, optionally, `height`;
   - an array of two or three numbers, longitude first.

   Both shapes are in use, so no stored value changes. The ranges are the schema's; where it gives none, as for `initialCenter`, the field keeps longitude within −180 to 180 and latitude within −90 to 90. The annotation check refuses any other shape.
2. **The field** is drawn by the shell's settings form wherever the mark is, in a plugin's settings and in its links' settings:
   - **a text box** in the user's chosen format. Typed or pasted text is parsed by `emc2.coordinates`. Without a provider, the box takes decimal degrees, longitude first, and says so;
   - **under it,** the stored longitude and latitude in decimal degrees;
   - **"Map centre" and "Selected object":** from the map of the workspace the user last had open. An object's position is its point, or its geometry's centre; none or several selected is said;
   - **"Pick on map"** (point 3);
   - **the height** where the shape has one (point 4).

   It stores numbers, longitude first (ADR-0007). ECore checks them by the schema as now, so the server's settings are unchanged.
3. **Pick on map** (ASR A):
   - the shell switches to the workspace the user last had open, with a bar "Click the position for ‹field›. Esc cancels", and calls that map's `pickPoint()`;
   - it returns to Settings with the unsaved form kept and the field filled;
   - without `emc2.map-view` the three map buttons are hidden. With no workspace opened since the start, they say so.
4. **The height** (ASS A):
   - **the service:** a new SDK web service key, `emc2.heights`, with `heightAt(positions)`. It answers metres per position, or none where there is no data;
   - **its provider** is `terrain`'s web part, through a new endpoint. The endpoint answers from all of `terrain`'s sources in ADR-0070's order, and takes at most 64 points a request;
   - **the endpoint needs a login only,** not `plugin.terrain.use` as `terrain`'s other endpoints do. Decided by the owner (ASU A, 2026-12-10), as the ACA proposed: heights carry no labels, a lookup is cheap, and an admin filling settings may lack `plugin.terrain.use`. Its WMS fetches still go only to the host in `terrain`'s settings (ADR-0030). The SRA checks what any logged-in user can make it fetch;
   - **"Height from the terrain":** a check box, on by default where the service answers. While it is on, a new position fills the height, and a typed height turns it off;
   - **without data or a provider,** the height is typed, and the field says why;
   - **the datum:** the terrain's height is taken as given, as HAE, as `fmv`'s camera takes it (ADR-0070 point 9). So a vehicle at the terrain's height stands on the ground the camera draws. A geoid conversion would be a later CR.
5. **Plugins' own fields and panels** are unchanged. A position component in the web SDK for them is not in M12.
6. **The first users:** `mavlink`'s `home` and `map-view-2d`'s `initialCenter` get the mark; `terrain` provides `emc2.heights`.

## Alternatives considered
- **A small map inside the field** (ASR B): a second map instance, while `map-view-2d` draws only into the Map Pane. A few days more for the PDA, the CDA and PCA-map-view-2d.
- **No SDK key, as ARR B chose for the server:** ADR-0071 turned down typed SDK services such as `emc2.heights` between plugins' server parts. This key is in the browser, for the shell, which can use no plugin's own key. On the server, `terrain.heights` stays the way to the heights.
- **The heights through `terrain`'s own web service key:** the shell cannot know a plugin's name. An SDK key keeps any height provider possible.
- **A geoid conversion** (ASS B): more exact, but it needs a geoid dataset to ship, through its own CR. The camera's ground would differ from it until `fmv` converts too.
- **One new shape for every position** (an object only): every stored array would need a migration.
- **A field each plugin draws:** the owner asked for one general solution.

## Consequences
- **PDA:** in the second CR for 1.14.0:
  - the `position` kind, its shapes and its check;
  - the service key `emc2.heights` and its interface;
  - the briefs for `mavlink`, `map-view-2d` and `terrain`.
- **CDA:** the field in the shell's settings form, with unit tests of parse and format at a point where latitude ≠ longitude:
  - parsing and formatting through `emc2.coordinates`;
  - the two map buttons and "Pick on map", going to the last workspace and back with the form kept;
  - the height and its check box.
- **PCA-terrain:** `emc2.heights` from its web part and its endpoint.
- **PCA-mavlink** and **PCA-map-view-2d:** the mark on their positions.
- **ITA:**
  - MGRS, DMS and UTM typed into `mavlink`'s home, at a point where latitude ≠ longitude;
  - the map's centre, the selected object and a pick;
  - the height from the Sundsvall DTED, and typed without `terrain`.
- **UDA:** the field in the Administrators Manual.
- **ACA:** the gap analysis' G9 row, when this is accepted.
