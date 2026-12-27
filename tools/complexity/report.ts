// The result as Markdown, to read in a terminal or paste into a pull request.
import type { Result } from "./check.ts";
import type { Finding, Kind } from "./compare.ts";

export const failuresIn = (result: Result): Result["findings"] =>
  result.findings.filter((finding) => finding.kind !== "was-over");

export const verdictOf = (result: Result): "passed" | "failed" => (failuresIn(result).length ? "failed" : "passed");

const counted = (count: number, one: string, many = `${one}s`): string => `${count} ${count === 1 ? one : many}`;

const signed = (change: number): string => (change > 0 ? `+${change}` : `${change}`);

function summary(result: Result): string {
  const failures = failuresIn(result).length;
  const wasOver = result.findings.length - failures;
  const gaps = new Set(result.gaps.map((gap) => gap.path)).size;
  const net = result.files.reduce((sum, file) => sum + file.after - file.before, 0);
  const parts = [
    failures ? counted(failures, "failure") : "no failures",
    `${wasOver} over a limit before and not worse`,
    `${result.simpler.length} simpler`,
    `net cognitive ${signed(net)}`,
  ];
  if (gaps) parts.push(`${counted(gaps, "file")} measured with gaps`);
  return parts.join(", ");
}

function verdictLine(result: Result): string {
  const { ref, commit } = result.base;
  return `**Complexity ${verdictOf(result)}**: ${summary(result)} (against \`${ref}\` at ${commit.slice(0, 8)}).`;
}

/** Inside a code span inside a table cell. */
function code(text: string): string {
  const cell = text.replace(/\s+/g, " ").replaceAll("|", "\\|");
  return cell.includes("`") ? `\`\` ${cell} \`\`` : `\`${cell}\``;
}

const row = (cells: (string | number)[]): string => `| ${cells.join(" | ")} |`;

function table(title: string, heads: string[], rows: (string | number)[][]): string[] {
  if (!rows.length) return [];
  return ["", `## ${title}`, "", row(heads), row(heads.map(() => "---")), ...rows.map(row)];
}

const COLUMNS = ["Where", "Function", "Measure", "Value", "Limit", "Before"];
const WHY: Record<Kind, string> = { "new-over-limit": "new", "got-worse": "got worse", "was-over": "was over" };

const cells = (finding: Finding & { path: string }): (string | number)[] => [
  code(`${finding.path}:${finding.line}`),
  code(finding.name),
  finding.metric,
  finding.value,
  finding.limit,
  finding.before ?? "-",
];

const pending = ({ uncommitted }: Result): string[] =>
  uncommitted.length
    ? ["", `**Not committed yet**: ${uncommitted.map(code).join(", ")}. Commit before you open the PR, or it goes out without this.`]
    : [];

export function markdown(result: Result): string {
  const failures = failuresIn(result);
  const wasOver = result.findings.filter((finding) => finding.kind === "was-over");
  const lines = [
    verdictLine(result),
    ...pending(result),
    ...table(
      "Failures",
      [...COLUMNS, "Why"],
      failures.map((finding) => [...cells(finding), WHY[finding.kind]]),
    ),
    ...table("Over a limit before, not worse", COLUMNS, wasOver.map(cells)),
    ...table(
      "Net change in cognitive complexity",
      ["File", "Before", "After", "Change"],
      result.files.map((file) => [code(file.path), file.before, file.after, signed(file.after - file.before)]),
    ),
  ];
  if (result.gaps.length) {
    lines.push("", "## Measured with gaps", "", "The grammar could not read all of these, so read them yourself.", "");
    lines.push(...result.gaps.map((gap) => `- ${code(`${gap.path}:${gap.line}`)} (${gap.side})`));
  }
  return `${lines.join("\n")}\n`;
}
