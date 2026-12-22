import { useEffect, useRef, useState } from "react";
import { useNavigate } from "react-router";
import { createProject } from "../replica/actions";
import { useReplica } from "../replica/store";
import { useUi } from "../ui/state";
import { showToast } from "../ui/toast";
import { useEscape } from "../ui/useEscape";
import { removeProject } from "../views/removeProject";
import { cleanKey, KEY_MAX, KEY_MIN, suggestKey, validKey } from "./projectKey";
import { path } from "./routes";

export function NewProjectDialog() {
  const open = useUi((s) => s.newProject);
  return open ? <NewProject /> : null;
}

function NewProject() {
  const navigate = useNavigate();
  const [name, setName] = useState("");
  // Until the key is typed by hand it follows the name.
  const [typed, setTyped] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const nameIn = useRef<HTMLInputElement>(null);
  const key = typed ?? suggestKey(name);
  const ready = !!name.trim() && validKey(key);

  useEffect(() => nameIn.current?.focus(), []);
  const close = () => useUi.getState().setNewProject(false);
  useEscape(close);

  const create = async () => {
    if (!ready || busy) return;
    setBusy(true);
    const id = await createProject(name.trim(), key);
    if (!id) return setBusy(false);
    close();
    void navigate(path.project(id));
    showToast(`${key} created`);
  };
  const onEnter = (e: React.KeyboardEvent) => {
    if (e.key !== "Enter") return;
    e.preventDefault();
    void create();
  };

  return (
    <>
      <div className="scrim" onClick={close} />
      <div
        className="modal modal-sm"
        role="dialog"
        aria-modal="true"
        aria-label="New project"
      >
        <div className="modal-h">
          <span>New project</span>
        </div>
        <input
          className="title-in"
          id="np-name"
          ref={nameIn}
          value={name}
          onChange={(e) => setName(e.target.value)}
          onKeyDown={onEnter}
          placeholder="Project name"
          autoComplete="off"
        />
        <label className="key-row">
          <span>Key</span>
          <input
            id="np-key"
            className="key-in"
            value={key}
            onChange={(e) => setTyped(cleanKey(e.target.value))}
            onKeyDown={onEnter}
            placeholder="KEY"
            maxLength={KEY_MAX}
            autoComplete="off"
            spellCheck={false}
          />
          <span className="key-note">
            {KEY_MIN} to {KEY_MAX} letters. Issues are numbered from it (
            {key || "KEY"}-1). It cannot be changed later.
          </span>
        </label>
        <div className="modal-f">
          <span style={{ flex: 1 }} />
          <button className="btn" onClick={close}>
            Cancel
          </button>
          <button
            className="btn primary"
            id="np-create"
            disabled={!ready || busy}
            onClick={() => void create()}
          >
            Create project <kbd className="key-hint">↵</kbd>
          </button>
        </div>
      </div>
    </>
  );
}

export function DeleteProjectDialog() {
  const id = useUi((s) => s.confirmDelete);
  const project = useReplica((s) => (id ? s.view.projects[id] : undefined));
  return project ? <ConfirmDelete id={project.id} /> : null;
}

function ConfirmDelete({ id }: { id: string }) {
  const navigate = useNavigate();
  const project = useReplica((s) => s.view.projects[id])!;
  const count = useReplica(
    (s) =>
      Object.values(s.view.issues).filter((i) => i.project_id === id).length,
  );
  const close = () => useUi.getState().setConfirmDelete(null);
  useEscape(close);
  const go = () => {
    close();
    removeProject(id, navigate);
  };
  return (
    <>
      <div className="scrim" onClick={close} />
      <div
        className="modal modal-sm dialog-sheet"
        role="alertdialog"
        aria-modal="true"
        aria-label="Delete project"
      >
        <div className="confirm-body">
          <h3>Delete {project.name}?</h3>
          <p>
            {count === 0 ? (
              <>
                <b>{project.key}</b> has no issues.
              </>
            ) : (
              <>
                <b>{project.key}</b> and its {count}{" "}
                {count === 1 ? "issue" : "issues"} will be deleted, with their
                comments and requests.
              </>
            )}{" "}
            The key {project.key} cannot be used again.
          </p>
        </div>
        <div className="modal-f">
          <span style={{ flex: 1 }} />
          <button className="btn" onClick={close} autoFocus>
            Cancel
          </button>
          <button className="btn danger" id="dp-confirm" onClick={go}>
            Delete project
          </button>
        </div>
      </div>
    </>
  );
}
