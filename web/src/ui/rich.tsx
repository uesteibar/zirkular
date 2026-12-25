import { Fragment, type ReactNode } from 'react'
import { FileMedia } from './file-media'
import { IssueRef } from './issue-ref'
import { Mention } from './people'
import { parseMarkdown, type Block, type Inline } from './markdown'

const inline = (nodes: Inline[]): ReactNode =>
  nodes.map((n, k) => {
    switch (n.t) {
      case 'text':
        return <Fragment key={k}>{n.text}</Fragment>
      case 'br':
        return <br key={k} />
      case 'strong':
        return <strong key={k}>{inline(n.children)}</strong>
      case 'em':
        return <em key={k}>{inline(n.children)}</em>
      case 'code':
        return <code key={k}>{n.text}</code>
      case 'link':
        return (
          <a key={k} href={n.href} target="_blank" rel="noreferrer noopener">
            {inline(n.children)}
          </a>
        )
      case 'mention':
        return <Mention key={k} id={n.id} />
      case 'issue':
        return <IssueRef key={k} issueKey={n.key} />
      case 'file':
        return <FileMedia key={k} id={n.id} alt={n.alt} />
    }
  })

function block(b: Block, k: number): ReactNode {
  switch (b.t) {
    case 'p':
      return <p key={k}>{inline(b.children)}</p>
    case 'h':
      return (
        <p key={k} className="md-h">
          <strong>{inline(b.children)}</strong>
        </p>
      )
    case 'ul':
    case 'ol': {
      const items = b.items.map((it, i) => (
        <li key={i}>
          {inline(it)}
          {b.nested?.[i]?.map(block)}
        </li>
      ))
      return b.t === 'ol' ? (
        <ol key={k} className="md-list" start={b.start}>
          {items}
        </ol>
      ) : (
        <ul key={k} className="md-list">
          {items}
        </ul>
      )
    }
    case 'tasks':
      return (
        <ul key={k} className="md-list md-tasks">
          {b.items.map((it, i) => (
            <li key={i} data-checked={it.checked}>
              <input type="checkbox" checked={it.checked} disabled aria-label={it.checked ? 'Done' : 'Not done'} />
              <div>
                <span>{inline(it.children)}</span>
                {it.nested?.map(block)}
              </div>
            </li>
          ))}
        </ul>
      )
    case 'table': {
      const cells = (row: Inline[][], Cell: 'th' | 'td') =>
        row.map((c, i) => (
          <Cell key={i} style={{ textAlign: b.align[i] ?? undefined }}>
            <div>{inline(c)}</div>
          </Cell>
        ))
      return (
        <div key={k} className="md-table">
          <table>
            <thead>
              <tr>{cells(b.head, 'th')}</tr>
            </thead>
            <tbody>
              {b.rows.map((row, i) => (
                <tr key={i}>{cells(row, 'td')}</tr>
              ))}
            </tbody>
          </table>
        </div>
      )
    }
    case 'hr':
      return <hr key={k} className="md-hr" />
    case 'quote':
      return (
        <blockquote key={k} className="md-quote">
          {inline(b.children)}
        </blockquote>
      )
    case 'pre':
      return (
        <pre key={k} className="md-pre" data-lang={b.lang}>
          {b.text}
        </pre>
      )
  }
}

/** Markdown with `@{id}` mentions, rendered as React nodes (no raw HTML anywhere). */
export function Rich({ text }: { text: string }) {
  return <>{parseMarkdown(text).map(block)}</>
}
