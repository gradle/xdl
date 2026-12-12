-- The discovery of the `xdl-lsp` program that serves a root, by the rule of
-- `docs/specs/server-discovery.md`.

local M = {}

local uv = vim.uv or vim.loop

local PRINT_TOOLS_PATH = { "--quiet", "--print-tools-path" }
-- What a Gradle older than the option prints on standard error.
local UNKNOWN_OPTION = "Unknown command-line option '--print-tools-path'"
-- What a Gradle with no `tools` directory prints on standard error.
local NO_TOOLS_DIRECTORY = "has no 'tools' directory"

M.messages = {
  asking = function(dir)
    return ("Asking the Gradle of %s for its XDL tools (gradlew --quiet --print-tools-path). "
      .. "A first run may download the Gradle distribution."):format(dir)
  end,
  using_gradle = function(program)
    return ("Using the language server of the build's Gradle: %s"):format(program)
  end,
  no_tools = function(dir)
    return ("The Gradle of the build in %s has no XDL tools. "
      .. "A Gradle with XDL support is needed for the Gradle-specific features."):format(dir)
  end,
  failed = function(dir, detail)
    return ("gradlew --print-tools-path failed in %s (%s)."):format(dir, detail)
  end,
  prompt = function(dir)
    return ("Run ./gradlew of %s to find its XDL tools?"):format(dir)
  end,
  none = function(setting)
    return "No xdl-lsp language server found. Use a Gradle with XDL support in the build, "
      .. ("put xdl-lsp on PATH, or set %s to the server program."):format(setting)
  end,
}

local function is_windows()
  return vim.fn.has("win32") == 1
end

function M.wrapper_name()
  return is_windows() and "gradlew.bat" or "gradlew"
end

function M.server_name()
  return is_windows() and "xdl-lsp.bat" or "xdl-lsp"
end

local function is_file(path)
  local stat = uv.fs_stat(path)
  return stat ~= nil and stat.type == "file"
end

local function is_program(path)
  return is_file(path) and (is_windows() or vim.fn.executable(path) == 1)
end

local function is_absolute(path)
  if is_windows() then
    return path:match("^%a:[\\/]") ~= nil or path:match("^[\\/][\\/]") ~= nil
  end
  return vim.startswith(path, "/")
end

function M.find_wrapper(root)
  local dir = vim.fs.normalize(vim.fn.fnamemodify(root, ":p"))
  if is_file(vim.fs.joinpath(dir, M.wrapper_name())) then
    return dir
  end
  for parent in vim.fs.parents(dir) do
    if is_file(vim.fs.joinpath(parent, M.wrapper_name())) then
      return parent
    end
  end
  return nil
end

-- The `distributionUrl` of the wrapper properties in `dir`, or nil.
--
-- TODO: Read the file as `java.util.Properties` reads it
-- (`docs/specs/server-discovery.md` §1.3). Today this function takes the first
-- `distributionUrl`, not the last, and requires a `=` or a `:` after the key.
-- It reads `\t` and `\uXXXX` as `t` and `uXXXX`, and joins no continued line.
function M.distribution_url(dir)
  local file = io.open(vim.fs.joinpath(dir, "gradle", "wrapper", "gradle-wrapper.properties"), "r")
  if not file then
    return nil
  end
  local url
  for line in file:lines() do
    local value = line:match("^%s*distributionUrl%s*[=:]%s*(.-)%s*$")
    if value then
      url = value:gsub("\\(.)", "%1")
      break
    end
  end
  file:close()
  return url
end

-- The key of the answer of the wrapper in `dir`, by
-- `docs/specs/server-discovery.md` §1.3.
function M.cache_key(dir)
  local url = M.distribution_url(dir)
  if not url then
    return "wrapper:" .. dir
  end
  if url:match("^%a[%w+.-]*:") then
    return url
  end
  return dir .. "|" .. url
end

-- Runs the wrapper in `dir` (`docs/specs/server-discovery.md` §1.1), and calls
-- `callback` on the main loop with the result of `vim.system`. When the wrapper
-- does not start, the result has no `code`, and its `error` says why.
--
-- Deliberate: the run has no time limit (§1.2).
function M.print_tools_path(dir, callback)
  local cmd
  if is_windows() then
    cmd = vim.list_extend({ "cmd.exe", "/d", "/c", M.wrapper_name() }, PRINT_TOOLS_PATH)
  else
    cmd = vim.list_extend({ vim.fs.joinpath(dir, M.wrapper_name()) }, PRINT_TOOLS_PATH)
  end
  local ok, err = pcall(vim.system, cmd, { cwd = dir, text = true }, function(result)
    vim.schedule(function()
      callback(result)
    end)
  end)
  if not ok then
    vim.schedule(function()
      callback({ code = nil, stdout = "", stderr = "", error = tostring(err) })
    end)
  end
end

local function last_line(text)
  local last
  for line in (text or ""):gmatch("[^\r\n]+") do
    local trimmed = vim.trim(line)
    if trimmed ~= "" then
      last = trimmed
    end
  end
  return last
end

-- The answer of the run `result`, by the table of
-- `docs/specs/server-discovery.md` §1.1.
function M.classify(result)
  local stderr = result.stderr or ""
  if result.code == 0 then
    local tools = last_line(result.stdout)
    if tools and is_absolute(tools) then
      local program = vim.fs.joinpath(tools, "bin", M.server_name())
      if is_program(program) then
        return { program = program }
      end
    end
    return { no_tools = true }
  end
  if stderr:find(UNKNOWN_OPTION, 1, true) or stderr:find(NO_TOOLS_DIRECTORY, 1, true) then
    return { no_tools = true }
  end
  if result.code == nil then
    return { failure = result.error or "the wrapper did not start" }
  end
  local detail = ("exit %d"):format(result.code)
  local line = last_line(stderr)
  if line then
    detail = detail .. ": " .. line
  end
  return { failure = detail }
end

-- The state of one session. `answers` and `runs` hold the answers and the
-- waiting callbacks of `docs/specs/server-discovery.md` §1.2 and §1.3, by cache
-- key. `session` and `prompts` hold those of the question of §3.2, by the real
-- path of the wrapper's directory.
function M.new_cache()
  return { answers = {}, runs = {}, session = {}, prompts = {} }
end

M.cache = M.new_cache()

-- Deliberate: the answers are kept in a file of the plugin's own, and not in
-- the trust database of `vim.secure` (`docs/specs/server-discovery.md` §3.2).
function M.answers_file()
  return vim.fs.joinpath(vim.fn.stdpath("state"), "xdl", "gradlew-answers.json")
end

local function read_answers(file)
  local handle = io.open(file, "r")
  if not handle then
    return {}
  end
  local text = handle:read("*a")
  handle:close()
  local ok, answers = pcall(vim.json.decode, text)
  if ok and type(answers) == "table" then
    return answers
  end
  return {}
end

local function write_answers(file, answers)
  vim.fn.mkdir(vim.fs.dirname(file), "p")
  local handle = io.open(file, "w")
  if handle then
    handle:write(vim.json.encode(answers))
    handle:close()
  end
end

-- Deliberate: the question waits for the main loop, and does not open inside
-- the call. The ftplugins start the find during the `FileType` event, whose
-- autocommands set up the current buffer after the call. A `vim.ui.select` of a
-- plugin can open a window and make it current.
function M.ask(prompt, callback)
  vim.schedule(function()
    vim.ui.select({ "Yes", "No" }, { prompt = prompt }, function(choice)
      if choice == nil then
        callback(nil)
      else
        callback(choice == "Yes")
      end
    end)
  end)
end

-- Calls `callback` with whether the wrapper in `dir` may run, by
-- `docs/specs/server-discovery.md` §3.2. `opts.mode` takes the values of
-- `vim.g.xdl_lsp_gradlew`. A call during a question waits for its answer.
function M.allowed(dir, opts, callback)
  local mode = opts.mode or "ask"
  if mode == "always" then
    return callback(true)
  elseif mode == "never" then
    return callback(false)
  end

  local cache = opts.cache or M.cache
  local key = uv.fs_realpath(dir) or dir
  if cache.session[key] ~= nil then
    return callback(cache.session[key])
  end
  local file = opts.answers_file or M.answers_file()
  local stored = read_answers(file)[key]
  if stored == "allow" or stored == "deny" then
    cache.session[key] = stored == "allow"
    return callback(cache.session[key])
  end

  if cache.prompts[key] then
    table.insert(cache.prompts[key], callback)
    return
  end
  cache.prompts[key] = { callback }
  local ask = opts.ask or M.ask
  ask(M.messages.prompt(dir), function(answer)
    if answer ~= nil then
      local answers = read_answers(file)
      answers[key] = answer and "allow" or "deny"
      write_answers(file, answers)
    end
    cache.session[key] = answer == true
    local waiting = cache.prompts[key]
    cache.prompts[key] = nil
    for _, waiter in ipairs(waiting) do
      waiter(answer == true)
    end
  end)
end

-- Calls `callback` with the answer of the wrapper in `dir`, from the cache or
-- from a run (`docs/specs/server-discovery.md` §1.2 and §1.3).
local function ask_gradle(dir, opts, notify, callback)
  local cache = opts.cache or M.cache
  local key = M.cache_key(dir)
  local cached = cache.answers[key]
  if cached and (cached.no_tools or (cached.program and is_program(cached.program))) then
    return callback(cached)
  end
  cache.answers[key] = nil

  if cache.runs[key] then
    table.insert(cache.runs[key], callback)
    return
  end
  cache.runs[key] = { callback }
  notify(M.messages.asking(dir), vim.log.levels.INFO)
  M.print_tools_path(dir, function(result)
    local answer = M.classify(result)
    if not answer.failure then
      cache.answers[key] = answer
    end
    if answer.program then
      notify(M.messages.using_gradle(answer.program), vim.log.levels.INFO)
    end
    local waiting = cache.runs[key]
    cache.runs[key] = nil
    for _, waiter in ipairs(waiting) do
      waiter(answer)
    end
  end)
end

-- Calls `callback` with the server of `opts.root`, by the rule of
-- `docs/specs/server-discovery.md` §1, as `{ cmd, source }`, or with nil and
-- the error when no step gives a program. `callback` runs before this function
-- returns when no wrapper runs and no question waits. `opts.notify` takes each
-- line to show, with its level.
function M.find(opts, callback)
  local notify = opts.notify or function() end

  if opts.override and opts.override ~= "" then
    local cmd = type(opts.override) == "string" and { opts.override } or opts.override
    return callback({ cmd = cmd, source = "override" })
  end

  local function fallback()
    local program = vim.fn.exepath("xdl-lsp")
    if program ~= "" then
      callback({ cmd = { program }, source = "path" })
    else
      callback(nil, M.messages.none(opts.setting_name))
    end
  end

  local dir = opts.root and M.find_wrapper(opts.root)
  if not dir then
    return fallback()
  end
  M.allowed(dir, opts, function(allowed)
    if not allowed then
      return fallback()
    end
    ask_gradle(dir, opts, notify, function(answer)
      if answer.program then
        return callback({ cmd = { answer.program }, source = "gradle" })
      end
      if answer.no_tools then
        notify(M.messages.no_tools(dir), vim.log.levels.WARN)
      else
        notify(M.messages.failed(dir, answer.failure), vim.log.levels.WARN)
      end
      fallback()
    end)
  end)
end

return M
