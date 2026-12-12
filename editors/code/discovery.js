// The discovery of the `xdl-lsp` program that serves a workspace root, by the
// rule of `docs/specs/server-discovery.md`.
//
// Deliberate: the module uses Node.js only, and not the VS Code API, so that
// its tests run under `node --test` with no fake of `vscode`.

'use strict';

const fs = require('fs');
const path = require('path');
const { spawn } = require('child_process');

const PRINT_TOOLS_PATH = ['--quiet', '--print-tools-path'];
const WRAPPER_PROPERTIES = path.join('gradle', 'wrapper', 'gradle-wrapper.properties');
// What a Gradle older than the option prints on standard error.
const UNKNOWN_OPTION = "Unknown command-line option '--print-tools-path'";
// What a Gradle with no `tools` directory prints on standard error.
const NO_TOOLS_DIRECTORY = "has no 'tools' directory";

function wrapperName(platform) {
  return platform === 'win32' ? 'gradlew.bat' : 'gradlew';
}

function serverName(platform) {
  return platform === 'win32' ? 'xdl-lsp.bat' : 'xdl-lsp';
}

function isFile(file) {
  try {
    return fs.statSync(file).isFile();
  } catch {
    return false;
  }
}

function isProgram(file, platform) {
  if (!isFile(file)) return false;
  if (platform === 'win32') return true;
  try {
    fs.accessSync(file, fs.constants.X_OK);
    return true;
  } catch {
    return false;
  }
}

function findWrapper(root, platform = process.platform) {
  let dir = path.resolve(root);
  for (;;) {
    if (isFile(path.join(dir, wrapperName(platform)))) return dir;
    const parent = path.dirname(dir);
    if (parent === dir) return null;
    dir = parent;
  }
}

// The `distributionUrl` of the wrapper properties in `wrapperDir`, or null.
//
// TODO: Read the file as `java.util.Properties` reads it
// (`docs/specs/server-discovery.md` §1.3). Today this function takes the first
// `distributionUrl`, not the last, and requires a `=` or a `:` after the key.
// It reads `\t` and `\uXXXX` as `t` and `uXXXX`, and joins no continued line.
function distributionUrl(wrapperDir) {
  let text;
  try {
    text = fs.readFileSync(path.join(wrapperDir, WRAPPER_PROPERTIES), 'utf8');
  } catch {
    return null;
  }
  for (const line of text.split(/\r?\n/)) {
    const match = /^\s*distributionUrl\s*[=:]\s*(.*?)\s*$/.exec(line);
    if (match) return match[1].replace(/\\(.)/g, '$1');
  }
  return null;
}

// The key of the answer of the wrapper in `wrapperDir`, by
// `docs/specs/server-discovery.md` §1.3.
function cacheKey(wrapperDir) {
  const url = distributionUrl(wrapperDir);
  if (url === null) return `wrapper:${wrapperDir}`;
  if (/^[A-Za-z][A-Za-z0-9+.-]*:/.test(url)) return url;
  return `${wrapperDir}|${url}`;
}

// The result of a run of the wrapper in `wrapperDir`, by
// `docs/specs/server-discovery.md` §1.1. The promise does not reject. Its
// `code` is null when the wrapper does not start or a signal ends it, and its
// `error` then says why.
//
// Deliberate: the standard input of the wrapper is `'ignore'`, and not a pipe
// that the run closes with `stdin.end()`, as with `execFile`. The `end` would
// race with a wrapper that has already exited.
//
// Deliberate: the run has no time limit (§1.2).
function printToolsPath(wrapperDir, { platform = process.platform, env = process.env, signal } = {}) {
  const command = platform === 'win32' ? wrapperName(platform) : path.join(wrapperDir, wrapperName(platform));
  const options = {
    cwd: wrapperDir,
    env,
    signal,
    windowsHide: true,
    shell: platform === 'win32',
    stdio: ['ignore', 'pipe', 'pipe'],
  };
  return new Promise((resolve) => {
    const stdout = [];
    const stderr = [];
    const result = (code, error) => ({
      code,
      stdout: Buffer.concat(stdout).toString(),
      stderr: Buffer.concat(stderr).toString(),
      error,
    });
    let child;
    try {
      child = spawn(command, PRINT_TOOLS_PATH, options);
    } catch (error) {
      resolve(result(null, error));
      return;
    }
    child.stdout.on('data', (chunk) => stdout.push(chunk));
    child.stderr.on('data', (chunk) => stderr.push(chunk));
    child.on('error', (error) => resolve(result(null, error)));
    child.on('close', (code, killedBy) => resolve(result(code, code === null ? `killed by ${killedBy}` : null)));
  });
}

function lastLine(text) {
  const lines = text.split(/\r?\n/).map((line) => line.trim()).filter((line) => line !== '');
  return lines.length === 0 ? null : lines[lines.length - 1];
}

// The answer of the run `result`, by the table of
// `docs/specs/server-discovery.md` §1.1.
function classify(result, platform = process.platform) {
  if (result.code === 0) {
    const toolsDir = lastLine(result.stdout);
    if (toolsDir !== null && path.isAbsolute(toolsDir)) {
      const program = path.join(toolsDir, 'bin', serverName(platform));
      if (isProgram(program, platform)) return { program };
    }
    return { noTools: true };
  }
  if (result.stderr.includes(UNKNOWN_OPTION) || result.stderr.includes(NO_TOOLS_DIRECTORY)) {
    return { noTools: true };
  }
  const detail = result.code === null
    ? String(result.error?.message ?? result.error)
    : `exit ${result.code}${lastLine(result.stderr) ? `: ${lastLine(result.stderr)}` : ''}`;
  return { failure: detail };
}

// The program `name` on `PATH`, or null.
//
// Deliberate: the discovery looks the program up itself, and does not leave the
// bare name to the spawn of the server. With no program on `PATH`, the
// discovery gives the error of `docs/specs/server-discovery.md` §1, and no spawn
// fails.
function findOnPath(name, { env = process.env, platform = process.platform } = {}) {
  const dirs = (env.PATH ?? env.Path ?? '').split(path.delimiter).filter((dir) => dir !== '');
  const extensions = platform === 'win32'
    ? (env.PATHEXT ?? '.COM;.EXE;.BAT;.CMD').split(';').filter((ext) => ext !== '')
    : [''];
  for (const dir of dirs) {
    for (const ext of extensions) {
      const candidate = path.join(dir, name + ext);
      if (isProgram(candidate, platform)) return candidate;
    }
  }
  return null;
}

// The command and the options that start the server `program`.
//
// Deliberate: on Windows, a `.bat` or `.cmd` program starts through the shell,
// and not directly, since Node.js starts a batch file only through `cmd.exe`.
// The path is quoted, since the shell splits an unquoted path at a space.
function spawnSpec(program, platform = process.platform) {
  if (platform === 'win32' && /\.(bat|cmd)$/i.test(program)) {
    return { command: `"${program}"`, options: { shell: true } };
  }
  return { command: program, options: {} };
}

const messages = {
  asking: (dir) =>
    `Asking the Gradle of ${dir} for its XDL tools (gradlew --quiet --print-tools-path). ` +
    'A first run may download the Gradle distribution.',
  usingGradle: (program) => `Using the language server of the build's Gradle: ${program}`,
  noTools: (dir) =>
    `The Gradle of the build in ${dir} has no XDL tools. ` +
    'A Gradle with XDL support is needed for the Gradle-specific features.',
  failed: (dir, detail) => `gradlew --print-tools-path failed in ${dir} (${detail}).`,
  notAllowed: (dir) =>
    `The workspace is not trusted, so the Gradle wrapper of ${dir} does not run. ` +
    "Trust the workspace to start the language server of the build's Gradle.",
  usingPath: (program) => `Using xdl-lsp on PATH: ${program}`,
  none: (setting) =>
    'No xdl-lsp language server found. Use a Gradle with XDL support in the build, ' +
    `put xdl-lsp on PATH, or set ${setting} to the server program.`,
};

// The cache of `docs/specs/server-discovery.md` §1.3 for one session, with the
// runs in progress by cache key (§1.2).
function createCache() {
  return { answers: new Map(), runs: new Map() };
}

// The answer of the wrapper in `wrapperDir`, from the cache or from a run
// (`docs/specs/server-discovery.md` §1.2 and §1.3).
async function askGradle(wrapperDir, { cache, platform, env, signal, log, report }) {
  const key = cacheKey(wrapperDir);
  const cached = cache.answers.get(key);
  if (cached?.program && isProgram(cached.program, platform)) return cached;
  if (cached?.noTools) return cached;
  cache.answers.delete(key);

  let run = cache.runs.get(key);
  if (!run) {
    log(messages.asking(wrapperDir));
    run = printToolsPath(wrapperDir, { platform, env, signal }).then((result) => {
      const answer = classify(result, platform);
      if (!answer.failure) cache.answers.set(key, answer);
      return answer;
    });
    run.finally(() => cache.runs.delete(key));
    cache.runs.set(key, run);
    report?.(wrapperDir, run);
  }
  return run;
}

// The server of `root`, by the rule of `docs/specs/server-discovery.md` §1, as
// `{ command, source }`, or as `{ error }` when no step gives a program.
// `allowGradle` gives whether the wrapper in a directory may run (§3). `log`
// takes each line to show, and `report` takes the directory and the promise of
// each new run, for the status of §1.2.
async function findServer({
  root,
  override,
  settingName,
  cache = createCache(),
  allowGradle = async () => true,
  platform = process.platform,
  env = process.env,
  signal,
  log = () => {},
  report,
}) {
  if (override) return { command: override, source: 'override' };

  const wrapperDir = root ? findWrapper(root, platform) : null;
  if (wrapperDir !== null) {
    if (await allowGradle(wrapperDir)) {
      const answer = await askGradle(wrapperDir, { cache, platform, env, signal, log, report });
      if (answer.program) {
        log(messages.usingGradle(answer.program));
        return { command: answer.program, source: 'gradle' };
      }
      log(answer.noTools ? messages.noTools(wrapperDir) : messages.failed(wrapperDir, answer.failure));
    } else {
      log(messages.notAllowed(wrapperDir));
    }
  }

  const onPath = findOnPath('xdl-lsp', { env, platform });
  if (onPath !== null) {
    log(messages.usingPath(onPath));
    return { command: onPath, source: 'path' };
  }
  return { error: messages.none(settingName) };
}

module.exports = {
  cacheKey,
  classify,
  createCache,
  distributionUrl,
  findOnPath,
  findServer,
  findWrapper,
  messages,
  printToolsPath,
  serverName,
  spawnSpec,
  wrapperName,
};
