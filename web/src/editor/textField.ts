import { createAutosave } from './autosave'

/** What someone else's text is, when it did not go on screen. */
export type Theirs = { text: string; by: string | undefined }

type Options = {
  /** What the server holds now. */
  stored: string
  write: (to: string) => Promise<void>
  onError: (error: unknown, retry: () => Promise<void>) => void
  delay?: number
}

/**
 * The rules of a title or description typed in place: what the field shows, when it writes, and when someone
 * else's text is kept beside it. The Android app follows the same rules.
 *
 * - With nothing typed and nothing unsaved, the field shows the server.
 * - Text that was typed stays on screen; a change by someone else is then `theirs`, not put in the field.
 * - Only text that is still unsaved is ever written.
 */
export class TextField {
  theirs: Theirs | null = null
  focused = false
  /** Something was typed since the caret arrived. */
  private typed = false
  /** The typed text, while it may differ from the server's. */
  private held: string | null = null
  private emptied = false
  /** The server text as last seen. */
  private server: string
  /**
   * The server text a write under way started from: a failed one goes back to it, which is nobody's edit.
   * It stays until a write succeeds or someone else writes: a failed write may take mine off the screen late.
   */
  private before: string | null = null
  /** Every text typed here. The server showing one of them back is not someone else's edit. */
  private mine = new Set<string>()
  private version = 0
  private listeners = new Set<() => void>()
  private autosave: ReturnType<typeof createAutosave<string>>

  constructor({ stored, write, onError, delay }: Options) {
    this.server = stored
    this.autosave = createAutosave<string>({
      delay,
      onError,
      write: async (to) => {
        this.before ??= this.server
        await write(to)
        this.before = null
      },
    })
  }

  unsaved = () => this.autosave.pending()

  /** The caret is there and something was typed: what is on screen is not to be replaced. */
  typing = () => this.focused && this.typed

  private keeps = () => this.unsaved() !== undefined || this.theirs !== null

  /** The server trims what it stores: only the space at an end sets the typed text apart from it. */
  private spaced = () => this.held !== null && this.held.trim() === this.server

  /** The text the field holds. */
  shown = () => (this.held !== null && (this.focused || this.keeps() || this.spaced()) ? this.held : this.server)

  focus() {
    if (this.unsaved() === undefined) {
      if (!this.spaced()) this.held = null
      this.theirs = null
      this.mine.clear()
    }
    this.focused = true
    this.typed = false
    this.changed()
  }

  /** `text` is what is on screen, `save` what that writes: `null` writes nothing. */
  type(text: string, save: string | null) {
    this.typed = true
    this.held = text
    this.emptied = save === null
    // The server trims what it stores, so the text may come back either way.
    this.mine.add(text).add(text.trim())
    if (save === null) this.autosave.drop()
    else {
      this.mine.add(save)
      this.autosave.change(save)
    }
    this.changed()
  }

  blur() {
    this.focused = false
    // A field left empty that saves nothing: what the server has comes back, without a word.
    if (this.emptied) {
      this.held = null
      this.theirs = null
      this.emptied = false
    }
    this.changed()
    void this.flush()
  }

  /** The server's text, as the replica holds it now. `by`: who wrote it, when known. */
  moved(text: string, by?: string) {
    if (text === this.server) {
      // The history that names the writer may come after the text.
      if (by && this.theirs?.text === text && this.theirs.by !== by) {
        this.theirs = { text, by }
        this.changed()
      }
      return
    }
    this.server = text
    const echo = this.mine.has(text) || (this.unsaved() !== undefined && text === this.before)
    if (!echo) {
      this.before = null
      if (this.keeps() || this.typing()) this.theirs = { text, by }
      else this.held = null
    }
    this.changed()
  }

  /** Their text takes the place of mine, which is never written after this. */
  useTheirs() {
    if (!this.theirs) return
    const { text } = this.theirs
    this.theirs = null
    this.typed = false
    this.held = text
    this.mine.add(text).add(text.trim())
    this.autosave.drop()
    // Written only when the server does not hold it already: my text may have been saved over it.
    this.autosave.change(text)
    void this.flush()
    this.changed()
  }

  flush = () => this.autosave.flush().then(() => this.changed())

  subscribe = (listener: () => void) => {
    this.listeners.add(listener)
    return () => void this.listeners.delete(listener)
  }

  snapshot = () => this.version

  private changed() {
    this.version++
    for (const listener of this.listeners) listener()
  }
}

const kept = new Map<string, { field: TextField; open: number }>()

/**
 * The field named `id`. One that was left with unsaved text is still here, with that text; it stays in memory
 * until the text is saved, not across a reload.
 */
export function fieldNamed(id: string, make: () => TextField): TextField {
  let entry = kept.get(id)
  // Off screen with nothing left to save: what it remembers is over.
  if (!entry || (!entry.open && entry.field.unsaved() === undefined)) kept.set(id, (entry = { field: make(), open: 0 }))
  return entry.field
}

/** A field is on screen. The returned function takes it off: what is unsaved is written, then it is let go. */
export function openField(id: string, field: TextField): () => void {
  const entry = kept.get(id) ?? { field, open: 0 }
  kept.set(id, entry)
  entry.open++
  return () => {
    entry.open--
    if (!entry.open) entry.field.focused = false
    void entry.field.flush().then(() => {
      if (!entry.open && entry.field.unsaved() === undefined && kept.get(id) === entry) kept.delete(id)
    })
  }
}
