/** A part of one changed line: changed fragments are highlighted inside the line as well. */
export interface InlineSegment {
  text: string;
  changed: boolean;
}

export interface LineDiffHighlights {
  /** flags for the lines of the old text */
  oldChanged: boolean[];
  /** flags for the lines of the new text */
  newChanged: boolean[];
  /** segments of the old lines; null for unchanged lines or when no finer diff is useful */
  oldInline: (InlineSegment[] | null)[];
  /** segments of the new lines; null for unchanged lines or when no finer diff is useful */
  newInline: (InlineSegment[] | null)[];
}

/** Lines of a SQL text for display/diff; CRLF and CR line endings are normalized to LF. */
export function splitSqlLines(text: string): string[] {
  return text.replace(/\r\n?/g, '\n').split('\n');
}

/**
 * Line-level diff between the old and the new SQL text. Changed lines are marked on both sides (a replaced line is
 * removed in {@code oldChanged} and added in {@code newChanged}). The common prefix and suffix are skipped before the
 * LCS, so a one-line change in a large routine stays cheap; if the changed middle is too large, all its lines are
 * marked as changed instead.
 */
export function diffLineHighlights(oldText: string, newText: string): LineDiffHighlights {
  const oldLines = splitSqlLines(oldText);
  const newLines = splitSqlLines(newText);
  const oldChanged = new Array<boolean>(oldLines.length).fill(false);
  const newChanged = new Array<boolean>(newLines.length).fill(false);

  let start = 0;
  while (start < oldLines.length && start < newLines.length && oldLines[start] === newLines[start]) {
    start++;
  }
  let oldEnd = oldLines.length;
  let newEnd = newLines.length;
  while (oldEnd > start && newEnd > start && oldLines[oldEnd - 1] === newLines[newEnd - 1]) {
    oldEnd--;
    newEnd--;
  }

  const oldMiddle = oldLines.slice(start, oldEnd);
  const newMiddle = newLines.slice(start, newEnd);
  const markAll = () => {
    for (let i = 0; i < oldMiddle.length; i++) {
      oldChanged[start + i] = true;
    }
    for (let j = 0; j < newMiddle.length; j++) {
      newChanged[start + j] = true;
    }
  };
  if (oldMiddle.length === 0 || newMiddle.length === 0) {
    markAll();
    return finishDiff(oldLines, newLines, oldChanged, newChanged);
  }
  if (oldMiddle.length * newMiddle.length > 4_000_000) {
    markAll();
    return finishDiff(oldLines, newLines, oldChanged, newChanged);
  }

  const rows = oldMiddle.length;
  const cols = newMiddle.length;
  const lcs: Int32Array[] = Array.from({ length: rows + 1 }, () => new Int32Array(cols + 1));
  for (let i = rows - 1; i >= 0; i--) {
    for (let j = cols - 1; j >= 0; j--) {
      lcs[i][j] = oldMiddle[i] === newMiddle[j]
        ? lcs[i + 1][j + 1] + 1
        : Math.max(lcs[i + 1][j], lcs[i][j + 1]);
    }
  }

  let i = 0;
  let j = 0;
  while (i < rows && j < cols) {
    if (oldMiddle[i] === newMiddle[j]) {
      i++;
      j++;
    } else if (lcs[i + 1][j] >= lcs[i][j + 1]) {
      oldChanged[start + i] = true;
      i++;
    } else {
      newChanged[start + j] = true;
      j++;
    }
  }
  while (i < rows) {
    oldChanged[start + i] = true;
    i++;
  }
  while (j < cols) {
    newChanged[start + j] = true;
    j++;
  }
  return finishDiff(oldLines, newLines, oldChanged, newChanged);
}

/** Adds word-level highlighting inside paired changed lines of equal-sized changed blocks. */
function finishDiff(oldLines: string[], newLines: string[], oldChanged: boolean[],
                    newChanged: boolean[]): LineDiffHighlights {
  const oldInline = new Array<InlineSegment[] | null>(oldLines.length).fill(null);
  const newInline = new Array<InlineSegment[] | null>(newLines.length).fill(null);
  const oldBlocks = changedBlocks(oldChanged);
  const newBlocks = changedBlocks(newChanged);
  if (oldBlocks.length === newBlocks.length) {
    for (let b = 0; b < oldBlocks.length; b++) {
      const oldBlock = oldBlocks[b];
      const newBlock = newBlocks[b];
      if (oldBlock.end - oldBlock.start !== newBlock.end - newBlock.start) continue;
      for (let k = 0; k < oldBlock.end - oldBlock.start; k++) {
        const inline = inlineDiff(oldLines[oldBlock.start + k], newLines[newBlock.start + k]);
        if (inline) {
          oldInline[oldBlock.start + k] = inline.oldSegments;
          newInline[newBlock.start + k] = inline.newSegments;
        }
      }
    }
  }
  return { oldChanged, newChanged, oldInline, newInline };
}

function changedBlocks(flags: boolean[]): { start: number; end: number }[] {
  const blocks: { start: number; end: number }[] = [];
  let i = 0;
  while (i < flags.length) {
    while (i < flags.length && !flags[i]) i++;
    if (i >= flags.length) break;
    const start = i;
    while (i < flags.length && flags[i]) i++;
    blocks.push({ start, end: i });
  }
  return blocks;
}

function inlineDiff(oldLine: string, newLine: string): { oldSegments: InlineSegment[]; newSegments: InlineSegment[] } | null {
  if (oldLine === newLine) return null;
  const oldTokens = tokenizeInline(oldLine);
  const newTokens = tokenizeInline(newLine);
  if (oldTokens.length === 0 || newTokens.length === 0) return null;
  const oldFlags = new Array<boolean>(oldTokens.length).fill(false);
  const newFlags = new Array<boolean>(newTokens.length).fill(false);
  let start = 0;
  while (start < oldTokens.length && start < newTokens.length && oldTokens[start] === newTokens[start]) start++;
  let oldEnd = oldTokens.length;
  let newEnd = newTokens.length;
  while (oldEnd > start && newEnd > start && oldTokens[oldEnd - 1] === newTokens[newEnd - 1]) {
    oldEnd--;
    newEnd--;
  }
  const oldMiddle = oldTokens.slice(start, oldEnd);
  const newMiddle = newTokens.slice(start, newEnd);
  const markAll = () => {
    for (let i = 0; i < oldMiddle.length; i++) oldFlags[start + i] = true;
    for (let j = 0; j < newMiddle.length; j++) newFlags[start + j] = true;
  };
  if (oldMiddle.length === 0 || newMiddle.length === 0) {
    markAll();
  } else if (oldMiddle.length * newMiddle.length > 1_000_000) {
    markAll();
  } else {
    const rows = oldMiddle.length;
    const cols = newMiddle.length;
    const lcs: Int32Array[] = Array.from({ length: rows + 1 }, () => new Int32Array(cols + 1));
    for (let i = rows - 1; i >= 0; i--) {
      for (let j = cols - 1; j >= 0; j--) {
        lcs[i][j] = oldMiddle[i] === newMiddle[j]
          ? lcs[i + 1][j + 1] + 1
          : Math.max(lcs[i + 1][j], lcs[i][j + 1]);
      }
    }
    let i = 0;
    let j = 0;
    while (i < rows && j < cols) {
      if (oldMiddle[i] === newMiddle[j]) {
        i++;
        j++;
      } else if (lcs[i + 1][j] >= lcs[i][j + 1]) {
        oldFlags[start + i] = true;
        i++;
      } else {
        newFlags[start + j] = true;
        j++;
      }
    }
    while (i < rows) oldFlags[start + i++] = true;
    while (j < cols) newFlags[start + j++] = true;
  }
  const oldSegments = mergeSegments(oldTokens, oldFlags);
  const newSegments = mergeSegments(newTokens, newFlags);
  // If nothing is left unchanged, the line-level tint already says everything; don't paint the whole line brighter.
  if (!oldSegments.some((s) => !s.changed) || !newSegments.some((s) => !s.changed)) return null;
  return { oldSegments, newSegments };
}

function tokenizeInline(line: string): string[] {
  return line.match(/[\p{L}\p{N}_$]+|\s+|[^\s]/gu) ?? [];
}

function mergeSegments(tokens: string[], flags: boolean[]): InlineSegment[] {
  const out: InlineSegment[] = [];
  for (let i = 0; i < tokens.length; i++) {
    const last = out[out.length - 1];
    if (last && last.changed === flags[i]) last.text += tokens[i];
    else out.push({ text: tokens[i], changed: flags[i] });
  }
  return out;
}
