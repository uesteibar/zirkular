import { EditorContent } from '@tiptap/react'
import { useEffect, useRef, useState } from 'react'
import { useLocation, useNavigate } from 'react-router'
import { TableTools } from '../editor/TableTools'
import { markdownOf, setMarkdown, useRichEditor } from '../editor/useRichEditor'
import { assignablePeople } from '../replica/agentAccess'
import { personalProject, projectsPersonalFirst } from '../replica/personal'
import { ProjectIcon } from '../ui/ProjectIcon'
import { createIssue } from '../replica/actions'
import { createRecurrence } from '../replica/recurrenceActions'
import { api } from '../api'
import { pendingOf, restorePending, uploadPending, useUploads } from '../replica/fileActions'
import { sortPending } from '../replica/files'
import { COMPLEXITY_LABEL, sortedProjects, STATUS_LABEL } from '../replica/select'
import { useReplica } from '../replica/store'
import { askWaitingNote, dismissWaitingAsk, useWaitingAsk, WAITING } from '../replica/waiting'
import { useSession } from '../session'
import type { Complexity, Status } from '../replica/types'
import { Chevron, Icon, StatusIcon } from '../ui/icons'
import { pickFiles } from '../ui/pickFiles'
import { openMenu, type MenuConfig } from '../ui/menu'
import { Av } from '../ui/people'
import { openDayPicker } from '../ui/DueDatePicker'
import { openRepeat } from '../ui/RepeatPicker'
import { dueWrite, isoDay } from '../ui/dueDate'
import { useNow } from '../ui/time'
import { dayTitle } from '../views/daily/days'
import { useEscape } from '../ui/useEscape'
import { useUi } from '../ui/state'
import { recurrenceToast, showToast } from '../ui/toast'
import { GoneFiles } from '../views/GoneFiles'
import { filtersOf } from '../views/saved/page'
import { endUndiscard, showsNewIssue } from '../views/unsent'
import { DueFromWords, DueSaid, RepeatFromWords, RepeatSaid } from './DueFromWords'
import { assigneeItems, complexityItems, epicItems, labelItems, NONE, pickAssignee, statusItems } from './issueMenus'
import { defaultAssignee, firstDay, freshPicks, keptPicks, recurrenceOf, startOf, type Asked, type Picks, type Start } from './newIssue'
import { NewIssueFiles } from './NewIssueFiles'
import { NewIssueTitle } from './NewIssueTitle'
import { isAt, issueAt, issuesPageAt, path, projectAt, ROUTE } from './routes'
import { useKeptNewIssue } from './useKeptNewIssue'
import { chipTitle, useNewIssueChords } from './newIssueChords'
import { onMac } from './appWindow'
import { useNewIssueWords, useWordMarks } from './useNewIssueWords'
import { workspaceLeft } from './workspace'

/** The dialog offers the open statuses; canceled is for existing issues. */
const MODAL_STATUS_COUNT = 5
const WAITING_FOR_UPLOADS = 'Waiting for uploads to finish'
const EACH_PERIOD = 'Each period makes a copy in Todo, due that day.'

let dialogs = 0

type ModalMenu = 'status' | 'assignee' | 'project' | 'epic' | 'labels' | 'complexity'

/** Closes the Waiting prompt when it is New issue that asked. */
function dismissOwnAsk() {
  const ask = useWaitingAsk.getState().ask
  if (ask && 'title' in ask) dismissWaitingAsk()
}

/** The page the dialog opens from decides the project. */
function useOrigin() {
  const { pathname } = useLocation()
  const view = useReplica((s) => s.view)
  // Outside a project the issue goes to the personal one, when there is one.
  const me = useSession((s) => s.member?.id)
  const first = (me ? personalProject(view.projects, me)?.id : undefined) ?? sortedProjects(view)[0]?.id ?? ''
  const issue = issueAt(pathname)
  const project = projectAt(pathname) ?? (issue ? view.issues[issue]?.project_id : undefined) ?? first
  return view.projects[project] ? project : first
}

/** ⌘↵ or Ctrl+↵ creates the issue from anywhere in the dialog. An Enter that an editor already prevented is left alone. */
function useSubmitShortcut(create: { current: () => unknown }) {
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Enter' && (e.metaKey || e.ctrlKey) && !e.defaultPrevented) {
        // Taken already: the Enter that answered the Waiting prompt.
        e.preventDefault()
        void create.current()
      }
    }
    document.addEventListener('keydown', onKey)
    return () => document.removeEventListener('keydown', onKey)
  }, [create])
}

export function NewIssue() {
  const opener = useUi((s) => s.newIssue)
  if (!opener) return null
  const { status, project, due: day, pick, lane, repeat } = opener
  return <Dialog asked={{ status, day, lane, pick }} project={project} repeatFirst={!!repeat} />
}

/** What the filters of the page on screen give an issue of `project`; nothing for one of another project, or on another page. */
function startHere(pathname: string, project: string, me: string): Start {
  const page = issuesPageAt(pathname)
  if (page?.projectId !== project) return {}
  return startOf(useReplica.getState().view, { projectId: project, filters: filtersOf(page), me, today: isoDay(new Date()) })
}

/**
 * The day in `asked` comes from Daily: the day it showed, and the due date the issue starts with.
 * Set to repeat, the dialog has no due date of its own: each copy is due on its period's day.
 * `repeatFirst` opens the Repeat picker at once: a new recurring issue.
 */
function Dialog({ asked, project: lanesProject, repeatFirst }: { asked: Asked; /** A project lane asks for its own project. */ project?: string; repeatFirst: boolean }) {
  const found = useOrigin()
  const into = lanesProject ?? found
  const navigate = useNavigate()
  const { pathname } = useLocation()
  const me = useSession((s) => s.member?.id)
  const view = useReplica((s) => s.view)
  const title = useRef<HTMLTextAreaElement>(null)
  const repeatChip = useRef<HTMLButtonElement>(null)
  // The files this dialog uploads wait for its issue under this name.
  const [scope] = useState(() => `new-issue-${++dialogs}`)
  const kept = useKeptNewIssue(scope)
  const { saved } = kept
  /** What a dialog with no draft behind it starts with. */
  const fresh = (): Picks => freshPicks({ project: into, assignee: defaultAssignee(pathname, me), asked, start: startHere(pathname, into, me ?? '') })
  const [draft, setDraft] = useState<Picks>(() => (saved ? keptPicks(saved, fresh(), asked, view) : fresh()))
  const [old, setOld] = useState(!!saved)
  const today = isoDay(new Date(useNow()))
  const [busy, setBusy] = useState(false)
  const [text, setText] = useState(saved?.title ?? '')
  const [description, setDescription] = useState(saved?.description ?? '')
  const uploading = useUploads((s) => s.items.some((u) => u.issue_key === scope))
  const uploadingNow = useRef(uploading)
  uploadingNow.current = uploading
  const files = useUploads((s) => s.pending)
  const { extensions, answer } = useWordMarks()
  const editor = useRichEditor({
    content: saved?.description ?? '',
    label: 'Description',
    placeholder: 'Add a description',
    onChange: setDescription,
    // The editor prevents the default of every Enter, so the document shortcut never sees ⌘↵ or Ctrl+↵ typed here.
    onSubmit: () => void createRef.current(),
    uploader: (file, inline) => uploadPending(scope, file, inline),
    extensions,
  })
  const editorNow = useRef(editor)
  editorNow.current = editor
  // Labels made in the dialog exist on the server only once the issue is created.
  const extraLabels = useRef<string[]>(saved?.extraLabels ?? [])
  const now = useRef(draft)
  now.current = draft

  // A picture taken out of the text is not on the issue, and words may then set a repeat again.
  const attached = uploading || sortPending(Object.values(files).filter((f) => f.scope === scope), description).link.length > 0
  const words = useNewIssueWords({
    editor,
    answer,
    title: text,
    dueChoice: draft.dueChoice,
    repeatChoice: draft.repeatChoice,
    change: (to) => setDraft((d) => ({ ...d, ...to(d) })),
    attached,
    today,
  })
  const { due, repeat } = words
  /** What is on screen, as its draft keeps it. */
  const shown = () => {
    const { due, repeat } = words.sending()
    return { ...now.current, due, repeat, title: text, extraLabels: extraLabels.current }
  }

  // Kept as it changes: a reload runs nothing on its way out.
  useEffect(() => {
    kept.keep({ ...shown(), description })
  }, [text, description, draft, due, repeat, files]) // eslint-disable-line react-hooks/exhaustive-deps

  useEffect(() => {
    if (editor && saved) void kept.dropGone(editor)
  }, [editor]) // eslint-disable-line react-hooks/exhaustive-deps

  useEffect(() => {
    title.current?.focus()
    if (repeatFirst && !saved?.repeat && repeatChip.current) openRepeatPicker(repeatChip.current)
    // The days a picked repeat showed when it was written may be past.
    const rule = saved && draft.repeatChoice.own
    if (rule) {
      api
        .previewRecurrence({ text: rule.text, ...(rule.tz ? { tz: rule.tz } : {}) })
        .then((preview) =>
          setDraft((d) => (d.repeatChoice.own?.text === rule.text ? { ...d, repeatChoice: { ...d.repeatChoice, own: { ...d.repeatChoice.own, preview } } } : d)),
        )
        .catch(() => {})
    }
    // Opens once, with the dialog.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [])
  // The prompt goes with the dialog that asked: it has nothing to create after it.
  useEffect(() => dismissOwnAsk, [])

  const close = () => useUi.getState().closeNewIssue()
  const attach = async () => {
    // A picture chosen with the button is attached like any file: only a paste or a drop puts it in the text.
    await Promise.all((await pickFiles()).map((f) => uploadPending(scope, f, false)))
  }
  // What the last try in Waiting was sent with, so that a failed one does not have to be typed again.
  const lastNote = useRef('')
  // A create that waits for the server to read a repeat: a second press adds nothing.
  const reading = useRef(false)
  /** Resolves once the words that set a repeat are read, to false when the dialog was closed first. */
  const read = async () => {
    reading.current = true
    setBusy(true)
    const here = await words.read()
    reading.current = false
    setBusy(false)
    return here
  }
  const sendable = () => !!words.sending().title && !uploadingNow.current
  const create = async () => {
    if (!sendable() || busy || reading.current) return
    // After a switch this dialog is gone: one open now, the flash, the page and the toasts are the other workspace's.
    const left = workspaceLeft()
    if (words.unread() && !((await read()) && sendable())) return
    const { title, repeat } = words.sending()
    // A recurrence has no status.
    if (!repeat && now.current.status === WAITING) {
      return askWaitingNote({ title, note: lastNote.current, send: (note) => submit(left, (lastNote.current = note)) })
    }
    await submit(left)
  }
  /** Resolves to whether it was made. */
  const submit = async (left: () => boolean, note?: string) => {
    if (left()) return false
    setBusy(true)
    const d = now.current
    const { title, due, repeat } = words.sending()
    // Only now does a create go out: the Waiting prompt before it is none.
    endUndiscard()
    const what = { kind: repeat ? ('recurrence' as const) : ('issue' as const), project: d.project, title }
    const description = editorNow.current ? markdownOf(editorNow.current) : ''
    const waiting = pendingOf(scope)
    // A create the server refused may name a file that expired.
    const failed = () => {
      setBusy(false)
      if (editorNow.current) void kept.dropGone(editorNow.current)
    }
    // The issue takes the pictures the text still shows and the files attached; the rest were taken back.
    if (repeat) {
      const fields = { title, description, assignee: d.assignee, epic: d.epic, complexity: d.complexity, labels: d.labels }
      const body = recurrenceOf(repeat, fields)
      const made = await createRecurrence(d.project, body, undefined, kept.refused, kept.creating(what, body))
      if (made) kept.made(waiting, [])
      if (left()) return !!made
      if (!made) {
        failed()
        return false
      }
      close()
      const first = firstDay(repeat.preview)
      showToast(`Recurring issue created${first ? ` · first copy ${dayTitle(first, today)}` : ''}`, 'repeat', () => void navigate(path.recurrence(d.project, made.id)), 'Open', recurrenceToast(made.id))
      return true
    }
    const { link } = sortPending(waiting, description)
    const body = {
      project_id: d.project,
      title,
      description,
      status: d.status,
      ...(note ? { note } : {}),
      assignee_id: d.assignee,
      epic_id: d.epic,
      ...(d.complexity ? { complexity: d.complexity } : {}),
      labels: d.labels,
      ...(due ? dueWrite(due, false) : {}),
      ...(link.length ? { files: link } : {}),
    }
    const sendKey = kept.creating(what, body)
    const key = await createIssue(body, undefined, async () => {
      kept.refused()
      // After a switch the server asked would be the other workspace's.
      if (left() || !editorNow.current) return false
      // A file that is gone is why: the note says it, and the server's words are for agents.
      return kept.dropGone(editorNow.current, waiting.filter((f) => link.includes(f.id)))
    }, sendKey)
    if (!key) {
      if (!left()) failed()
      return false
    }
    kept.made(waiting, link)
    if (left()) return true
    close()
    useUi.getState().setFlash(key)
    if (projectAt(pathname) !== d.project && !isAt(ROUTE.all, pathname) && !isAt(ROUTE.my, pathname)) void navigate(path.project(d.project))
    showToast(`${key} created`)
    return true
  }
  const createRef = useRef(create)
  createRef.current = create

  useEscape(close)
  useSubmitShortcut(createRef)

  const set = (patch: Partial<Picks>) => setDraft((d) => ({ ...d, ...patch }))
  /** The dialog as it opens with no draft. */
  const clear = () => {
    setOld(false)
    setText('')
    editorNow.current?.commands.clearContent(true)
    setDescription('')
    extraLabels.current = []
    setDraft(fresh())
    title.current?.focus()
  }
  /** Start clean: the draft goes, with an Undo. */
  const discard = () => {
    kept.discard({ ...shown(), description })
    clear()
  }

  // The issue of the create this draft was sent with showed up, and nothing here was changed.
  useEffect(() => {
    if (!kept.arrived) return
    const what = saved?.creating?.kind === 'recurrence' ? 'This recurring issue' : kept.arrived
    kept.alreadyMade()
    clear()
    dismissOwnAsk()
    showToast(`${what} was already created`)
  }, [kept.arrived]) // eslint-disable-line react-hooks/exhaustive-deps

  // Undo of a discard, while this dialog is open: what was written since stays with it.
  const takeIn = useRef<Parameters<typeof showsNewIssue>[0]>(null!)
  takeIn.current = (back, together) => {
    const editor = editorNow.current!
    const since = { ...shown(), description: markdownOf(editor), files: pendingOf(scope) }
    const all = together(back, since)
    restorePending(scope, all.files)
    extraLabels.current = all.extraLabels
    setText(all.title)
    setMarkdown(editor, all.description)
    setDescription(all.description)
    setDraft(keptPicks(all, fresh(), {}, view))
    setOld(true)
  }
  const ready = !!editor && !busy
  useEffect(() => {
    if (ready) return showsNewIssue((back, together) => takeIn.current(back, together))
  }, [ready])
  const openRepeatPicker = (anchor: Element) => openRepeat(anchor, { kind: 'draft', value: words.sending().repeat, onChoose: words.onRepeat })
  const live = () => useReplica.getState().view
  const open = (kind: ModalMenu, anchor: Element, extra?: Partial<MenuConfig>) => {
    const base = { sig: 'ni-' + kind, kind: 'pick' as const }
    const cfg: Record<ModalMenu, MenuConfig> = {
      status: {
        ...base,
        title: 'Status',
        items: statusItems().slice(0, MODAL_STATUS_COUNT),
        selected: () => [now.current.status],
        placeholder: 'Status…',
        onPick: (v) => set({ status: v as Status }),
      },
      assignee: {
        ...base,
        title: 'Assignee',
        items: assigneeItems(live(), now.current.project),
        selected: () => [now.current.assignee ?? NONE],
        placeholder: 'Assign to…',
        onPick: (v) => pickAssignee(v, (assignee) => set({ assignee })),
      },
      project: {
        ...base,
        title: 'Project',
        items: projectsPersonalFirst(live(), useSession.getState().member!.id).map((p) => ({ id: p.id, label: p.name, lead: <ProjectIcon id={p.id} size="sm" /> })),
        selected: () => [now.current.project],
        placeholder: 'Project…',
        // An epic belongs to one project, so a new project clears it.
        onPick: (v) => {
          if (v === now.current.project) return set({})
          const who = assignablePeople(live(), v)
          const keep = !who || who.some((m) => m.id === now.current.assignee)
          set({ project: v, epic: null, ...(keep ? {} : { assignee: null }) })
        },
      },
      epic: {
        ...base,
        title: 'Epic',
        items: epicItems(live(), now.current.project),
        selected: () => [now.current.epic ?? NONE],
        placeholder: 'Epic…',
        onPick: (v) => set({ epic: v || null }),
      },
      complexity: {
        ...base,
        title: 'Complexity',
        items: complexityItems(),
        selected: () => [now.current.complexity ?? NONE],
        placeholder: 'Complexity…',
        onPick: (v) => set({ complexity: (v || null) as Complexity | null }),
      },
      labels: {
        ...base,
        title: 'Labels',
        multi: true,
        items: labelItems(live()),
        itemsNow: () => [...labelItems(live()), ...labelItems({ ...live(), labels: extraLabels.current })],
        selected: () => now.current.labels,
        placeholder: 'Add labels…',
        onPick: (v) => {
          const d = now.current
          set({ labels: d.labels.includes(v) ? d.labels.filter((l) => l !== v) : [...d.labels, v] })
        },
        onCreate: (name) => {
          extraLabels.current.push(name)
          set({ labels: [...now.current.labels, name] })
        },
      },
    }
    openMenu(anchor, { ...cfg[kind], ...extra })
  }
  const modal = useNewIssueChords(open)

  const project = view.projects[draft.project]
  const epic = draft.epic ? view.epics[draft.epic] : undefined
  const assignee = draft.assignee ? view.members[draft.assignee] : undefined
  const repeats = repeat.repeat
  const repeatDue = repeats ? firstDay(repeats.preview) : null
  const chip = (kind: ModalMenu, className = '') => ({
    className: 'chip' + className,
    title: chipTitle(kind, onMac()),
    'data-menu': 'ni-' + kind,
    onClick: (e: { currentTarget: Element }) => open(kind, e.currentTarget),
  })
  return (
    <>
      <div className="scrim" onClick={close} />
      <div ref={modal} className="modal" role="dialog" aria-modal="true" aria-label="New issue">
        <div className="modal-h">
          <button {...chip('project')} title={chipTitle('project', onMac(), project?.name)}>
            <ProjectIcon id={draft.project} />
            <span className="ni-proj">{project?.name}</span>
            <Icon name="chevron-down" size="sm" />
          </button>
          <Chevron open={false} small />
          <span className="ni-title">{repeats ? 'New recurring issue' : 'New issue'}</span>
        </div>
        <NewIssueTitle
          field={title}
          value={text}
          words={words.titled}
          onChange={(to) => {
            words.onTitle(text, to)
            setText(to)
          }}
          onWords={words.onWords}
        />
        <EditorContent editor={editor} id="ni-desc" className="desc ed-desc" />
        <TableTools editor={editor} />
        <NewIssueFiles scope={scope} />
        <GoneFiles names={kept.gone} />
        <div className="modal-chips">
          {!repeats && (
            <button {...chip('status')}>
              <StatusIcon status={draft.status} />
              {STATUS_LABEL[draft.status]}
            </button>
          )}
          <button {...chip('assignee')}>
            <Av member={assignee} size="s16" />
            {assignee ? assignee.short : 'Assignee'}
          </button>
          <button {...chip('epic', epic ? '' : ' muted')}>
            <Icon name="layers" />
            {epic ? epic.name : 'Epic'}
          </button>
          <button {...chip('complexity', draft.complexity ? '' : ' muted')}>
            <Icon name="gauge" />
            {draft.complexity ? COMPLEXITY_LABEL[draft.complexity] : 'Complexity'}
          </button>
          {draft.labels.map((l) => (
            <button key={l} {...chip('labels')}>
              <span className="dot" />
              {l}
            </button>
          ))}
          <button {...chip('labels', draft.labels.length ? '' : ' muted')}>
            <Icon name="plus" />
            {draft.labels.length ? '' : 'Label'}
          </button>
          {repeats ? (
            repeatDue && (
              <span className="chip" title="The first copy is due this day">
                <Icon name="calendar" />
                Due {dayTitle(repeatDue, today)}
              </span>
            )
          ) : (
            <DueFromWords
              now={due}
              today={today}
              tabAccepts={words.tabAccepts === 'due'}
              onOpen={(chip) => openDayPicker(chip, due.due, words.onDue)}
              onAccept={() => words.onWords({ of: 'due', kind: 'offer' })}
              onRefuse={() => words.onRefuse('due')}
            />
          )}
          <RepeatFromWords
            chip={repeatChip}
            now={repeat}
            tabAccepts={words.tabAccepts === 'repeat'}
            onOpen={openRepeatPicker}
            onAccept={() => words.onWords({ of: 'repeat', kind: 'offer' })}
            onRefuse={() => words.onRefuse('repeat')}
          />
        </div>
        <DueSaid now={due} text={words.text} today={today} />
        <RepeatSaid now={repeat} text={words.text} />
        <div className="modal-f">
          {!repeats && (
            <button type="button" className="attach" onClick={() => void attach()} aria-label="Attach file" data-tip="Attach file">
              <Icon name="paperclip" />
            </button>
          )}
          <span className="hint" id="ni-hint" role="status">
            {uploading ? WAITING_FOR_UPLOADS : repeats ? EACH_PERIOD : assignee?.kind === 'agent' ? `${assignee.short} sees it in its next feed read.` : ''}
          </span>
          {old && (
            <button type="button" className="btn ghost draft-discard" onClick={discard}>
              Discard draft
            </button>
          )}
          <button className="btn" onClick={close}>
            Cancel
          </button>
          <button className="btn primary" onClick={() => void create()} disabled={busy || uploading || !text.trim()} title={uploading ? WAITING_FOR_UPLOADS : undefined}>
            {uploading ? 'Uploading…' : <>{repeats ? 'Create recurring issue' : 'Create issue'} <kbd className="key-hint">⌘↵</kbd></>}
          </button>
        </div>
      </div>
    </>
  )
}

