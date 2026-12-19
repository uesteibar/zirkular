import type { AgentRequest, Answer, Block } from '../../replica/types'
import type { MockMedia } from './media'

export type Cast = { me: string; tenex: string; forge: string }

export type Case = {
  id: string
  title: string
  note: string
  issue: string
  requests: AgentRequest[]
}

const MIN = 60_000
const HOUR = 60 * MIN

const opt = (id: string, label: string, over: { detail?: string; recommended?: boolean } = {}) => ({ id, label, ...over })

/** A request asked `ago` ms before `now`, for the human. */
function make(cast: Cast, now: number, issue: string, id: string, ago: number, title: string, blocks: Block[], over: Partial<AgentRequest> = {}): AgentRequest {
  return { id, issue_key: issue, from: cast.tenex, to: cast.me, title, blocks, state: 'pending', answer: null, created_at: now - ago, ...over }
}

const answeredWith = (r: AgentRequest, answer: Omit<Answer, 'by'> & { by?: string }, cast: Cast): AgentRequest => ({ ...r, state: 'answered', answer: { by: cast.me, ...answer } })

const TEXT = (text: string): Block => ({ type: 'text', text })

/** Four requests of the kinds an agent mixes: a choice with a recommendation, an approval, a number, free text. */
function four(cast: Cast, now: number, issue: string, ago: number): AgentRequest[] {
  const m = (id: string, offset: number, title: string, blocks: Block[]) => make(cast, now, issue, `${issue}-${id}`, ago - offset * 1000, title, blocks)
  return [
    m('a', 0, 'Which storage should the sync queue use?', [
      TEXT('The queue holds writes made offline until the server takes them. SQLite is already in the bundle; IndexedDB needs no extra bytes.'),
      { type: 'choice', id: 'storage', options: [opt('sqlite', 'SQLite in the worker', { recommended: true, detail: 'One more table, same file as the replica.' }), opt('idb', 'IndexedDB', { detail: 'No new code, slower to scan.' }), opt('mem', 'Memory only')] },
    ]),
    m('b', 4, 'Ship the retry banner copy as written?', [
      TEXT('“We couldn’t reach the server. Your changes are kept and will be sent when you’re back online.”'),
      { type: 'approval', id: 'ok' },
    ]),
    m('c', 8, 'How many retries before the banner shows?', [
      TEXT('Each retry backs off by double, starting at one second.'),
      { type: 'number', id: 'retries', unit: 'retries', min: 1, max: 10, step: 1, suggested: 4 },
    ]),
    m('d', 12, 'Anything the offline mode must never do?', [{ type: 'free_text', id: 'never', placeholder: 'A rule, in a sentence' }]),
  ]
}

const choice = (block: string, option: string, label: string) => ({ values: { [block]: { type: 'choice' as const, option, label } } })
const approval = (block: string, approved: boolean, note?: string) => ({ values: { [block]: { type: 'approval' as const, approved, note } } })

export function buildCases(cast: Cast, now: number, media: MockMedia | null): Case[] {
  const mk = (issue: string, id: string, ago: number, title: string, blocks: Block[], over: Partial<AgentRequest> = {}) => make(cast, now, issue, `${issue}-${id}`, ago, title, blocks, over)

  const c1 = [mk('MOCK-1', 'a', 12 * MIN, 'Should the export include archived epics?', [TEXT('The CSV is built from the board. Archived epics are hidden there today.'), { type: 'choice', id: 'archived', options: [opt('yes', 'Include them', { recommended: true }), opt('no', 'Leave them out')] }])]

  const c2 = four(cast, now, 'MOCK-2', 25 * MIN)

  const c3 = four(cast, now, 'MOCK-3', 2 * HOUR).map((r, i) =>
    i === 0 ? answeredWith(r, { ...choice('storage', 'sqlite', 'SQLite in the worker'), at: now - 100 * MIN }, cast) : i === 1 ? answeredWith(r, { ...approval('ok', true), at: now - 90 * MIN }, cast) : r,
  )

  const old = (id: string, ago: number, title: string, blocks: Block[]) => mk('MOCK-4', id, ago, title, blocks)
  const c4 = [
    answeredWith(old('a', 3 * 24 * HOUR, 'Name the new column “Review” or “In review”?', [{ type: 'choice', id: 'name', options: [opt('r', 'Review'), opt('ir', 'In review', { recommended: true })] }]), { words: 'Review, short enough for the phone board.', at: now - 3 * 24 * HOUR + 40 * MIN }, cast),
    answeredWith(old('b', 3 * 24 * HOUR - 60_000, 'Approve the migration plan for existing boards?', [TEXT('Existing boards get the column after Done and keep their order.'), { type: 'approval', id: 'ok' }]), { ...approval('ok', true, 'Only after the weekend, please.'), at: now - 3 * 24 * HOUR + 55 * MIN }, cast),
    answeredWith(old('c', 3 * 24 * HOUR - 120_000, 'Colour for the new status icon?', [{ type: 'choice', id: 'c', options: [opt('g', 'Grey'), opt('b', 'Blue')] }]), { ...choice('c', 'g', 'Grey'), via: 'elsewhere', where: 'Said so in the design call', at: now - 3 * 24 * HOUR + 70 * MIN, by: cast.tenex }, cast),
  ]

  const c5 = four(cast, now, 'MOCK-5', 40 * MIN).map((r, i) => (i % 2 === 1 ? { ...r, from: cast.forge } : r))

  const shot = media ? ({ type: 'image', attachment: media.image, caption: 'The sidebar as it is today' } as const) : TEXT('(no media: the dev server was not reachable)')
  const demo = media ? ({ type: 'demo', attachment: media.demo, title: 'Save button', frame: 'desktop' } as const) : TEXT('(no demo)')
  const c6 = [
    mk('MOCK-6', 'a', 55 * MIN, 'Should the sidebar collapse to icons below 1100 pixels, or hide behind the menu button as it does on the phone, given that both leave the board wider?', [
      TEXT('Two ways to give the board room on a laptop screen. The sidebar holds projects and the inbox badge.'),
      shot,
      { type: 'choice', id: 'side', options: [opt('icons', 'Collapse to icons', { recommended: true }), opt('hide', 'Hide behind the menu')] },
    ]),
    mk('MOCK-6', 'b', 55 * MIN - 5000, 'Does the save button read right in this state?', [demo, { type: 'approval', id: 'ok' }]),
  ]

  const first = (id: string, ago: number, doneAt: number, title: string): AgentRequest =>
    answeredWith(mk('MOCK-7', id, ago, title, [{ type: 'approval', id: 'ok' }]), { ...approval('ok', true), at: now - doneAt }, cast)
  const c7 = [
    first('a', 5 * 24 * HOUR, 5 * 24 * HOUR - 30 * MIN, 'Use the new icon set for the toolbar?'),
    first('b', 5 * 24 * HOUR - 60_000, 5 * 24 * HOUR - 45 * MIN, 'Keep the old icon for “Archive”?'),
    mk('MOCK-7', 'w', 2 * 24 * HOUR, 'Which export format first, CSV or JSON?', [{ type: 'choice', id: 'f', options: [opt('csv', 'CSV'), opt('json', 'JSON')] }], {
      state: 'withdrawn',
      withdrawal: { by: cast.tenex, at: now - 2 * 24 * HOUR + 10 * MIN, reason: 'Unai said CSV in the thread.' },
    }),
    mk('MOCK-7', 'c', 20 * MIN, 'Where should “Export” live?', [{ type: 'choice', id: 'w', options: [opt('menu', 'In the issue menu', { recommended: true }), opt('top', 'In the top bar')] }]),
    mk('MOCK-7', 'd', 20 * MIN - 4000, 'Ask before exporting more than 500 issues?', [{ type: 'approval', id: 'ok' }]),
  ]

  return [
    { id: '1', title: 'A single pending request', note: 'Unchanged card, with its own banner.', issue: 'MOCK-1', requests: c1 },
    { id: '2', title: 'A pending bundle of 4', note: 'A choice with a recommendation, an approval, a number, free text. One banner.', issue: 'MOCK-2', requests: c2 },
    { id: '3', title: 'A bundle of 4, 2 answered and 2 pending', note: 'The state chip and the pips say where it stands.', issue: 'MOCK-3', requests: c3 },
    { id: '4', title: 'A bundle of 3, answered, older', note: 'Own words, an approval with a note, answered elsewhere.', issue: 'MOCK-4', requests: c4 },
    { id: '5', title: 'A bundle with two askers', note: 'Tenex and Forge ask the same person.', issue: 'MOCK-5', requests: c5 },
    { id: '6', title: 'A bundle of 2: a long title, a picture, a demo', note: 'The media blocks come from the dev server.', issue: 'MOCK-6', requests: c6 },
    { id: '7', title: 'A withdrawn request between two bundles', note: 'It stays a card of its own.', issue: 'MOCK-7', requests: c7 },
  ]
}

/** A fifth request for case 2, to show a bundle growing while it is open. */
export const extraRequest = (cast: Cast, now: number, n: number): AgentRequest =>
  make(cast, now, 'MOCK-2', `MOCK-2-x${n}`, 0, `Also: should the queue survive a sign-out? (${n})`, [{ type: 'choice', id: 'q', options: [opt('keep', 'Keep it', { recommended: true }), opt('drop', 'Drop it')] }])
