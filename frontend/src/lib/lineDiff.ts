export interface LineDiffHighlights {
  /** flags for the lines of the old text */
  oldChanged: boolean[];
  /** flags for the lines of the new text */
  newChanged: boolean[];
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
    return { oldChanged, newChanged };
  }
  if (oldMiddle.length * newMiddle.length > 4_000_000) {
    markAll();
    return { oldChanged, newChanged };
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
  return { oldChanged, newChanged };
}
