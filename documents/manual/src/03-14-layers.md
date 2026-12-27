# Layers

Every object on the map is in a layer. Layers let you group objects, switch groups on and off, and decide what is drawn on top. The Layers panel lists them. It is a tab in the bottom pane, next to Objects.

The layers are the same for every user. When someone creates, renames, reorders or deletes a layer, you see it without reloading.

When you start emcc for the first time and there are no layers, emcc creates one called "Drawing". The demo scenario has the layers Own forces, Opposing forces, Neutral and unknown, Arctic, Antarctic and Drawing.

## The list

![The Layers panel with the layers of the demo scenario](images/layers-panel.png "The Layers panel. The highlighted row is the active layer.")

The layer at the top of the list is drawn on top on the map. Each row shows:

| Part | What it does |
|---|---|
| Eye | Shows or hides the layer on your map only (button title "Hide in this browser"). Other users are not affected |
| Lock | Locks or unlocks the layer for everyone (see below) |
| Name | The name of the layer. The highlighted row is the active layer |
| Classification and count | For example "UNCLASSIFIED · 5 objects" |
| Up and down | Moves the layer up or down in the order |
| Pencil | Renames the layer |
| Bin | Deletes the layer |
| Three dots | Opens a menu with one entry, **Export layer…**: see [Saving a layer to a file](#saving-a-layer-to-a-file) |

Your eyes are part of your [setup](03-08-setups.md): they come back when you restore it.

## The active layer

The active layer is where new symbols, shapes and graphics go. The map shows its name in a small label at its bottom left, "Active layer:" and the name of the layer, with a lock in front of the name when the layer is locked, in every workspace. The label only shows: you change the active layer in the Layers panel. When you start, it is the layer at the top. Click a layer's row, or press Space on its name, to make it the active layer. If the active layer is deleted, the next one down becomes active.

## Creating a layer

Click **New layer**. A box asks for the layer's **Name** and its **Classification**.

![The box for a new layer](images/layers-new-layer.png "The box New layer, with its name and its classification.")

- **Name.** The box suggests "Layer 1", "Layer 2" and so on, one more than the highest of those names. Type another if you like.
- **Classification.** The list holds the classifications of the label policy, lowest first, and the layer starts with the default one, UNCLASSIFIED in the demo. Choose a higher one if the layer is for objects that need it. An administrator can change it later: see [Layers](05-04-layers.md). For now the classification is a mark: it does not limit who sees the layer.

**Create** makes the layer on top. An empty name is refused with "Enter a name", and the box stays open. **Cancel** and Escape close the box and make nothing.

If all layers have been deleted, the panel shows **Create first layer**.

## Renaming a layer

Click the pencil, or press F2 on the row. Type the name and press Enter. Press Escape to cancel.

## Changing the order

Use the up and down buttons on a row, or drag the row to its new place. The order is shared by everyone.

## Deleting a layer

Only an empty layer can be deleted. For a layer that holds objects, the bin is disabled and its title says so, for example "Own forces has 5 objects: only empty layers can be deleted". Delete the objects first (see [The map](03-02-map.md)). A question asks you to confirm, for example Delete the empty layer "Layer 1"?, with the buttons **Cancel** and **Delete**.

![The question before a layer is deleted](images/layers-delete-question.png "The question before a layer is deleted.")

## Locking a layer

Locking a layer stops everyone from changing what is in it. Use it to protect objects that must not change, for example an agreed plan.

Click the lock to lock the layer, and click it again to unlock it. The lock belongs to the layer and counts for every user. The button's title is "Lock layer" or "Unlock layer".

![A locked layer row with disabled rename and delete buttons](images/layers-lock.png "A locked layer: Rename and Delete are disabled.")

While a layer is locked:

- nobody can place into it, draw into it, edit, move or delete its objects, or move objects into it. Their panels show the objects read only and say that the layer is locked;
- you can still switch the layer on and off with the eye, and make it the active layer. You then cannot place into it until it is unlocked;
- you can still move the layer up and down, but you cannot rename or delete it;
- objects that arrive from other systems still update it: the lock stops people, not incoming data.

If someone locks a layer just as you are about to change it, you get a message that the layer is locked, with its name.

## Saving a layer to a file

A whole layer, with all its objects, can be saved to a file and taken to another emcc, or kept as a backup. Click the three dots at the end of the layer's row and choose **Export layer…**.

![The menu of a layer row](images/layers-more-menu.png "The three dots at the end of a row open a menu with Export layer…")

A box tells you what is going to be saved: the layer's name, how many objects it has, the name of the file, and the **highest classification** of the layer and its objects.

![The box that saves a layer](images/layers-export-dialog.png "Export layer: the layer Own forces with its 5 objects, saved as Own forces.emcc-layer.json, highest classification NATO UNCLASSIFIED.")

Click **Export**. Your browser saves the file, which is named after the layer: *Own forces.emcc-layer.json*. Where it goes is up to your browser, usually the Downloads folder. The box then says *Saved as …* and you close it.

- **Everyone who can see the layer can export it**, also a locked layer. It needs no right to edit.
- **The file is the layer as it is at that moment**, every object with all that the plugins have written on it. What a plugin keeps in an object is saved with it, even when this emcc has no use for it.
- **The file is not hidden.** The object keeps its security label, and the highest classification of them all is written at the top of the file, and shown in the box so that you know how to handle the file. Every export is written in the server's log with who made it, which layer, how many objects and that classification. emcc does not encrypt the file.
- **An object that is being moved** is saved where it is now, also when the move has not been stored yet.

## Importing a layer from a file

**Import layer…** is the button after **New layer**, in the Layers panel of the View workspace. It reads a file that **Export layer…** made, in this emcc or another one.

1. Click **Import layer…** and then **Choose file…**, and choose the file. It must be named `….emcc-layer.json`.
2. emcc **checks the whole file before it does anything**. If it is not good, a red box says *The file was refused; nothing was changed*, and lists what is wrong, with the place in the file where each problem is (the first 100 of them, and how many more there are).

   ![A file that is refused](images/layers-import-refused.png "A file of a newer format: the box says what is wrong and that nothing was changed.")

   The usual reasons are a file that is not JSON, a file from a newer emcc (*the file's format version 2 is newer than this emcc reads*), a file with a wrong value in an object, such as a longitude of 300, a file with more objects or more bytes than the administrator allows (see below), and a file that has not been through **Export layer…** at all. The box lists the first 100 problems. A file with more ends the list with *and more problems: the check stopped here*: mend what is listed and choose the file again.
3. If the file is good, the box shows what is in it, and a way to import it.

   ![The box before an import](images/layers-import-preview.png "A file with three warnings, and the two ways to import it.")

   It names the layer, its objects and the highest classification. **The labels are kept as they are in the file**: emcc does not change an object's classification when it imports it. Under that, warnings, where there are any:

   - *Plugins not installed here*: the file has data of a plugin that this emcc does not have. It is kept in the objects and not touched, and it is there again when the plugin is installed.
   - *Written with other plugin versions*: a plugin of this emcc is of another version than the one that wrote the file.
   - *Data types no plugin here declares*: the objects get the default behaviour of a data type.
   - Another warning in the same way for kinds of relations, sets of fields and annotations that this emcc does not know.

4. Choose **how**, and click **Import**:

   - **A copy: a new layer with new ids.** Always possible. A new layer is made, with the same name as the old one, and every object gets a new identity. The relations between the objects of the file are made again between the new objects. The layer is placed in View and is not made active. Identities that the objects have for other systems, such as a track number, are **left out** of the copy, because they must be unique. The copy is the right choice for taking a layer to another emcc, and for making a second version of a layer in this one. Rename it with the pencil.
   - **The ids kept: importing again updates the layer.** The objects keep their own identities. If this emcc has the layer already, the layer and its objects are brought into line with the file: the box says how many objects are **new**, how many are **changed**, how many are **unchanged**, and how many **are removed**, which are objects of the layer that the file does not have. When any are removed a warning says so, since they are deleted. If this emcc does not have the layer, it is made with its old identity. It is refused, with the reason in the box, when the layer is **locked**, when a layer of that identity is in another workspace (*the layer Own forces with the file's id is in the workspace …*), and when the file has an object whose identity is held by an object of **another layer** (*1 object of the file is an object of another layer*, and under it the identities, as far as you may see that layer).

   ![The ids kept, with objects removed](images/layers-import-keepids.png "Importing again: one new object, one changed, three unchanged, and one that the file lacks, which is going to be deleted, with the warning.")

   When one of the two cannot be used, the box says why under it, and the other is chosen.

5. The box follows the import: *Importing Own forces: 120 of 5 000 changes applied*, with a bar, and at the end the result.

   ![The end of an import](images/layers-import-done.png "The import is done: 5 objects created.")

   The import is done in small steps, so that everyone else goes on working meanwhile. The new layer and its objects appear on the maps of the others as they are made, like any other change.

**If an import stops**, the box says so, and how far it had got: *The import stopped after 1 200 of 5 000 changes: …* and the reason, for example that the picture store does not answer. The objects that were made stay. With **the ids kept** you can import the same file again: it completes the layer, and what was done is not done twice.

**Who may import.** You need the right to edit layers and the right to edit objects, and to see the workspace. Without them the button is switched off with the hint *You may not import layers*, and the server refuses a file from you before it reads it. Every object is made as you, with your rights, the same checks as for an object that you draw yourself: a locked layer is not changed, and the picture store being away stops the import.

**Limits.** An administrator sets how large a file may be, how many objects it may have, how many values of JSON it may hold (by default **10 million**, or less on a server with little memory; 100 000 ordinary objects are about 7.2 million), and how many checks and imports may run at once: by default **64 MB**, **100 000 objects**, **one check or import for each user** and **two on the whole server**. A file that is chosen while another check or import of yours runs, or while the server has two, is refused with a message that says so, and you try again when one ends. The Administrators Manual has them in [Layer files](../admin/02-11-layer-files.md).

## Who may change layers

Creating, renaming, reordering, deleting and locking need permission to edit layers; importing a layer needs permission to edit objects too. Without it these buttons are switched off with the hint "You may not change layers". The lock button then shows the state, disabled, with the title "You may not change this layer". Everyone can see the list, switch layers on and off for themselves, and choose the active layer.

## Opening a layer's objects

Double-click a layer's row, or press Enter on its name, to show its objects in the [Objects](03-15-objects.md) panel.

## The classification of a layer

The classification shown in each row is part of the layer's security label. An administrator changes it in Settings: see [Layers](05-04-layers.md).
