/**
 * M12 C5 (ADR-0075 points 2 to 4; SDK 1.14.0, CR-0068 parts 4 and 5): the settings form's field for a setting marked
 * `x-emc2.kind: "position"`, on either of its shapes.
 *
 * - **The text box** shows the position in the user's chosen format and reads typed or pasted text in any format
 *   `emc2.coordinates` reads, when the box is left or Enter is pressed. Without that service it takes decimal degrees,
 *   longitude first, and says so. Text it cannot read marks the field, and the form cannot be saved.
 * - **Under it** the stored longitude and latitude in decimal degrees.
 * - **"Map centre", "Selected object" and "Pick on map"** take the position from the map of the workspace last shown.
 *   Without a map view they are not there; before any workspace has been shown they are off and say why.
 * - **The height,** where the shape has one: a number in metres and "Height from the terrain" (`emc2.heights`), on at
 *   each opening where the service is (A4: not stored). While it is on, a new position fills the height; a typed height
 *   turns it off; where the terrain has no data, or there is no service, the field says so and the height is typed.
 *
 * It stores numbers, longitude first (ADR-0007), in the schema's shape (`positionValue`); a position outside the
 * schema's ranges, or the field's own where the schema gives none (`positionOf`), is refused here.
 */
import { positionOf, positionValue, type CoordinateService, type HeightService, type Position } from '@emc2/plugin-sdk';
import { useCallback, useContext, useEffect, useRef, useState, useSyncExternalStore, type ReactNode } from 'react';
import { FormContext, inputId } from './form-context.ts';
import { decimalText, parseDecimal, selectedPosition, storedLine } from './position.ts';
import { readNumber, sameJson, type Field, type Json } from './schema.ts';

type PositionFieldOf = Extract<Field, { kind: 'position' }>;

export interface PositionEditorProps {
  readonly field: PositionFieldOf;
  readonly value: Json | undefined;
  readonly onChange: (value: Json | undefined) => void;
  readonly pointer: string;
  readonly required: boolean;
  readonly label: string;
  /** The label's class and its mark, as the form's other inputs have them. */
  readonly labelClass: string | undefined;
  readonly mark: ReactNode;
  /** The form's help under the field (hint, info, the server's problems) for these problems, and the attributes naming it. */
  readonly help: (id: string, problems: readonly string[]) => ReactNode;
  readonly attributes: (id: string, problems: readonly string[]) => Record<string, unknown>;
}

type Loaded<T> = { readonly kind: 'loading' } | { readonly kind: 'none' } | { readonly kind: 'ready'; readonly service: T };

/** A service through the shell, loaded once per field. */
function useService<T>(get: (() => Promise<T | null>) | null): Loaded<T> {
  const [state, setState] = useState<Loaded<T>>(get === null ? { kind: 'none' } : { kind: 'loading' });
  useEffect(() => {
    if (get === null) return undefined;
    let open = true;
    get().then((service) => { if (open) setState(service === null ? { kind: 'none' } : { kind: 'ready', service }); })
      .catch(() => { if (open) setState({ kind: 'none' }); });
    return () => { open = false; };
  }, [get]);
  return state;
}

/** The user's chosen format: the field shows the position anew when it changes. */
function useChosenFormat(coordinates: CoordinateService | null): string | null {
  const subscribe = useCallback((changed: () => void) => (coordinates === null ? () => undefined : coordinates.chosenFormat.onChange(changed)), [coordinates]);
  return useSyncExternalStore(subscribe, () => coordinates?.chosenFormat.value ?? null);
}

/** {@link PositionEditor}'s `take` when a later position or height overtook it: nothing was written. */
const SUPERSEDED: unique symbol = Symbol('superseded');

export function PositionEditor(props: PositionEditorProps) {
  const { field, value, onChange, pointer, required, label } = props;
  const { idPrefix, problemsAt, setInvalid, positions } = useContext(FormContext);
  const id = inputId(idPrefix, pointer);
  const schema = field.schema;
  const coordinatesState = useService(positions === null ? null : positions.coordinates);
  const heightsState = useService(positions === null || !field.height ? null : positions.heights);
  const mapState = useService(positions === null ? null : positions.mapView);
  const coordinates = coordinatesState.kind === 'ready' ? coordinatesState.service : null;
  const heights: HeightService | null = heightsState.kind === 'ready' ? heightsState.service : null;
  useChosenFormat(coordinates);

  const stored = value === undefined || value === null ? null : positionOf(schema, value);
  const fallback = value === undefined && field.default !== undefined ? positionOf(schema, field.default) : null;
  const shown = stored ?? fallback;
  const format = (p: Position): string => (coordinates === null ? decimalText(p) : coordinates.format(p));

  // The text as typed, until it is read; null: the value's own text. A value from outside (Discard, another save) wins.
  const [typed, setTyped] = useState<string | null>(null);
  const [typedProblem, setTypedProblem] = useState<string | null>(null);
  const [shownValue, setShownValue] = useState(value);
  // A4: on at each opening where the service is; a typed height turns it off
  const [fromTerrain, setFromTerrain] = useState(true);
  const [note, setNote] = useState<string | null>(null);
  const [heightText, setHeightText] = useState<string | null>(null);
  const asked = useRef(0);
  const pickButton = useRef<HTMLButtonElement>(null);
  // What the field itself wrote last: its own write keeps the texts as typed (a height of "400." stays "400."); only a
  // value from outside (Discard, someone else's save) replaces them
  const [written, setWritten] = useState<Json | undefined>(undefined);
  if (value !== shownValue) {
    setShownValue(value);
    if (written === undefined || !sameJson(value, written)) {
      setTyped(null);
      setTypedProblem(null);
      setHeightText(null);
    }
  }

  const terrainOn = heights !== null && fromTerrain;
  const required_ = required && value === null ? 'Required: enter a position.' : null;
  const own = typedProblem ?? required_;
  useEffect(() => {
    setInvalid(pointer, own !== null);
    return () => { setInvalid(pointer, false); };
  }, [pointer, own, setInvalid]);
  const heightRead = heightText === null ? null : readNumber(heightText, false);
  const heightProblem = heightRead?.problem ?? null;
  useEffect(() => {
    setInvalid(`${pointer}/height`, heightProblem !== null);
    return () => { setInvalid(`${pointer}/height`, false); };
  }, [pointer, heightProblem, setInvalid]);

  /** Writes a position in the schema's shape with `height`, if it is within the ranges; returns the refusal otherwise. */
  const write = (position: Position, height: number | null): string | null => {
    let next: Json;
    try {
      next = positionValue(schema, position[0], position[1], height);
    } catch (e) {
      return e instanceof Error ? `${e.message}.` : String(e);
    }
    if (positionOf(schema, next) === null) return 'Outside the range this setting allows.';
    setWritten(next);
    onChange(next);
    return null;
  };

  /**
   * A new position from any source: with the terrain's height while that is on, else with the height it has. Null when
   * written, the refusal when not, and SUPERSEDED when a later position or height came while the terrain was asked: then
   * nothing is written, and the caller leaves its text as it is.
   */
  const take = async (position: Position): Promise<string | typeof SUPERSEDED | null> => {
    const ask = ++asked.current;
    const kept = shown?.height ?? null;
    if (!field.height || !terrainOn) return write(position, kept);
    let height: number | null = kept;
    try {
      const h = (await heights.heightAt([position]))[0] ?? null;
      if (ask !== asked.current) return SUPERSEDED; // a later position won
      if (h === null) setNote('The terrain has no height here: the height is kept; type it if it is wrong.');
      else {
        height = h;
        setNote(null);
      }
    } catch (e) {
      if (ask !== asked.current) return SUPERSEDED;
      setNote(`The terrain's height could not be read (${e instanceof Error ? e.message : String(e)}): the height is kept.`);
    }
    return write(position, height);
  };

  const read = async (text: string) => {
    if (text.trim() === '') {
      setTyped(null);
      setTypedProblem(null);
      if (!required) onChange(undefined);
      return;
    }
    const parsed = coordinates === null ? parseDecimal(text) : coordinates.parse(text);
    if ('error' in parsed) {
      setTypedProblem(parsed.error);
      return;
    }
    const refused = await take(parsed.position);
    if (refused === SUPERSEDED) return; // the text stays as typed, to be read again
    if (refused !== null) {
      setTypedProblem(refused);
      return;
    }
    setTyped((now) => (now === text ? null : now)); // a text typed meanwhile stays
    setTypedProblem(null);
  };

  const fromMap = async (how: 'centre' | 'selected' | 'pick') => {
    if (positions === null) return;
    setNote(null);
    let position: Position | null;
    if (how === 'centre') {
      const map = mapState.kind === 'ready' ? mapState.service : null;
      position = map === null ? null : [map.viewport.center[0], map.viewport.center[1]];
    } else if (how === 'selected') {
      const found = await selectedPosition(positions);
      if ('why' in found) {
        setNote(found.why);
        return;
      }
      position = found.position;
    } else {
      position = await positions.pick(label);
      pickButton.current?.focus();
      if (position === null) return; // cancelled: nothing changes
      position = [position[0], position[1]];
    }
    if (position === null) return;
    const refused = await take(position);
    if (refused === SUPERSEDED) return;
    if (refused !== null) setNote(`The map's position was not taken: ${refused}`);
    else {
      setTyped(null);
      setTypedProblem(null);
    }
  };

  const problems = own === null ? problemsAt(pointer) : [own, ...problemsAt(pointer)];
  const mapButtons = positions !== null && mapState.kind === 'ready';
  const seen = positions?.mapSeen() ?? false;
  const text = typed ?? (shown === null ? '' : format(shown.position));
  const heightId = `${id}-height`;
  const terrainId = `${id}-terrain`;
  const heightProblems = heightProblem === null ? problemsAt(`${pointer}/height`) : [heightProblem, ...problemsAt(`${pointer}/height`)];
  const heightShown = heightText ?? (shown?.height === null || shown?.height === undefined ? '' : String(shown.height));
  const describedBy = [props.attributes(id, problems)['aria-describedby'], `${id}-stored`, `${id}-reads`].filter((x) => typeof x === 'string').join(' ');
  return (
    <div className="field field-position" role="group" aria-labelledby={`${id}-label`}>
      <label id={`${id}-label`} htmlFor={id} className={props.labelClass}>{label}{props.mark}</label>
      <input
        {...props.attributes(id, problems)}
        aria-describedby={describedBy}
        type="text"
        className="field-position-text"
        autoComplete="off"
        spellCheck={false}
        value={text}
        onChange={(e) => { setTyped(e.target.value); setTypedProblem(null); }}
        onBlur={() => { if (typed !== null) void read(typed); }}
        onKeyDown={(e) => {
          if (e.key !== 'Enter') return;
          e.preventDefault();
          if (typed !== null) void read(typed);
        }}
      />
      <p className="field-help" id={`${id}-stored`}>
        {stored !== null ? storedLine(stored.position) : fallback !== null ? `Not set: the default applies, ${storedLine(fallback.position)}.` : 'Not set.'}
      </p>
      <p className="field-help" id={`${id}-reads`}>
        {coordinatesState.kind === 'ready'
          ? // owner AWR A: the plugin reads two numbers without letters latitude first; the hint says so, the reading stays
            'Any format the coordinates plugin reads: decimal degrees, DMS, UTM or MGRS. Two numbers without letters: latitude first. It is read when you leave the box or press Enter.'
          : coordinatesState.kind === 'loading'
            // until the plugin is here the shell's own reading applies: longitude first (the review, 2026-12-20)
            ? 'Decimal degrees, longitude first, until the coordinates plugin, which reads the other formats, has loaded.'
            : 'Decimal degrees, longitude first: the coordinates plugin, which reads the other formats, is not here.'}
      </p>
      {props.help(id, problems)}
      {mapButtons && (
        <div className="field-position-actions">
          <button type="button" disabled={!seen} onClick={() => { void fromMap('centre'); }}>Map centre</button>
          <button type="button" disabled={!seen} onClick={() => { void fromMap('selected'); }}>Selected object</button>
          <button type="button" ref={pickButton} disabled={!seen} onClick={() => { void fromMap('pick'); }}>Pick on map</button>
        </div>
      )}
      {mapButtons && !seen && <p className="field-help">No workspace has been shown since the start: show one once, and its map can give the position.</p>}
      {note !== null && <p className="field-help field-position-note" role="status">{note}</p>}
      {field.height && (
        <div className="field-position-height">
          <label htmlFor={heightId}>Height</label>
          <span className="field-with-unit">
            <input
              id={heightId}
              type="text"
              className="field-number"
              inputMode="decimal"
              disabled={shown === null}
              aria-invalid={heightProblems.length > 0 || undefined}
              aria-describedby={`${heightId}-help`}
              value={heightShown}
              onChange={(e) => {
                setHeightText(e.target.value);
                setFromTerrain(false); // a typed height turns the terrain's off
                const n = readNumber(e.target.value, false);
                if (shown !== null && n.problem === null) write(shown.position, n.value ?? null);
              }}
            />
            <span className="field-unit">m</span>
          </span>
          <p className="field-help" id={`${heightId}-help`}>
            {heightProblems.length > 0 ? heightProblems.join(' ') : 'Metres above the ellipsoid (HAE).'}
          </p>
          <div className="field field-check">
            <input
              id={terrainId}
              type="checkbox"
              checked={terrainOn}
              disabled={heights === null}
              onChange={(e) => {
                setFromTerrain(e.target.checked);
                if (e.target.checked && shown !== null && heights !== null) {
                  setHeightText(null);
                  void (async () => {
                    const ask = ++asked.current;
                    try {
                      const h = (await heights.heightAt([shown.position]))[0] ?? null;
                      if (ask !== asked.current) return;
                      if (h === null) setNote('The terrain has no height here: type the height.');
                      else {
                        setNote(null); // an older "no height here" no longer holds (the UDA's finding, 2026-12-20)
                        write(shown.position, h);
                      }
                    } catch (err) {
                      if (ask === asked.current) setNote(`The terrain's height could not be read (${err instanceof Error ? err.message : String(err)}).`);
                    }
                  })();
                }
              }}
            />
            <label htmlFor={terrainId}>Height from the terrain</label>
          </div>
          {heightsState.kind === 'none' && <p className="field-help">No terrain heights here (the terrain plugin is not here): type the height.</p>}
        </div>
      )}
    </div>
  );
}
