// The JS runner of the golden harness. It runs one case, or a batch of cases, through the bundle of the facade. Its
// command line, its needles and its manifest are those of the JVM runner, `main` in
// `js/playground/src/jvmMain/kotlin/xdl/playground/Main.kt`. The script exits with 2 when a single case fails.

import { createRequire } from 'node:module';
import { readFileSync, writeFileSync, rmSync } from 'node:fs';

const require = createRequire(import.meta.url);
const mod = require('../build/compileSync/js/main/productionExecutable/kotlin/xdl-playground.js');
const p = mod.xdl.playground;

// TODO: List the `semantic-*`, `format-*` and `batch` modes in the usage message. Today it leaves them out.
const USAGE = 'usage: <schema> <config> | complete-schema <schema> <needle> | complete-config <schema> <config> <needle> | tokenize-schema <schema> | tokenize-config <config> | editor-model <schema> <config> | plan-edit <schema> <config> <op-file>';

const START_NEEDLE = '\\0';
const ESCAPED_SPACE = '\\s';

// The offset after the needle, as `cursorAfter` in `Main.kt` gives it.
function cursorAfter(text, escapedNeedle) {
  if (escapedNeedle === START_NEEDLE) return 0;
  const needle = escapedNeedle.split(ESCAPED_SPACE).join(' ');
  const at = text.indexOf(needle);
  if (at < 0) throw new Error('needle not found: ' + needle);
  return at + needle.length;
}

// The output of one case. It throws for a needle that the text does not hold, and for an argument vector that matches
// no mode. A batch then reports the failure of the case and goes on.
function runCase(args) {
  if (args[0] === 'complete-schema' && args.length === 3) {
    const schema = readFileSync(args[1], 'utf8');
    return p.completeSchema(schema, cursorAfter(schema, args[2]));
  } else if (args[0] === 'complete-config' && args.length === 4) {
    const schema = readFileSync(args[1], 'utf8');
    const config = readFileSync(args[2], 'utf8');
    return p.completeConfig(schema, config, cursorAfter(config, args[3]));
  } else if (args[0] === 'tokenize-schema' && args.length === 2) {
    return p.tokenizeSchema(readFileSync(args[1], 'utf8'));
  } else if (args[0] === 'tokenize-config' && args.length === 2) {
    return p.tokenizeConfig(readFileSync(args[1], 'utf8'));
  } else if (args[0] === 'semantic-schema' && args.length === 2) {
    return p.semanticSchema(readFileSync(args[1], 'utf8'));
  } else if (args[0] === 'semantic-config' && args.length === 2) {
    return p.semanticConfig(readFileSync(args[1], 'utf8'));
  } else if (args[0] === 'format-schema' && args.length === 2) {
    return p.formatSchema(readFileSync(args[1], 'utf8'));
  } else if (args[0] === 'format-config' && args.length === 2) {
    return p.formatConfig(readFileSync(args[1], 'utf8'));
  } else if (args[0] === 'editor-model' && args.length === 3) {
    return p.editorModel(readFileSync(args[1], 'utf8'), readFileSync(args[2], 'utf8'));
  } else if (args[0] === 'plan-edit' && args.length === 4) {
    return p.planEdit(readFileSync(args[1], 'utf8'), readFileSync(args[2], 'utf8'), readFileSync(args[3], 'utf8'));
  } else if (args.length === 2) {
    return p.validate(readFileSync(args[0], 'utf8'), readFileSync(args[1], 'utf8'));
  }
  throw new Error(USAGE);
}

// Runs the cases of a manifest in this process, as `runBatch` in `Main.kt` does, and returns the exit code. It also
// runs each `twice` line, over the output that the `case` line before it wrote, and writes `out-<name>.twice`. A case
// that fails writes no file, and the runner prints its error on stderr.
function runBatch(manifestPath, outDir) {
  let failures = 0;
  for (const line of readFileSync(manifestPath, 'utf8').split('\n')) {
    if (!line) continue;
    const fields = line.split('\t');
    const [kind, name] = fields;
    const out = `${outDir}/out-${name}.${kind === 'twice' ? 'twice' : 'js.json'}`;
    try {
      // The session would carry one case's state into the next (see `resetSession` in `Session.kt`).
      p.resetSession();
      writeFileSync(out, runCase(fields.slice(2)));
    } catch (e) {
      rmSync(out, { force: true });
      console.error(`golden case failed: ${name}: ${e.message}`);
      failures++;
    }
  }
  return failures ? 1 : 0;
}

const args = process.argv.slice(2);
if (args[0] === 'batch' && args.length === 3) {
  process.exit(runBatch(args[1], args[2]));
}
try {
  process.stdout.write(runCase(args));
} catch (e) {
  console.error(e.message);
  process.exit(2);
}
