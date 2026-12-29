/**
 * The first steps of a new workspace: who they are for, where the person is, what each row says, and when the app moves.
 * It all comes from the board. Pure, so that the Android app can follow it line by line: android/parity/set-up.json.
 */
import { isPersonal } from '../../replica/personal'
import { KIND } from '../../replica/reducer'
import { activeMembers, byRank, issuesOf, sortedProjects } from '../../replica/select'
import type { AgentRequest, AnswerBlock, Issue, LogEvent, Member, Project, Replica, Status } from '../../replica/types'
import { FINISHED, myAgents, type Person } from '../getStarted'

export const WAY = { agent: 'agent', self: 'self' } as const
export type Way = (typeof WAY)[keyof typeof WAY]

/** What the page at /start fixes (docs/start/): the title of the agent's own issue, and the question with its ids. */
const SET_UP_TITLE = 'set up this workspace'
const RULE_TITLE = 'should i pick up issues on my own?'
const YES = 'yes'
const NO = 'no'
/** The label of a claim that zk-auto made. Any other claim comes from a chat. */
const ZK_AUTO = 'zk-auto'

/** An agent looks for its answer every 10 seconds. */
export const SILENT_MS = 60_000
export const SETTING_UP_MS = 180_000
/** An agent at work was never quiet for more than 2 minutes in real runs. */
export const QUIET_MS = 180_000
/** zk-auto looks for work every 2 minutes. */
export const NOT_STARTED_MS = 300_000

export type At =
  | 'fork' | 'name' | 'paste' | 'look' | 'propose' | 'write' | 'ask1' | 'sent1' | 'adds'
  | 'board' | 'ask2' | 'sent2' | 'setup' | 'words'
  | 'todo' | 'tell' | 'work' | 'none' | 'ask3' | 'sent3' | 'end'

/** The row each place belongs to; `end` is past the last one. */
const ROW_OF: Record<At, number> = {
  fork: 0, name: 0, paste: 0,
  look: 1, propose: 1, write: 1, ask1: 1, sent1: 1, adds: 1,
  board: 2, ask2: 2, sent2: 2, setup: 2, words: 2,
  todo: 3, tell: 3, work: 3, none: 3, ask3: 3, sent3: 3,
  end: 4,
}
export const rowOf = (where: At) => ROW_OF[where]

const ADD_ROW = 1
const RULE_ROW = 2
const FIRST_ROW = 3

/** What the panel explains. Past these it has nothing to say, and the card takes over. */
const IN_PANEL = new Set<At>(['fork', 'name', 'paste', 'look', 'propose', 'write', 'ask1', 'sent1'])
/** What there is to see on the board. */
const ON_BOARD = new Set<At>(['board', 'todo', 'tell', 'end'])

/** Where the steps say that the agent does something. */
const AGENT_ACTS = new Set<At>(['look', 'propose', 'adds', 'board', 'words'])
/** Where the words change with the time. */
const TIMED = new Set<At>([...AGENT_ACTS, 'paste', 'setup', 'todo'])

export type SetUp = {
  now: number
  /** Where the server is, for the lines to paste. */
  address: string
  way: Way | null
  /** The first agent this person connected. */
  agent: Member | undefined
  project: Project | undefined
  /** The issue the agent made for itself: the first of its own. */
  own: Issue | undefined
  /** The agent's other issues, by number, canceled ones left out. */
  theirs: Issue[]
  /** Those the person wrote and nobody has yet, from the top of Backlog. */
  written: Issue[]
  /** Whether it ever had an issue besides its own. */
  added: boolean
  /** The question to answer now. */
  open: AgentRequest | undefined
  /** The last answer, while nothing on the board shows that the agent has it. */
  unheard: AgentRequest | undefined
  picks: AgentRequest | undefined
  rule: AgentRequest | undefined
  /** The last question they answered. */
  last: AgentRequest | undefined
  /** The id of an answer that can still be taken back: nobody has it yet. */
  held: string | undefined
  /** The label of its last claim on an issue of theirs; undefined before the first. */
  claimedAs: string | null | undefined
  /** When something last happened between the two. */
  lastSign: number
  /** Since when the first issue could have started. */
  startable: number
}

const byNumber = (a: Issue, b: Issue) => a.number - b.number
const blockOf = <T extends AnswerBlock['type']>(r: AgentRequest, type: T) => r.blocks.find((b): b is Extract<AnswerBlock, { type: T }> => b.type === type)
const titled = (x: { title: string } | undefined, title: string) => x?.title.trim().toLowerCase() === title

/** "Should I pick up issues on my own?", by the ids of its options or by its title: an agent may change one of them. */
function isRule(r: AgentRequest) {
  const ids = blockOf(r, 'choice')?.options.map((o) => o.id) ?? []
  return titled(r, RULE_TITLE) || (ids.includes(YES) && ids.includes(NO))
}

/** Whether `agent` did anything on the board after `r` was answered. */
function heard(r: Replica, agent: Member, answer: AgentRequest): boolean {
  const since = answer.answer!.at
  const did = (e: LogEvent) => e.actor === agent.id && e.at > since
  if (Object.values(r.history).some((events) => events.some(did))) return true
  if (issuesOf(r).some((i) => (i.creator_id === agent.id && i.created_at > since) || (i.claim?.member === agent.id && i.claim.renewed_at > since))) return true
  if (Object.values(r.requests).some((q) => q.from === agent.id && q.created_at > since)) return true
  // A snapshot does not say who changed the issue. Its history does, once it is here.
  const asked = r.issues[answer.issue_key]
  return !!asked && !r.history[asked.key] && asked.updated_at > since
}

function lastClaim(r: Replica, agent: Member, theirs: Issue[]): SetUp['claimedAs'] {
  const logged = theirs.flatMap((i) => (r.history[i.key] ?? []).filter((e) => e.kind === KIND.issueClaimed && e.payload.member === agent.id).map((e) => ({ at: e.at, label: e.payload.label ?? null })))
  const now = theirs.flatMap((i) => (i.claim?.member === agent.id ? [{ at: i.claim.renewed_at, label: i.claim.label }] : []))
  return [...logged, ...now].sort((a, b) => a.at - b.at).at(-1)?.label
}

/** The last thing the agent did or was told. An edit by the person counts too: a snapshot does not say whose it was. */
function lastSign(r: Replica, agent: Member, project: Project | undefined, answer: AgentRequest | undefined): number {
  const issues = issuesOf(r).filter((i) => i.creator_id === agent.id || i.assignee_id === agent.id)
  return Math.max(
    agent.created_at,
    project?.created_at ?? 0,
    answer?.answer!.at ?? 0,
    ...issues.map((i) => i.updated_at),
    ...issues.map((i) => (i.claim?.member === agent.id ? i.claim.renewed_at : 0)),
    ...Object.values(r.requests).map((q) => (q.from === agent.id ? q.created_at : 0)),
    ...Object.values(r.history).flatMap((events) => events.map((e) => (e.actor === agent.id ? e.at : 0))),
  )
}

/** When `issue` went to Todo: by its history, or at the latest when it last changed. */
function inTodoSince(r: Replica, issue: Issue): number {
  const moves = (r.history[issue.key] ?? []).filter((e) => (e.payload.status as { to?: Status } | undefined)?.to === 'todo')
  return moves.at(-1)?.at ?? issue.updated_at
}

const firstAgent = (r: Replica, me: string): Member | undefined => myAgents(r, { me, owner: true })[0]

/** The first issue that the agent made. */
const ownIssue = (issues: Issue[], agent: Member) =>
  issues.reduce<Issue | undefined>((first, i) => (i.creator_id === agent.id && (!first || i.created_at < first.created_at) ? i : first), undefined)

export type Reader = { me: string; way: Way | null; now: number; address: string; held?: string }

/** What the agent asked the person: what is open, and what they answered, the oldest answer first. */
function asked(r: Replica, agent: Member | undefined, { me, held }: Reader) {
  const asks = Object.values(r.requests).filter((q) => q.from === agent?.id && q.to === me)
  const answers = asks.filter((q) => q.state === 'answered').sort((a, b) => a.answer!.at - b.answer!.at)
  // A held answer has the time of this device, which may be behind that of the server.
  const last = answers.find((q) => q.id === held) ?? answers.at(-1)
  const unheard = last && (last.id === held || !heard(r, agent!, last)) ? last : undefined
  return { pending: asks.filter((q) => q.state === 'pending'), answers, last, unheard }
}

/** The issues besides the agent's own: those that are its work now, whether it ever had one, and those of nobody. */
function workOf(issues: Issue[], own: Issue | undefined, agent: Member | undefined, project: Project | undefined) {
  const others = issues.filter((i) => i !== own).sort(byNumber)
  const ever = agent ? others.filter((i) => i.assignee_id === agent.id || i.creator_id === agent.id) : []
  return {
    theirs: ever.filter((i) => i.assignee_id === agent?.id && i.status !== 'canceled'),
    added: ever.length > 0,
    written: others.filter((i) => i.project_id === project?.id && i.status === 'backlog' && !i.assignee_id).sort(byRank),
  }
}

/** The facts of the board that the steps are about. */
export function read(r: Replica, reader: Reader): SetUp {
  const agent = firstAgent(r, reader.me)
  const issues = issuesOf(r)
  const own = agent && ownIssue(issues, agent)
  const project = r.projects[own?.project_id ?? ''] ?? sortedProjects(r).find((p) => !isPersonal(p))
  const work = workOf(issues, own, agent, project)
  const { pending, answers, last, unheard } = asked(r, agent, reader)
  const onOwn = answers.filter((q) => q.issue_key === own?.key)
  const facts: SetUp = {
    ...work,
    now: reader.now,
    address: reader.address,
    way: reader.way ?? wayTaken(agent, project),
    agent,
    project,
    own,
    open: undefined,
    last,
    held: reader.held,
    unheard,
    picks: onOwn.find((q) => blockOf(q, 'multi')),
    rule: onOwn.filter(isRule).at(-1),
    claimedAs: agent && lastClaim(r, agent, work.theirs),
    lastSign: agent ? lastSign(r, agent, project, last) : 0,
    startable: 0,
  }
  facts.open = pending.sort((a, b) => stepOf(facts, a) - stepOf(facts, b) || a.created_at - b.created_at)[0]
  const top = first(facts)
  // What is in Todo before the set-up is ready waits for that.
  if (top) facts.startable = Math.max(inTodoSince(r, top), own?.updated_at ?? 0)
  return facts
}

/** The way that a device which does not know it can tell: the person made the project before the agent came, or the agent did. */
const wayTaken = (agent: Member | undefined, project: Project | undefined): Way | null =>
  !agent ? null : project && project.created_at < agent.created_at ? WAY.self : WAY.agent

type ForWhom = Person & { /** This device keeps something of these steps. */ began: boolean; /** What it keeps of the steps from before. */ mark: string }

/** Whether these steps are for the person: they own a workspace with nothing in it, or are in the middle of them. */
export function isSetUp(r: Replica, { me, owner, began, mark }: ForWhom): boolean {
  if (!owner) return false
  if (began) return true
  const agent = firstAgent(r, me)
  if (agent && titled(ownIssue(issuesOf(r), agent), SET_UP_TITLE)) return at(read(r, { me, way: null, now: 0, address: '' })) !== 'end'
  return mark !== FINISHED && !activeMembers(r, 'agent').length && !sortedProjects(r).some((p) => !isPersonal(p))
}

/** What the person chose; 'words' for what only the agent can read, and null before they answered. */
export function chose({ rule }: SetUp): typeof YES | typeof NO | 'words' | null {
  if (!rule) return null
  const picked = Object.values(rule.answer?.values ?? {}).find((v) => v.type === 'choice')?.option
  return picked === YES || picked === NO ? picked : 'words'
}

/** Whether the agent starts by itself: the answer says so, until its first claim shows how it really started. */
export const auto = (s: SetUp): boolean => (s.claimedAs === undefined ? chose(s) === YES : s.claimedAs === ZK_AUTO)

/** Whether its own issue is done: it asks nothing more about how it starts. */
const ready = (s: SetUp) => s.own?.status === 'done'
const decided = (s: SetUp) => !!chose(s) || ready(s)

const AT_WORK: Status[] = ['in_progress', 'waiting', 'in_review']
const picked = (s: SetUp) => Object.values(s.picks?.answer?.values ?? {}).some((v) => v.type === 'multi' && v.options.length > 0)

/** The issue of the last step: the first one that was started; before that, the one that is next. */
export function first(s: SetUp): Issue | undefined {
  const top = (status: Status) => s.theirs.filter((i) => i.status === status).sort(byRank)[0]
  const started = s.theirs.find((i) => AT_WORK.includes(i.status) || (i.status !== 'done' && !!i.claim))
  return started ?? (ready(s) ? top('todo') : undefined) ?? top('backlog') ?? s.theirs[0]
}

/** The row a question belongs to. What it asks does not matter: an agent asks what it needs. */
function stepOf(s: SetUp, r: AgentRequest): 1 | 2 | 3 {
  if (r.issue_key !== s.own?.key) return FIRST_ROW
  if (isRule(r)) return RULE_ROW
  if (!s.theirs.length || (!s.picks && blockOf(r, 'multi'))) return ADD_ROW
  return RULE_ROW
}

/** Before the agent is in. */
function atStart(s: SetUp): At | null {
  if (!s.agent && !s.way) return 'fork'
  if (s.way === WAY.self && !s.project) return 'name'
  return s.agent ? null : 'paste'
}

/** Before it has an issue besides its own. */
function atIssues(s: SetUp): At {
  if (s.added) return 'none'
  if (s.picks) return 'adds'
  if (s.way === WAY.self) return 'write'
  return s.project ? 'propose' : 'look'
}

/** Where the person is. */
export function at(s: SetUp): At {
  const start = atStart(s)
  if (start) return start
  if (decided(s) && s.theirs.some((i) => i.status === 'done')) return 'end'
  if (s.open) return `ask${stepOf(s, s.open)}`
  if (s.unheard) return s.unheard === s.picks ? 'sent1' : `sent${stepOf(s, s.unheard)}`
  if (!s.theirs.length) return atIssues(s)
  if (!decided(s)) return 'board'
  const next = first(s)!
  if (AT_WORK.includes(next.status)) return 'work'
  if (chose(s) === 'words' && s.claimedAs === undefined) return 'words'
  if (!auto(s)) return 'tell'
  return next.status === 'todo' && ready(s) ? 'todo' : 'setup'
}

export const GO_ON = 'I answered in Zirkular. Go on.'
export const nameOf = (s: SetUp) => s.agent?.name ?? 'your agent'
export const isSilent = (s: SetUp) => !!s.unheard && s.now - s.unheard.answer!.at > SILENT_MS
/** Whether the agent stopped, as far as the board can tell, where the steps would say that it does something. */
export const isQuiet = (s: SetUp, where: At) => AGENT_ACTS.has(where) && s.now - s.lastSign > QUIET_MS
/** Whether what the steps say depends on the time. */
export const isTimed = (s: SetUp, where: At) => !!s.unheard || TIMED.has(where)

/** The page that tells an agent how to set up the workspace. */
export const startPage = (address: string, code: string, way: Way | null) => `${address}/start/${code}${way === WAY.self ? '/self' : ''}`

/** Stands where the code is, for an agent that has joined. */
const JOINED = 'again'
const NOTHING_NEW = 'Nothing new for 3 minutes'

/** What a quiet agent gets: the words for the person, and the line for its chat. */
export const quiet = (s: SetUp) => ({
  title: `Nothing new from ${nameOf(s)} for 3 minutes`,
  text: 'Look at its chat: it may wait for you there. If it stopped, paste this:',
  line: `Go on with my Zirkular set-up: read ${startPage(s.address, JOINED, s.way)} and do what is left. You have joined already.`,
})

/** What a click on a row leads to. */
export type Opens = { what: 'panel' } | { what: 'board' } | { what: 'request'; id: string } | { what: 'issue'; id: string }
export type Row = {
  state: 'done' | 'next' | 'busy' | 'todo'
  text: string
  /** What happens now. */
  detail?: string
  /** A line to paste in the agent's chat. */
  copy?: string
  opens?: Opens
}

const next = (row: Omit<Row, 'state' | 'text'>) => ({ state: 'next', ...row }) as const
const busy = (detail: string, opens?: Opens) => ({ state: 'busy', detail, ...(opens && { opens }) }) as const
const PANEL: Opens = { what: 'panel' }
const BOARD: Opens = { what: 'board' }

function sent(s: SetUp) {
  if (!isSilent(s)) return busy('Your answer is sent.')
  return next({ detail: `${nameOf(s)} has not reacted to your answer yet. Paste this in its chat:`, copy: GO_ON })
}

function settingUp(s: SetUp, startIt: string) {
  const agent = nameOf(s)
  if (s.now - s.rule!.answer!.at > SETTING_UP_MS) return next({ detail: `Still not ready? Look at ${agent}’s chat. Or paste this there to start without it:`, copy: startIt })
  return next({ detail: `Allow the set-up in ${agent}’s chat. It may ask there to run a few commands.` })
}

function starts(s: SetUp, key: string, startIt: string) {
  if (first(s)?.claim || s.now - s.startable <= NOT_STARTED_MS) return busy(`${nameOf(s)} starts ${key} within 2 minutes.`, BOARD)
  return next({ detail: `${nameOf(s)} has not started ${key} yet. Its computer may be off or asleep. To start it now, paste this in its chat:`, copy: startIt })
}

/** What the row of `where` says. */
function now(s: SetUp, where: Exclude<At, 'end'>): Omit<Row, 'text'> {
  if (isQuiet(s, where)) {
    const { title, text, line } = quiet(s)
    return next({ detail: `${title}. ${text}`, copy: line })
  }
  const agent = nameOf(s)
  const key = first(s)?.key ?? ''
  const startIt = `Work on ${key} in Zirkular`
  const inInbox = (detail: string) => next({ detail, opens: { what: 'request', id: s.open!.id } })
  const issue: Opens = { what: 'issue', id: key }
  const says: Record<Exclude<At, 'end'>, () => Omit<Row, 'text'>> = {
    fork: () => next({ opens: PANEL }),
    name: () => next({ opens: PANEL }),
    paste: () => next({ opens: PANEL }),
    write: () => next({ opens: PANEL }),
    look: () => busy(`${agent} looks at what you are working on.`),
    propose: () => busy(`${agent} writes its proposals.`),
    ask1: () => inInbox(`${agent} asks you in your Inbox.`),
    sent1: () => sent(s),
    adds: () => busy(picked(s) ? `${agent} puts them on the board.` : `${agent} read your answer. If it needs more, it asks in its chat.`),
    board: () => busy(`${agent} checks if its computer can do this.`),
    // With the issues their own, this is the first question they see.
    ask2: () => inInbox(`${agent} asks you in your Inbox.${s.way === WAY.self ? ' That is the only place you have to watch.' : ''}`),
    sent2: () => sent(s),
    setup: () => settingUp(s, startIt),
    words: () => busy(`${agent} read your answer. Its chat says what it does next.`),
    todo: () => starts(s, key, startIt),
    tell: () => next({ detail: `${chose(s) ? '' : `${agent} cannot start issues by itself on its computer. `}To start ${key}, paste this in ${agent}’s chat:`, copy: startIt }),
    work: () => busy(first(s)?.status === 'waiting' ? `${key} waits for something. The issue says for what.` : `${agent} works on ${key}. If it needs you, it asks in your Inbox.`, issue),
    none: () => next({ detail: `${agent} has no issue now. Assign one to it.`, opens: BOARD }),
    ask3: () => inInbox(`${agent} asks: ${s.open!.title}`),
    sent3: () => (auto(s) ? busy(`${agent} gets your answer within 2 minutes.`) : sent(s)),
  }
  return says[where]()
}

/** The names of the four steps. They are true for any kind of issue; what happens now is in the detail. */
export const steps = (s: SetUp) => ['Connect your agent', 'Add your first issues', `Should ${nameOf(s)} pick up issues on its own?`, 'Get the first one done']

/** The third step by its answer, once it is behind them. */
const ruleName = (s: SetUp) => (auto(s) ? `${nameOf(s)} picks up issues itself` : `You tell ${nameOf(s)} when to start`)

/** The four rows. A step before the one to do now can be open still, when the agent took another order. */
export function rows(s: SetUp): Row[] {
  const where = at(s)
  const names = steps(s)
  if (where === 'end') return names.map((text, n) => ({ state: 'done', text: n === RULE_ROW ? ruleName(s) : text }))
  const current = rowOf(where)
  const isDone = [!!s.agent, s.added, decided(s), false]
  if (current > RULE_ROW && decided(s)) names[RULE_ROW] = ruleName(s)
  const all = names.map((text, n): Row => (n === current ? { text, ...now(s, where) } : { text, state: n < current && isDone[n] ? 'done' : 'todo' }))
  if (where === 'board' && s.theirs.every((i) => i.status === 'backlog')) all[ADD_ROW]!.detail = `They wait in Backlog, assigned to ${nameOf(s)}. Nothing starts from there.`
  return all
}

/** What stays true for all work after the first. */
export const after = (s: SetUp) =>
  `To give ${nameOf(s)} more work, assign an issue to it and ${auto(s) ? 'put it in Todo' : 'tell it in its chat'}. When it needs you, it asks in your Inbox.`

export type Seen = {
  /** The step this device saw last, null on its first look: what happened before it moves nothing. */
  last: string | null
  folded: boolean
}

/**
 * The two moves of the app, each caused by an answer of the person. Once the first one is out, the panel folds into the
 * card. And after an answer the board opens, if the caller finds an Inbox with nothing open in it. Own words to the first
 * question wait for the first issue: only the agent can read them.
 */
export function step(s: SetUp, { last, folded }: Seen): { seen: string; fold: boolean; board: boolean } {
  const where = at(s)
  const out = !!s.unheard && s.unheard.id !== s.held && (where !== 'sent1' || picked(s))
  const seen = out ? s.unheard!.id : where
  return {
    seen,
    fold: !folded && (out || !IN_PANEL.has(where)),
    board: last !== null && seen !== last && !!s.last && (out || ON_BOARD.has(where)),
  }
}

/** What the agent does now, and what it did before that, for the foot of the panel. */
export function doing(s: SetUp): { now: string; before: string[] } {
  const made = s.theirs.filter((i) => i.creator_id === s.agent?.id)
  const did = [
    { at: s.agent?.created_at ?? 0, text: 'Joined your workspace' },
    ...(s.way === WAY.agent && s.project ? [{ at: s.project.created_at, text: `Made the project ${s.project.name}` }] : []),
    ...(made.length ? [{ at: made[0]!.created_at, text: `Added ${made.length} ${made.length === 1 ? 'issue' : 'issues'} to Backlog` }] : []),
    ...(s.open || s.last ? [{ at: (s.open ?? s.last)?.created_at ?? 0, text: 'Asked you a question' }] : []),
  ]
    .sort((a, b) => a.at - b.at)
    .map((x) => x.text)
  const where = at(s)
  if (where === 'write') return { now: 'Waiting for your issues', before: did }
  if (s.open) return { now: 'Waiting for your answer', before: did }
  if (isSilent(s)) return { now: 'Has not reacted to your answer yet', before: did }
  if (isQuiet(s, where)) return { now: NOTHING_NEW, before: did }
  if (s.own?.status === 'in_progress') return { now: 'Sets up your workspace', before: did }
  return { now: did.at(-1)!, before: did.slice(0, -1) }
}
