-- The rule of `docs/specs/server-discovery.md`, as `lua/xdl/discovery.lua`
-- follows it, over fake `gradlew` scripts in temporary directories. A headless
-- Neovim runs the tests, from the repository root:
--
--   nvim --headless -u NONE -l editors/nvim/test/discovery_spec.lua
--
-- TODO: Test the Windows paths of `docs/specs/server-discovery.md` §1.1 and §4.
-- Today the fake wrappers are POSIX shell scripts.

local plugin = vim.fs.dirname(vim.fs.dirname(vim.fs.normalize(debug.getinfo(1, "S").source:sub(2))))
package.path = plugin .. "/lua/?.lua;" .. package.path
local discovery = require("xdl.discovery")

-- The `PATH` of a test with no `xdl-lsp` on it, which holds the programs that
-- the fake scripts run.
local SYSTEM_PATH = "/usr/bin:/bin"
local tests = {}
local tmp

local function test(name, body)
  table.insert(tests, { name = name, body = body })
end

local function write(file, text, executable)
  vim.fn.mkdir(vim.fs.dirname(file), "p")
  local handle = assert(io.open(file, "w"))
  handle:write(text)
  handle:close()
  if executable then
    vim.uv.fs_chmod(file, tonumber("755", 8))
  end
  return file
end

local function fake_server(tools)
  return write(tools .. "/bin/xdl-lsp", "#!/bin/sh\nexit 0\n", true)
end

local function fake_build(dir, script, url)
  if url ~= false then
    write(dir .. "/gradle/wrapper/gradle-wrapper.properties",
      "distributionUrl=" .. (url or "https\\://example.invalid/gradle-9.0-bin.zip") .. "\n")
  end
  write(dir .. "/gradlew", ('#!/bin/sh\necho run >> "%s/runs"\n%s\n'):format(tmp, script), true)
  return dir
end

local function printing(tools)
  return ('pwd > "%s/cwd"\nprintf \'%%s\\n\' "%s"'):format(tmp, tools)
end

local function runs()
  local handle = io.open(tmp .. "/runs", "r")
  if not handle then
    return 0
  end
  local count = 0
  for _ in handle:lines() do
    count = count + 1
  end
  handle:close()
  return count
end

local function path_with_server()
  local bin = tmp .. "/path bin"
  write(bin .. "/xdl-lsp", "#!/bin/sh\nexit 0\n", true)
  vim.env.PATH = bin .. ":" .. SYSTEM_PATH
  return bin .. "/xdl-lsp"
end

local function find(opts)
  local lines = {}
  local done, found, err = false, nil, nil
  local all = vim.tbl_extend("keep", opts, {
    mode = "always",
    setting_name = "vim.g.xdl_lsp_cmd",
    cache = discovery.new_cache(),
    answers_file = tmp .. "/state/answers.json",
    notify = function(message)
      table.insert(lines, message)
    end,
  })
  discovery.find(all, function(f, e)
    done, found, err = true, f, e
  end)
  assert(vim.wait(10000, function()
    return done
  end, 10), "the find did not end")
  return found, err, lines
end

local function eq(actual, expected)
  if not vim.deep_equal(actual, expected) then
    error(("expected %s, got %s"):format(vim.inspect(expected), vim.inspect(actual)), 2)
  end
end

local function has(lines, needle)
  for _, line in ipairs(lines) do
    if line:find(needle, 1, true) then
      return true
    end
  end
  return false
end

test("the override wins, and no wrapper runs", function()
  local tools = tmp .. "/dist/tools"
  fake_server(tools)
  local build = fake_build(tmp .. "/build", printing(tools))

  local found = find({ root = build, override = { "/opt/xdl/bin/xdl-lsp", "--log-file", "/tmp/x" } })

  eq(found, { cmd = { "/opt/xdl/bin/xdl-lsp", "--log-file", "/tmp/x" }, source = "override" })
  eq(runs(), 0)
end)

test("a wrapper above the root runs in its directory, and a path with a space names the program", function()
  local tools = tmp .. "/gradle home with space/tools"
  local program = fake_server(tools)
  local build = fake_build(tmp .. "/the build", printing(tools))
  local root = build .. "/sub/project"
  vim.fn.mkdir(root, "p")

  local found, _, lines = find({ root = root })

  eq(found, { cmd = { program }, source = "gradle" })
  eq(vim.uv.fs_realpath(vim.trim(table.concat(vim.fn.readfile(tmp .. "/cwd")))), vim.uv.fs_realpath(build))
  assert(has(lines, "Asking the Gradle of"), "no line about the run")
end)

test("an older Gradle falls back to PATH, with one line that says so", function()
  local build = fake_build(tmp .. "/build", [[echo "Unknown command-line option '--print-tools-path'." >&2; exit 1]])
  local on_path = path_with_server()

  local found, _, lines = find({ root = build })

  eq(found, { cmd = { on_path }, source = "path" })
  eq(#vim.tbl_filter(function(line)
    return line:find("has no XDL tools", 1, true) ~= nil
  end, lines), 1)
end)

test("a Gradle with no tools directory falls back to PATH", function()
  local build = fake_build(tmp .. "/build",
    [[echo "Cannot print the tools path: the Gradle installation in '/x' has no 'tools' directory." >&2; exit 1]])
  path_with_server()

  local found, _, lines = find({ root = build })

  eq(found.source, "path")
  assert(has(lines, "has no XDL tools"), "no line about the tools")
end)

test("a printed directory with no server falls back", function()
  local tools = tmp .. "/dist/tools"
  vim.fn.mkdir(tools .. "/bin", "p")
  local build = fake_build(tmp .. "/build", printing(tools))
  path_with_server()

  eq(find({ root = build }).source, "path")
end)

test("another failure falls back with its exit code, and is not cached", function()
  local build = fake_build(tmp .. "/build", [[echo "could not download" >&2; exit 3]])
  path_with_server()
  local cache = discovery.new_cache()

  local found, _, lines = find({ root = build, cache = cache })
  find({ root = build, cache = cache })

  eq(found.source, "path")
  assert(has(lines, "exit 3: could not download"), vim.inspect(lines))
  eq(runs(), 2)
end)

test("no wrapper falls back to PATH", function()
  local root = tmp .. "/no build"
  vim.fn.mkdir(root, "p")
  local on_path = path_with_server()

  local found = find({ root = root })

  eq(found, { cmd = { on_path }, source = "path" })
  eq(runs(), 0)
end)

test("with no server anywhere, the error names the three ways out", function()
  local root = tmp .. "/no build"
  vim.fn.mkdir(root, "p")

  local found, err = find({ root = root })

  eq(found, nil)
  assert(err:find("Gradle with XDL support", 1, true), err)
  assert(err:find("xdl-lsp on PATH", 1, true), err)
  assert(err:find("vim.g.xdl_lsp_cmd", 1, true), err)
end)

test("two builds of one distributionUrl run the command once", function()
  local tools = tmp .. "/dist/tools"
  local program = fake_server(tools)
  local first = fake_build(tmp .. "/first", printing(tools))
  local second = fake_build(tmp .. "/second", printing(tools))
  local cache = discovery.new_cache()

  eq(find({ root = first, cache = cache }).cmd, { program })
  eq(find({ root = second, cache = cache }).cmd, { program })
  eq(runs(), 1)
end)

test("two finds at once share one run", function()
  local tools = tmp .. "/dist/tools"
  fake_server(tools)
  local build = fake_build(tmp .. "/build", "sleep 0.3\n" .. printing(tools))
  local cache = discovery.new_cache()
  local results = {}
  for _ = 1, 2 do
    discovery.find({ root = build, cache = cache, mode = "always" }, function(found)
      table.insert(results, found.source)
    end)
  end

  assert(vim.wait(10000, function()
    return #results == 2
  end, 10), "the finds did not end")
  eq(results, { "gradle", "gradle" })
  eq(runs(), 1)
end)

test("a cached program that vanished is looked up again", function()
  local old_tools, new_tools = tmp .. "/old/tools", tmp .. "/new/tools"
  local old_program, new_program = fake_server(old_tools), fake_server(new_tools)
  local answer = write(tmp .. "/answer", old_tools)
  local build = fake_build(tmp .. "/build", ('cat "%s"; echo'):format(answer))
  local cache = discovery.new_cache()

  local first = find({ root = build, cache = cache })
  os.remove(old_program)
  write(answer, new_tools)
  local second = find({ root = build, cache = cache })

  eq({ first.cmd, second.cmd }, { { old_program }, { new_program } })
  eq(runs(), 2)
end)

test("a build with no wrapper properties is cached by its directory", function()
  local tools = tmp .. "/dist/tools"
  fake_server(tools)
  local build = fake_build(tmp .. "/build", printing(tools), false)
  local cache = discovery.new_cache()

  find({ root = build, cache = cache })
  find({ root = build, cache = cache })

  eq(runs(), 1)
  eq(discovery.cache_key(build), "wrapper:" .. build)
end)

test("the distributionUrl is read with its escapes undone, and a relative one keeps its directory", function()
  fake_build(tmp .. "/absolute", "", "https\\://services.gradle.org/distributions/gradle-9.0-bin.zip")
  fake_build(tmp .. "/relative", "", "../dist/gradle.zip")

  eq(discovery.cache_key(tmp .. "/absolute"), "https://services.gradle.org/distributions/gradle-9.0-bin.zip")
  eq(discovery.cache_key(tmp .. "/relative"), tmp .. "/relative|../dist/gradle.zip")
end)

test("a denied wrapper never runs", function()
  local tools = tmp .. "/dist/tools"
  fake_server(tools)
  local build = fake_build(tmp .. "/build", printing(tools))
  path_with_server()

  local found = find({ root = build, mode = "never" })

  eq(found.source, "path")
  eq(runs(), 0)
end)

test("the prompt asks once per location, and its answer outlives the session", function()
  local tools = tmp .. "/dist/tools"
  local program = fake_server(tools)
  local build = fake_build(tmp .. "/build", printing(tools))
  local prompts = {}
  local function ask(prompt, callback)
    table.insert(prompts, prompt)
    callback(true)
  end

  local first = find({ root = build, mode = "ask", ask = ask })
  local next_session = find({ root = build, mode = "ask", ask = ask, cache = discovery.new_cache() })

  eq({ first.cmd, next_session.cmd }, { { program }, { program } })
  eq(prompts, { ("Run ./gradlew of %s to find its XDL tools?"):format(build) })
  eq(vim.json.decode(table.concat(vim.fn.readfile(tmp .. "/state/answers.json"))), {
    [vim.uv.fs_realpath(build)] = "allow",
  })
end)

test("a no at the prompt falls back with no command run, and is not asked again", function()
  local tools = tmp .. "/dist/tools"
  fake_server(tools)
  local build = fake_build(tmp .. "/build", printing(tools))
  path_with_server()
  local prompts = 0
  local function ask(_, callback)
    prompts = prompts + 1
    callback(false)
  end

  local first = find({ root = build, mode = "ask", ask = ask })
  local next_session = find({ root = build, mode = "ask", ask = ask, cache = discovery.new_cache() })

  eq({ first.source, next_session.source }, { "path", "path" })
  eq(prompts, 1)
  eq(runs(), 0)
end)

test("a dismissed prompt falls back for the session and asks again in the next", function()
  local tools = tmp .. "/dist/tools"
  fake_server(tools)
  local build = fake_build(tmp .. "/build", printing(tools))
  path_with_server()
  local prompts = 0
  local function ask(_, callback)
    prompts = prompts + 1
    callback(nil)
  end
  local cache = discovery.new_cache()

  find({ root = build, mode = "ask", ask = ask, cache = cache })
  find({ root = build, mode = "ask", ask = ask, cache = cache })
  find({ root = build, mode = "ask", ask = ask, cache = discovery.new_cache() })

  eq(prompts, 2)
  eq(runs(), 0)
end)

local failures = 0
for _, case in ipairs(tests) do
  tmp = vim.fn.tempname() .. " xdl"
  vim.fn.mkdir(tmp, "p")
  vim.env.PATH = SYSTEM_PATH
  local ok, err = pcall(case.body)
  vim.fn.delete(tmp, "rf")
  if ok then
    io.write("ok - ", case.name, "\n")
  else
    failures = failures + 1
    io.write("not ok - ", case.name, "\n  ", tostring(err), "\n")
  end
end
io.write(("%d tests, %d failures\n"):format(#tests, failures))
os.exit(failures == 0 and 0 or 1)
