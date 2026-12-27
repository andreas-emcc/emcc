# Settings

Settings is for administrators. It is the second tab from the right in the top bar. Only users with the permission to administer settings see it. In the no-login mode everyone has every permission, so everyone sees it.

![The Settings tab](images/settings-overview.png "The Settings tab: the filter and the list of categories on the left, the chosen category on the right.")

The list on the left names the categories. They stand under six headings: **Data Links**, **GeoMetoc**, **Map and Symbols**, **Drawing**, **Simulation** and **General**. A plugin names its heading itself. Under each heading the categories are in alphabetical order, and a heading with no category is left out. The last heading, General, starts with the five general categories, **General**, **Display**, **Data types**, **Layers** and **Labeling**, and has the plugins that have no other heading. Click a category to see its settings on the right. Settings opens on General.

Above the list is the field **Find a setting**. Write a part of a category's name, for example `map`, and the list shows only the categories that have it in their name. It filters the names of the categories, not the settings inside them. With a category chosen, the arrow keys, Home and End move to the next, the previous, the first and the last category.

## How settings work

- **Settings are for everyone.** A change affects every user of this emcc. Do not put secrets or passwords in them.
- **A change applies at once.** There is no need to reload. A plugin gets the new values as soon as you save.
- **The server checks the values.** When you save, the server checks them. If a value is not allowed, a message at the field says why, and nothing is saved.
- **One Save for each page.** The foot of a page stays in view at the bottom, however far you scroll. It has **Save** on the right, **Discard** beside it, and on the left the number of changes that you have not saved. Save and Discard are off while there is nothing to save. **Discard** goes back to what is saved.
- **Unsaved changes are marked.** A category that has changes you have not saved has a number in the list: how many. You can go to another category and come back. The changes wait in the page until you save or discard them.
- **The state of the plugin.** While a plugin's server part is **not OK**, or is switched off, its page starts, under the heading, with the state that the [Monitor](06-00-monitor.md) shows: a chip, for example **Degraded**, and the reason. Nothing is shown while the plugin is OK. It is a help when a setting is the cause, for example a height folder that cannot be read. The line is read again every two seconds while the page is shown, so it goes when you have put it right. Every user who opens the page sees it, though the Monitor itself is for administrators.

![The state of a plugin at the top of its page](images/settings-plugin-state.png "The Terrain page with the folder set to a folder that does not exist: Degraded, and why.")

- **A list of links is saved link by link.** See "Lists of links" below.
- **Defaults.** Under each field a short line says what it does, its limits and its default. A small **i** at the end of the line opens a longer text. A star after the name, as in **Name\***, means that the field is required. A setting that you leave empty, or that says "Not set", uses its default.
- **Groups.** The fields of a page are grouped under headings, for example Connection, Picture and Classification. The arrow at a heading folds the group or opens it. A group named **Advanced** is folded at first. It holds settings that you seldom need to change, and its line says how many settings it holds and that they are all at their defaults.
- **A setting that may be missing.** Some settings, for example a **Security label**, are only in force when you set them. Until then the page says that the plugin's default applies and offers a button, for example **Set Security label**. Click it to get the fields. The button **Use the default**, at the foot of such a group, takes the setting away again, so that the default applies. It is at the foot of the group, and the Set button that replaces it is named for the group, for example **Set Security label**.
- **What a missing setting gives.** A field that is not set, because its group was taken away with **Use the default** or was never set, gives the plugin and every browser the default that the field has in the plugin's description of its settings. A field that has no default of its own stays missing, and so does everything inside a group that has none. A field that its form hides gets no default. The page and the export show what is stored, so a default does not appear there as a value. *How it was tried.* In the M11 release candidate, GMTI's Detection fade was taken away with a save that left the group out: the page's values and the export did not have it, `ecore-config.json` did not, and what the browsers get had it with its defaults (on, from 10 s, 5 %, invisible at 100 s).
- **Choosing a layer.** A setting that names a layer has a list of the layers and a **+** button next to it. Click **+**, type a name and click **Create**: the layer is made at once, on top, in the View workspace, and is chosen for the setting.

![A new layer made from a setting](images/settings-new-layer.png "The + button next to a layer list opens a box for the name of a new layer.")

- **Declared fields.** The page of a plugin that adds fields to objects ends with a list of them: their names, what they mean and their limits. Users see them as field sets in [Symbol properties](03-10-symbol-properties.md).
- **Lists of simple values.** Some settings are plain lists, for example the preferred background maps. Each entry has its field and the buttons **Up**, **Down** and **Remove**. **Add** adds a new entry. A list of entries with several fields, for example the Filter of an NVG link, shows each entry as a folded section: a saved entry starts folded, a new one is open, and its arrow opens or folds it.
- **Colours.** A setting that is a colour has a colour box, which opens your browser's colour picker, and a field beside it where you type the colour as `#RRGGBB`. The two follow each other. A colour that is not six hexadecimal digits after the `#` is refused.
- **Positions.** A setting that is a position has a box that reads any format, three buttons that take the position from the map, and for some a height. See "Fields for a position" below.
- **Fields that do not apply.** A field that the choice above it does not use may be shown dimmed, with a line that says when it is used (in Cursor on Target, for example, Address is used only for udp and multicast). Some fields appear only for the choice that uses them.

## Fields for a position

A setting that is a position has a field of its own. emcc has two: **Start centre** of the [2D map view](05-05-map-view.md#the-start-view), and **Home** of each vehicle of [MAVLink](05-26-mavlink.md#the-vehicles). A plugin from others can have one too. The field stores the position in decimal degrees, WGS84, longitude first, whatever you write in it.

![The field of the start centre](images/settings-position-field.png "The Start centre of the 2D map view: the box in the user's own format, the position that is stored, and the three buttons.")

- **The box.** It shows the position in the format that you chose in [Coordinates](03-04-coordinates.md). Write or paste a position in any format that **Go to** reads: decimal degrees, degrees, minutes and seconds, UTM or MGRS. The text is read when you leave the box or press Enter, and the box then shows the position again in your format. *Tried: decimal degrees, DMS, UTM and MGRS, each for the same place near Sundsvall, which gave the same position within a metre.*
- **Latitude comes first, as in Go to.** Two numbers without the letters N, S, E and W are read **latitude first**: `17.31, 62.39` is latitude 17.31, longitude 62.39, not the place that you may have meant, and both are possible positions, so nothing warns you. Write the letters, `62.39 N 17.31 E`, or look at the line under the box, which says what was understood. *Tried: `17.31, 62.39` gave "Longitude 62.390000°, latitude 17.310000°".*
- **The line under the box** is the position that is stored: "Longitude 17.310000°, latitude 62.390000° (WGS84)". It shows six decimals, about 0.1 m. A position that you pick on the map is stored with all its digits. A setting that is not set says so, or says which default applies.
- **A text that is not a position** marks the box in red and says why, for example *Not a position*, with examples of what is read. The line under the box keeps the last position that was read, and **Save** is off while the box holds the text. Write a text that is read to take the mark away. *Tried with the text `hello`.*

![A text that is not a position](images/settings-position-error.png "The box after text that is not a position: it is marked and the examples are given. The line under it still has the last position.")

- **Without the coordinates plugin** the box reads only decimal degrees, **longitude first**, as `17.31, 62.39`, and says so under the box. This is the other way round from the box with the plugin. *Not tried: the plugin was installed in every test.*

### Taking the position from the map

Under the box are three buttons. They use the map of the workspace that you had open last: View or Simulation, each has its own map. They are not there if the 2D map view plugin is not installed.

- **Map centre** takes the centre of that map as it is now. *Tried: on a map that had not been moved it gave the start centre.*
- **Selected object** takes the position of the object that is selected on the map: a symbol's own position, and for a shape or a graphic the centre of the box around it, for a circle or an ellipse its centre. If no object is selected the field says *No object is selected on the map.*, and if more than one is, it says how many and asks you to select one. *Tried with no object and with one symbol selected. Not tried: several objects, and a shape.*
- **Pick on map** shows the map of that workspace with a bar, *Click the position for Start centre. Esc cancels.*, and a **Cancel** button. Click the map and you are back in Settings, with everything that you had not saved still in the form and the field filled in. Esc, **Cancel** and a click on a tab at the top end the pick without taking a position. *Tried: Esc and a click on the View tab, which each left the field as it was. Not tried: the Cancel button.* A pick works from inside the form of a link too: *tried from a new link that was not saved, which kept its name, its vehicle and the vehicle's height.*

![Pick on map](images/settings-position-pick.png "While a position is picked: the map, and the bar that says which field it is for.")

- **Before a map has been shown.** A browser that opens straight into Settings has shown no map yet. The three buttons are dimmed, and the page says *No workspace has been shown since the start: show one once, and its map can give the position.* Click **View** once, then go back to Settings.

![The buttons before a map has been shown](images/settings-position-nomap.png "A page that was opened straight into Settings: the three buttons are dimmed and a line says why.")

### The height

A position that has a height, such as **Home**, has two more things under the buttons: **Height**, in metres above the ellipsoid (HAE, not above sea level), and the check box **Height from the terrain**.

![A position with a height](images/settings-position-home.png "Home of a vehicle: the position was written, and the height came from the Terrain plugin's height data.")

- **The check box is on** each time the form is opened, as long as the Terrain plugin is installed and running. It is not stored. While it is on, every new position, whether written or taken from the map, fills in the height from the height data of [Terrain](05-20-terrain.md). *Tried with the Sundsvall height data: 62.39 N 17.31 E gave 25 m.*
- **A height that you type** turns the check box off, and the height stays when you change the position. If you tick the box again, the height of the position as it is now replaces what you typed.
- **Where Terrain has no height,** the height that was there is kept, and the field says *The terrain has no height here: the height is kept; type it if it is wrong.* The box stays ticked. Look at the height after a move far from your data: a height from the old place stays. *Tried at 45 N 10 E and at 77 N, both outside the height data, where the earlier 25 m stayed.*
- **Without the Terrain plugin** the check box is dimmed and the page says to type the height. *Not tried.*
- **Terrain's height is taken as it is,** as the height above the ellipsoid, the same way as the camera of the FMV plugin takes it, see [The ground of the simulated cameras](../admin/02-10-terrain-wms.md#the-ground-of-the-simulated-cameras). Emcc does not convert it to or from the height above sea level.

![A position outside the height data](images/settings-position-noheight.png "The same field at 45 N 10 E, outside the height data: the old height is kept and the field says so.")

The lookup needs only that you are logged in. It does not need the permission to use Terrain, so an administrator who fills in a vehicle's Home does not need it. See [Heights in the settings forms](../admin/02-10-terrain-wms.md#heights-in-the-settings-forms) in the Administrators Manual.

## Lists of links

The plugins that connect to other systems keep their links in a list: ADS-B, AIS, Cursor on Target, FMV, GMTI and NVG. The list is a table with a form beside it.

- **The table.** Under the heading **Links** it says how many links there are, and has the button **Add link**. Each link is a row with its name, its main settings and a chip that says whether it is **On** or **Off**. Click a row to open its form.
- **The form.** It opens on the right of the table. Its heading is the link's name, with the On or Off chip and a **×** that closes the form. For a link that is saved there are also two arrows that move it up or down in the table. A new link has the heading **New link** until you have saved it.
- **Saving.** Each link has its own foot: **Delete**, **Discard** and **Save link**, with the number of unsaved changes. A new link exists only in its form until you click **Save link**; then it is added to the table, and the plugin starts it if the link is On. A link that you have edited and not saved keeps its changes while you look at another row.
- **Delete and the arrows act at once.** **Delete** asks "Delete link?" and says that the link is deleted at once, with its settings. The arrows move the link and save the new order at once.
- **A page with more.** Besides the links a plugin may have settings that are for all its links, for example the colours of GMTI. They stand above the table and have their own foot with **Save** and **Discard**. The table's forms do not save them.

![The links of GMTI](images/settings-gmti.png "A list of links: the table with two links, and the form of the chosen link.")

## The categories

| Heading | Category | What it sets |
|---|---|---|
| Data Links | [ADS-B aircraft](05-06-adsb.md) | Links to ADS-B decoders |
| | [AIS](05-07-ais.md) | Links that receive ship positions |
| | [Cursor on Target](05-10-cot.md) | Links to TAK systems |
| | FMV | Links that receive video ([FMV: full motion video](03-19-fmv.md)), and links that send a simulated camera’s video, with the imagery and the heights it is drawn from ([FMV output links, imagery and terrain](05-24-fmv-output.md)) |
| | [GMTI](05-14-gmti.md) | Links that receive and send GMTI, and their colours and fading |
| | [NVG](05-23-nvg.md) | Links to NVG web services |
| GeoMetoc | [Natural Earth background](05-15-natural-earth.md) | Country borders |
| | [OpenStreetMap background](05-17-openstreetmap.md) | The tile source and its cache |
| | [Terrain](05-20-terrain.md) | The height data for viewsheds and height maps |
| | [WMS background maps](05-21-wms.md) | Background maps from WMS servers |
| Map and Symbols | [2D map view](05-05-map-view.md) | The map: projections, start view, limits |
| | [Coordinates](05-09-coordinates.md) | The default position format |
| | [Symbology](05-19-symbology.md) | The symbol image cache, and how sensor reports look |
| Drawing | [Draw shapes](05-11-draw-shapes.md) | The style of new shapes |
| | [Draw symbols](05-12-draw-symbols.md) | The standard and size of new symbols |
| | [Draw tactical graphics](05-13-draw-tactical.md) | What new tactical graphics start with |
| Simulation | [Simulator](05-18-simulator.md) | How long sent tracks stay valid, and the colours of sensors |
| | [MAVLink](05-26-mavlink.md) | Links to ground control stations, and the vehicles that they may fly |
| General | [General](05-01-general.md) | The default look |
| | [Display](05-02-display.md) | The default Display settings of the map |
| | [Data types](05-03-data-types.md) | When objects expire and are removed |
| | [Layers](05-04-layers.md) | The classification of each layer, and listing and emptying a layer |
| | [Labeling](05-22-labeling.md) | Premade security labels |
| | [Export and import](05-25-export-import.md) | Save the settings to a file, and apply a file from this or another installation |
| | [Certificates](../admin/05-03-settings-certificates.md) | Every certificate installed on the server, read only. It is in the Administrators Manual |
| | [Bookmarks](05-08-bookmarks.md) | How many bookmarks a user may have |
| | [Objects](05-16-objects.md) | The size of a page in the Objects list |

A plugin that is installed but has no settings does not appear in the list. Other settings, such as the network address the server listens on, are not set here: they are in a file next to the start script. See [Running emcc](01-02-running.md).
