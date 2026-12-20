import { readdirSync, readFileSync, statSync } from "node:fs";
import { dirname, join, relative, resolve } from "node:path";
import { fileURLToPath } from "node:url";

const SCRIPT_DIR = dirname(fileURLToPath(import.meta.url));
const FRONTEND_ROOT = resolve(SCRIPT_DIR, "..");
const SCAN_ROOTS = [join(FRONTEND_ROOT, "apps"), join(FRONTEND_ROOT, "packages")];

const FORBIDDEN_PATTERNS = [
  {
    name: 'vi.mock("@landfall/shared")',
    regex:
      /\bvi\s*\.\s*(?:do)?mock\s*\(\s*(?:import\s*\(\s*)?["'`]@landfall\/shared(?:\/[^"'`]*)?["'`]/g,
  },
  {
    name: "vi.mock(packages/shared/src/api/generated)",
    regex:
      /\bvi\s*\.\s*(?:do)?mock\s*\(\s*(?:import\s*\(\s*)?["'`][^"'`]*api\/generated(?:\/[^"'`]*)?["'`]/g,
  },
];

function stripComments(source) {
  let out = "";
  let i = 0;
  const len = source.length;
  while (i < len) {
    const ch = source[i];
    if (ch === '"' || ch === "'" || ch === "`") {
      const quote = ch;
      out += ch;
      i += 1;
      while (i < len) {
        const c = source[i];
        out += c;
        i += 1;
        if (c === "\\" && i < len) {
          out += source[i];
          i += 1;
        } else if (c === quote) {
          break;
        }
      }
    } else if (source.startsWith("//", i)) {
      const nl = source.indexOf("\n", i + 2);
      if (nl < 0) {
        break;
      }
      out += "\n";
      i = nl + 1;
    } else if (source.startsWith("/*", i)) {
      const end = source.indexOf("*/", i + 2);
      if (end < 0) {
        break;
      }
      const chunk = source.slice(i, end + 2);
      out += chunk.replace(/[^\n]/g, " ");
      i = end + 2;
    } else {
      out += ch;
      i += 1;
    }
  }
  return out;
}

function isTestFile(filePath) {
  if (!filePath.endsWith(".ts") && !filePath.endsWith(".tsx")) {
    return false;
  }
  return (
    filePath.endsWith(".spec.ts") ||
    filePath.endsWith(".test.ts") ||
    filePath.includes("/__tests__/") ||
    filePath.includes("/src/test/")
  );
}

function walk(dir, results = []) {
  for (const entry of readdirSync(dir)) {
    if (entry === "node_modules" || entry === "dist" || entry === "generated") {
      continue;
    }
    const full = join(dir, entry);
    const st = statSync(full);
    if (st.isDirectory()) {
      walk(full, results);
    } else if (st.isFile() && isTestFile(full)) {
      results.push(full);
    }
  }
  return results;
}

function lineNumberAt(text, index) {
  let line = 1;
  for (let i = 0; i < index; i += 1) {
    if (text.charCodeAt(i) === 10) {
      line += 1;
    }
  }
  return line;
}

const violations = [];
for (const root of SCAN_ROOTS) {
  for (const file of walk(root)) {
    const stripped = stripComments(readFileSync(file, "utf8"));
    for (const rule of FORBIDDEN_PATTERNS) {
      rule.regex.lastIndex = 0;
      for (
        let match = rule.regex.exec(stripped);
        match !== null;
        match = rule.regex.exec(stripped)
      ) {
        const line = lineNumberAt(stripped, match.index);
        violations.push(`${relative(FRONTEND_ROOT, file)}:${line} -> forbidden ${rule.name}`);
      }
    }
  }
}

if (violations.length > 0) {
  console.error(
    "Frontend test boundary violation: mocking @landfall/shared or generated API functions is forbidden. Use @landfall/shared/mocks (Orval MSW + withEnvelope) instead:\n" +
      violations.map((v) => `  - ${v}`).join("\n"),
  );
  process.exit(1);
}
