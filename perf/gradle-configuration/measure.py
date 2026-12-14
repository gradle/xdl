#!/usr/bin/env python3
"""The measurement of the configuration time, and of the time of an IDE sync, of one large build in
the Kotlin DSL, the Groovy DSL and XDL.

The procedure, the scenarios and what a result means are `contributing/performance-measurements.md`.

    measure.py dist   --gradle <gradle/gradle checkout> --install <dir> [--xdl <XDL checkout>]
    measure.py run    --distribution <dir> --testbed <checkout> --work-dir <dir> [--java-home <jdk>]
                      [--out <dir>]
    measure.py report --work-dir <dir> [--out <dir>]

`dist` builds the Gradle distribution of a gradle/gradle checkout against an XDL checkout, this
one by default, and installs it. `run` measures the series of the default scenarios with that
distribution, then writes the report. `measure.py run --help` lists the options that select other
scenarios, and `--cpu-captures`, which takes CPU captures of the XDL build after the series.
`report` writes the report again from the results of a work directory.

The report is three files, `report.json`, `report.md` and `report.svg`. `--out` names their
directory, which is the work directory by default. The report holds no path of the machine, and
can be committed.

`run` does not measure again a series that has measured builds in the work directory, so that the
same command resumes a run that stopped. Nor does it time again a run of `xdl-gradle-sync` that has
its row there, or take again a CPU capture that has its stacks there. It measures a series with an
edit, and a series of fetches of the script models in a warm daemon, again from its start, unless
the work directory has every run of the series. A new work directory gives a new measurement.
"""
import argparse
import csv
import datetime
import glob
import json
import os
import platform
import re
import shutil
import statistics
import subprocess
import sys
import time
import zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
XDL_CHECKOUT = os.path.dirname(os.path.dirname(HERE))
SCENARIO_FILE = os.path.join(HERE, "java-extra-large.scenarios")

# Each DSL: the prefix of its scenarios, its label in the report, and its build in the testbed.
DSLS = [
    ("kts", "Kotlin DSL", "java-extra-large-kts"),
    ("groovy", "Groovy DSL", "java-extra-large"),
    ("xdl", "XDL", "java-extra-large-xdl"),
]
LABEL = {dsl: label for dsl, label, _ in DSLS}
BUILD = {dsl: build for dsl, _, build in DSLS}

# Each scenario: its name after the prefix of the DSL, and its title in the report.
SCENARIOS = [
    ("firstUse", "First use"),
    ("buildLogicChange", "Build-logic change"),
    ("buildLogicChangeIP", "Build-logic change, isolated projects"),
    ("cachedScripts", "Cold daemon, cached scripts"),
    ("warmDaemonIP", "Warm daemon, CC miss, isolated projects"),
    ("ideSyncIPFirstUse", "IDE first sync, isolated projects"),
    ("ideSyncIPBuildLogicChange", "IDE sync, isolated projects, build-logic change"),
    ("ideSyncIPSettingsEdit", "IDE sync, isolated projects, edit of the settings file"),
    ("ideSyncIPMiss", "IDE sync, isolated projects, cache miss"),
    ("ideSyncIPProjectEdit", "IDE sync, isolated projects, edit of one project"),
    ("ideSyncIP", "IDE sync, isolated projects, no change"),
    ("ideSync", "IDE sync, no isolated projects, no change"),
    ("buildFileSyncFirstUse", "Build-file sync, first use"),
    ("buildFileSyncIPFirstUse", "Build-file sync, isolated projects, first use"),
    ("buildFileSyncIPSettingsEdit", "Build-file sync, isolated projects, edit of the settings file"),
    ("buildFileSyncIPMiss", "Build-file sync, isolated projects, cache miss"),
    ("buildFileSyncIPProjectEdit", "Build-file sync, isolated projects, edit of one project"),
    ("buildFileSyncIP", "Build-file sync, isolated projects, no change"),
    ("buildFileSync", "Build-file sync, no isolated projects, no change"),
    ("cachedScripts3g", "Cold daemon, cached scripts, 3 GiB heap"),
]
TITLE = dict(SCENARIOS)
OPTIONAL_SCENARIOS = {"cachedScripts3g"}
# The scenarios of `PROFILER_SERIES` that run in a Gradle user home of their own, which
# `Run.profiler_series` makes before the series and removes after it. `clear-dir` of
# `ide-first-sync` in `java-extra-large.scenarios` empties the Gradle user home before each build,
# and the other series read the compiled scripts in the Gradle user home of the run.
FIRST_USE_HOME_SCENARIOS = {"ideSyncIPFirstUse"}
# The scenarios whose measured builds reuse the configuration cache entry, for which a report keeps
# no configuration phase (`contributing/performance-measurements.md`, "What is measured"). In a
# series of `ideSyncIP`, Gradle Profiler gave a `ConfigureBuild` time of 11 s for a fetch of 5.7 s
# (Kotlin DSL, in the reference measurement of that document).
REUSED_ENTRY_SCENARIOS = {"ideSyncIP"}
# The heap that a report names for a scenario whose `jvm-args` in `java-extra-large.scenarios` set
# another heap than `JVM_ARGS`. A change to the heap of such a scenario goes with the same change
# here.
HEAP = {"cachedScripts3g": "3 GiB"}

# The series that Gradle Profiler measures, in the order of a run: the directory of the series, its
# scenario, its DSL, and whether the run removes the compiled scripts first
# (`contributing/performance-measurements.md`, "2. Measure"). XDL takes the cold series and the
# series of `ideSync` before and after the other two DSLs, so that the report shows the drift of the
# machine between them.
PROFILER_SERIES = [
    ("cachedScripts-xdl-a", "cachedScripts", "xdl", False),
    ("cachedScripts-groovy", "cachedScripts", "groovy", False),
    ("cachedScripts-kts", "cachedScripts", "kts", False),
    ("cachedScripts-xdl-b", "cachedScripts", "xdl", False),
    ("cachedScripts3g-xdl", "cachedScripts3g", "xdl", False),
    ("cachedScripts3g-kts", "cachedScripts3g", "kts", False),
    ("buildLogicChange-xdl", "buildLogicChange", "xdl", False),
    ("buildLogicChange-groovy", "buildLogicChange", "groovy", True),
    ("buildLogicChange-kts", "buildLogicChange", "kts", True),
    ("buildLogicChangeIP-xdl", "buildLogicChangeIP", "xdl", False),
    ("buildLogicChangeIP-groovy", "buildLogicChangeIP", "groovy", True),
    ("buildLogicChangeIP-kts", "buildLogicChangeIP", "kts", True),
    ("warmDaemonIP-xdl", "warmDaemonIP", "xdl", False),
    ("warmDaemonIP-groovy", "warmDaemonIP", "groovy", False),
    ("warmDaemonIP-kts", "warmDaemonIP", "kts", False),
    ("ideSync-xdl-a", "ideSync", "xdl", False),
    ("ideSync-groovy", "ideSync", "groovy", False),
    ("ideSync-kts", "ideSync", "kts", False),
    ("ideSync-xdl-b", "ideSync", "xdl", False),
    ("ideSyncIP-xdl", "ideSyncIP", "xdl", False),
    ("ideSyncIP-groovy", "ideSyncIP", "groovy", False),
    ("ideSyncIP-kts", "ideSyncIP", "kts", False),
    ("ideSyncIPMiss-xdl", "ideSyncIPMiss", "xdl", False),
    ("ideSyncIPMiss-groovy", "ideSyncIPMiss", "groovy", False),
    ("ideSyncIPMiss-kts", "ideSyncIPMiss", "kts", False),
    ("ideSyncIPBuildLogicChange-xdl", "ideSyncIPBuildLogicChange", "xdl", False),
    ("ideSyncIPBuildLogicChange-groovy", "ideSyncIPBuildLogicChange", "groovy", True),
    ("ideSyncIPBuildLogicChange-kts", "ideSyncIPBuildLogicChange", "kts", True),
    ("ideSyncIPFirstUse-xdl", "ideSyncIPFirstUse", "xdl", False),
    ("ideSyncIPFirstUse-groovy", "ideSyncIPFirstUse", "groovy", False),
    ("ideSyncIPFirstUse-kts", "ideSyncIPFirstUse", "kts", False),
]

# The daemon arguments and the workers of a first-use build and of a model fetch of
# `Run.edit_series`. `Run.properties` holds the daemon arguments for a build that reads
# `gradle.properties`. They are equal to `jvm-args` and `org.gradle.workers.max` of `base` and of
# `ide-sync` in `java-extra-large.scenarios`. A change to one file goes with the same change to the
# other.
JVM_ARGS = "-Xmx6g -XX:-MaxFDLimit -Dfile.encoding=UTF-8"
WORKERS = 8
# A build-logic change writes the compiled scripts of every project again, and a series of the
# Groovy DSL writes about 1.5 million files (measurement not recorded). A file system with fewer
# free inodes fails the series in its middle, with "No space left on device".
INODES_OF_A_SCRIPT_SERIES = 1_500_000
# The version of the format of `report.json`.
REPORT_FORMAT = 3
# The model that a measured build of an IDE sync fetches, which a report names in its `method`. It
# is equal to `model` of `ide-sync` in `java-extra-large.scenarios`. A change to one file goes with
# the same change to the other.
IDE_SYNC_MODEL = "org.gradle.tooling.model.idea.IdeaProject"
# What a build-file sync of the Kotlin DSL asks Gradle for, which a report names in its `method`:
# the model of the scripts, the task that the build runs before it builds the model, and the JVM
# argument of the daemon, with which Gradle goes on after a script that fails. The test fixture
# `KotlinScriptModelParameters` of gradle/gradle asks for the model so (request of an IDE not
# recorded).
SCRIPT_MODELS_MODEL = "org.gradle.tooling.model.kotlin.dsl.KotlinDslScriptsModel"
SCRIPT_MODELS_TASK = "prepareKotlinBuildScriptModel"
SCRIPT_MODELS_JVM_ARG = "-Dorg.gradle.kotlin.dsl.provider.mode=classpath"
XDL_GRADLE_SYNC_WARM_UPS = 3
XDL_GRADLE_SYNC_RUNS = 10
# The series of `Run.xdl_gradle_sync`, in the order of a run: the scenario of the series, the name
# of its table and of its steps, whether isolated projects are on, and whether the run deletes the
# configuration cache entry before each run of the program.
XDL_GRADLE_SYNC_SERIES = [
    ("buildFileSync", "xdl-gradle-sync", False, False),
    ("buildFileSyncIP", "xdl-gradle-sync-ip", True, False),
    ("buildFileSyncIPMiss", "xdl-gradle-sync-ip-miss", True, True),
]
# The series of `Run.script_models`, in the order of a run: the scenario of the series, the name of
# its table and of its log, whether isolated projects are on, whether the run deletes the
# configuration cache entry before each fetch, and its warm-ups and its measured fetches.
SCRIPT_MODELS_SERIES = [
    ("buildFileSyncIPMiss", "script-models-ip-miss", True, True, 3, 10),
    ("buildFileSyncIP", "script-models-ip", True, False, 3, 10),
    ("buildFileSync", "script-models", False, False, 2, 5),
]
# The first-use series of a build-file sync, in the order of a run: the scenario of the series, the
# name of its table and of its logs, and whether isolated projects are on.
BUILD_FILE_SYNC_FIRST_USE = [
    ("buildFileSyncFirstUse", "first-use", False),
    ("buildFileSyncIPFirstUse", "first-use-ip", True),
]
EDIT_WARM_UPS = 3
EDIT_RUNS = 10
# The directory of the project whose build file the edit of one project changes, from the directory
# of its build in the testbed.
EDITED_PROJECT = os.path.join("module01", "module02")
BUILD_FILE = {"kts": "build.gradle.kts", "groovy": "build.gradle", "xdl": "build.gradle.xdl"}
SETTINGS_FILE = {"kts": "settings.gradle.kts", "groovy": "settings.gradle", "xdl": "settings.gradle.xdl"}
# The line of the `plugins` list in the XDL settings file of the testbed after which the edit of the
# settings file adds `SETTINGS_PLUGINS_LINE`.
SETTINGS_PLUGINS_ANCHOR = '    { id "java-library-conventions" }\n'
# The line that the edit of the XDL settings file adds to the `plugins` list, and removes at the
# next edit. The distribution ships the plugin `declarative-plugins`; see `Run.edit_series`.
SETTINGS_PLUGINS_LINE = '    { id "declarative-plugins" }\n'
# The series with an edit, in the order of a run: the scenario of the series, its DSL, whether it
# times a build-file sync and not a fetch of `IDE_SYNC_MODEL`, and whether it edits the settings
# file and not the build file of `EDITED_PROJECT`.
EDIT_SERIES = [
    ("ideSyncIPProjectEdit", "xdl", False, False),
    ("ideSyncIPProjectEdit", "groovy", False, False),
    ("ideSyncIPProjectEdit", "kts", False, False),
    ("ideSyncIPSettingsEdit", "xdl", False, True),
    ("ideSyncIPSettingsEdit", "groovy", False, True),
    ("ideSyncIPSettingsEdit", "kts", False, True),
    ("buildFileSyncIPProjectEdit", "xdl", True, False),
    ("buildFileSyncIPProjectEdit", "kts", True, False),
    ("buildFileSyncIPSettingsEdit", "xdl", True, True),
    ("buildFileSyncIPSettingsEdit", "kts", True, True),
]
# The source file of the program that fetches a model in a daemon that stays warm; see
# `Run.model_fetch_client`.
MODEL_FETCH_CLIENT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "ModelFetchClient.java")

# The scenario of a CPU capture, which builds only XDL (`contributing/performance-measurements.md`,
# "What is measured").
CPU_SHARE_SCENARIO = "buildLogicChange"
# Each CPU share of a report: its key in `report.json`, before the `Percent` of a figure, and its
# title in the report. `cpu_shares_of` holds which stacks each share counts.
CPU_SHARES = [
    ("xdl", "XDL code"),
    ("xdlParse", "of which the lexers, the parsers and the AST"),
    ("pluginCodeCalledByXdl", "The code of plugins that XDL code calls, not counted as XDL code"),
    ("dependencyResolution", "Dependency resolution"),
    ("executionPlan", "Execution plan"),
    ("dependencyResolutionInExecutionPlan", "of which dependency resolution"),
]


def fail(message):
    sys.exit("error: " + message)


def output_of(command, cwd=None, env=None):
    """The output of `command`, standard error included, whatever its exit code. None when the
    program does not start.
    """
    try:
        return subprocess.run(command, cwd=cwd, env=env, text=True, stdout=subprocess.PIPE,
                              stderr=subprocess.STDOUT).stdout.strip()
    except OSError:
        return None


def checkout_state(directory):
    """The state of the checkout `directory`, for a report: its commit, its branch when HEAD is on
    one, and whether a tracked file has uncommitted changes. Only its path when Git reads no commit
    there.
    """
    commit = output_of(["git", "rev-parse", "HEAD"], cwd=directory)
    if not commit or " " in commit:
        return {"path": directory}
    branch = output_of(["git", "rev-parse", "--abbrev-ref", "HEAD"], cwd=directory)
    remote = output_of(["git", "config", "--get", "remote.origin.url"], cwd=directory)
    changes = output_of(["git", "status", "--porcelain", "--untracked-files=no"], cwd=directory)
    return {"path": directory, "remote": remote, "branch": None if branch == "HEAD" else branch, "commit": commit,
            "uncommittedChanges": bool(changes)}


def now():
    return datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def write_json(path, value):
    with open(path, "w") as out:
        json.dump(value, out, indent=2)
        out.write("\n")


def read_json(path):
    if not os.path.isfile(path):
        return None
    with open(path) as source:
        return json.load(source)


# region The distribution


def dist(args):
    gradle = os.path.abspath(args.gradle)
    xdl = os.path.abspath(args.xdl)
    install = os.path.abspath(args.install)
    if not os.path.isfile(os.path.join(gradle, "gradlew")):
        fail("no gradlew in %s" % gradle)
    if os.path.exists(install) and os.listdir(install):
        fail("%s is not empty; name a new directory, so that no file of another build stays" % install)
    command = ["./gradlew", "--include-build", xdl, "install", "-Pgradle_installPath=" + install]
    print("== %s (in %s)" % (" ".join(command), gradle), flush=True)
    if subprocess.call(command, cwd=gradle) != 0:
        fail("the build of the distribution failed")
    write_json(os.path.join(install, "xdl-perf-sources.json"),
               {"gradle": checkout_state(gradle), "xdl": checkout_state(xdl), "built": now()})
    print("Installed %s" % install)


# endregion

# region The run


def machine():
    info = {"os": "%s %s" % (platform.system(), platform.release()), "arch": platform.machine(),
            "cpus": os.cpu_count()}
    try:
        if platform.system() == "Darwin":
            info["cpu"] = subprocess.check_output(["sysctl", "-n", "machdep.cpu.brand_string"], text=True).strip()
            info["memoryBytes"] = int(subprocess.check_output(["sysctl", "-n", "hw.memsize"], text=True))
        elif os.path.exists("/proc/meminfo"):
            with open("/proc/meminfo") as source:
                info["memoryBytes"] = int(source.readline().split()[1]) * 1024
    except (OSError, subprocess.CalledProcessError, ValueError):
        pass
    return info


def has_measured_builds(series_dir):
    result = read_json(os.path.join(series_dir, "benchmark.json"))
    return bool(result) and any(i["phase"] == "MEASURE" and "total execution time" in i["values"]
                                for s in result["scenarios"] for i in s["iterations"])


def prune_compiled_scripts(user_home):
    for cache in glob.glob(os.path.join(user_home, "caches", "*", "kotlin-dsl")) \
            + glob.glob(os.path.join(user_home, "caches", "*", "groovy-dsl")):
        shutil.rmtree(cache, ignore_errors=True)


class Run:
    """One `run` command over a work directory: its paths, and the environment of its builds.
    `failures` holds the names of the steps that failed, which `run` reports at its end.
    """

    def __init__(self, args):
        self.distribution = os.path.abspath(args.distribution)
        self.testbed = os.path.abspath(args.testbed)
        self.work = os.path.abspath(args.work_dir)
        self.gradle = os.path.join(self.distribution, "bin", "gradle")
        self.user_home = os.path.join(self.work, "gradle-user-home")
        self.first_use_home = os.path.join(self.work, "first-use-gradle-user-home")
        self.first_use_dir = os.path.join(self.work, "first-use")
        self.cpu_shares_dir = os.path.join(self.work, "cpu-shares")
        self.xdl_gradle_sync_dir = os.path.join(self.work, "xdl-gradle-sync")
        self.script_models_dir = os.path.join(self.work, "script-models")
        self.edits_dir = os.path.join(self.work, "sync-after-edit")
        self.env = dict(os.environ)
        if args.java_home:
            self.env["JAVA_HOME"] = os.path.abspath(args.java_home)
        # The lines of the file of `--gradle-properties`, empty without the option.
        self.extra_properties = ""
        if args.gradle_properties:
            with open(args.gradle_properties) as source:
                self.extra_properties = source.read().rstrip("\n") + "\n"
        # The `gradle.properties` of each Gradle user home of the run, but for that of `first_use`:
        # `JVM_ARGS`, then `extra_properties`.
        self.properties = "org.gradle.jvmargs=%s\n" % JVM_ARGS + self.extra_properties
        self.failures = []

    def check(self):
        if not os.access(self.gradle, os.X_OK):
            fail("no executable bin/gradle in %s" % self.distribution)
        if not shutil.which("gradle-profiler"):
            fail("gradle-profiler is not on the PATH")
        if not self.env.get("JAVA_HOME"):
            fail("set JAVA_HOME or pass --java-home, so that the report names the JDK of the builds")
        for _, _, build in DSLS:
            if not os.path.isdir(os.path.join(self.testbed, build)):
                fail("no %s in %s" % (build, self.testbed))
        inside = os.path.commonpath([self.work, self.testbed]) == self.testbed
        # `profile-out` is the default output directory of Gradle Profiler, and the `.gitignore` of
        # the testbed ignores every `profile-out*`.
        if inside and not os.path.basename(self.work).startswith("profile-out"):
            fail("the work directory is in the testbed; name one outside, so that no build finds its files")

    def describe(self):
        """Writes `run.json`, the description of the run, and keeps the start time of an earlier run
        in the work directory. Fails when that run had another distribution, another build of it, or
        another commit of the testbed.
        """
        path = os.path.join(self.work, "run.json")
        previous = read_json(path) or {}
        testbed = checkout_state(self.testbed)
        if testbed.get("uncommittedChanges"):
            print("warning: the testbed has uncommitted changes", file=sys.stderr)
        description = {
            "started": previous.get("started", now()),
            "distribution": self.distribution,
            "gradleVersion": output_of([self.gradle, "--version"], env=self.env),
            "sources": read_json(os.path.join(self.distribution, "xdl-perf-sources.json")),
            "testbed": testbed,
            "java": output_of([os.path.join(self.env["JAVA_HOME"], "bin", "java"), "-version"]),
            "gradleProfiler": output_of(["gradle-profiler", "--version"], env=self.env),
            "machine": machine(),
        }
        for key in ("distribution", "testbed", "sources"):
            if previous and previous.get(key) != description[key] and key != "testbed":
                fail("%s holds results of another %s; name a new work directory" % (self.work, key))
        if previous and previous.get("testbed", {}).get("commit") != testbed.get("commit"):
            fail("%s holds results of another commit of the testbed; name a new work directory" % self.work)
        write_json(path, description)

    def step(self, name, command, cwd=None, log=None, env=None):
        print("== %s  %s" % (datetime.datetime.now().strftime("%F %T"), name), flush=True)
        env = env or self.env
        if log:
            with open(log, "w") as out:
                code = subprocess.call(command, cwd=cwd, env=env, stdout=out, stderr=subprocess.STDOUT)
        else:
            code = subprocess.call(command, cwd=cwd, env=env)
        if code != 0:
            print("== FAILED: %s" % name, flush=True)
            self.failures.append(name)
        return code == 0

    def profiler_series(self, name, scenario, dsl, prune):
        out = os.path.join(self.work, "series", name)
        if has_measured_builds(out):
            print("== %s is measured already" % name)
            return
        if prune:
            prune_compiled_scripts(self.user_home)
            free = os.statvfs(self.work).f_favail
            if free < INODES_OF_A_SCRIPT_SERIES:
                print("== FAILED: %s needs %d free inodes, and %s has %d"
                      % (name, INODES_OF_A_SCRIPT_SERIES, self.work, free))
                self.failures.append(name)
                return
        shutil.rmtree(out, ignore_errors=True)
        user_home = self.user_home
        if scenario in FIRST_USE_HOME_SCENARIOS:
            user_home = self.first_use_home
            self.stop_first_use_daemons()
            shutil.rmtree(user_home, ignore_errors=True)
            os.makedirs(user_home)
            # `clear-dir` of `ide-first-sync` in `java-extra-large.scenarios` keeps this file.
            with open(os.path.join(user_home, "gradle.properties"), "w") as properties:
                properties.write(self.properties)
        self.step(name, ["gradle-profiler", "--benchmark", "--scenario-file", SCENARIO_FILE,
                         "--csv-format", "long", "--gradle-version", self.distribution,
                         "--project-dir", os.path.join(self.testbed, BUILD[dsl]),
                         "--gradle-user-home", user_home, "--output-dir", out,
                         "%s_%s" % (dsl, scenario)])
        if scenario in FIRST_USE_HOME_SCENARIOS:
            self.stop_first_use_daemons()
            shutil.rmtree(user_home, ignore_errors=True)

    def stop_first_use_daemons(self):
        subprocess.call([self.gradle, "--stop", "-g", self.first_use_home], env=self.env,
                        stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)

    def first_use(self, dsl, runs):
        """Times the first-use builds of `dsl` that `first-use.csv` of `first_use_dir` lacks, up to
        `runs`: builds with no Gradle user home and no output of an earlier build. With
        `--gradle-properties`, the Gradle user home holds only a `gradle.properties` with
        `extra_properties`. Each build adds its row to that table, with the size of its Gradle user
        home, and a build that fails ends the series.

        Deliberate: the script times these builds, and not a scenario of Gradle Profiler. Gradle
        Profiler runs no scenario without a warm-up (`ide-first-sync` in
        `java-extra-large.scenarios`), which here is one more first-use build for each DSL. Its
        results hold no size of the Gradle user home.
        """
        table = os.path.join(self.first_use_dir, "first-use.csv")
        os.makedirs(self.first_use_dir, exist_ok=True)
        if not os.path.isfile(table):
            with open(table, "w") as out:
                out.write("dsl,run,wallClockSeconds,userHomeBytes\n")
        with open(table) as source:
            done = sum(1 for row in csv.DictReader(source) if row["dsl"] == dsl)
        build = os.path.join(self.testbed, BUILD[dsl])
        for run in range(done + 1, runs + 1):
            self.clear_for_first_use(build)
            if self.extra_properties:
                os.makedirs(self.first_use_home)
                with open(os.path.join(self.first_use_home, "gradle.properties"), "w") as out:
                    out.write(self.extra_properties)
            start = time.monotonic()
            passed = self.step("firstUse-%s, build %d of %d" % (dsl, run, runs),
                               [self.gradle, "-g", self.first_use_home, "-Dorg.gradle.jvmargs=" + JVM_ARGS,
                                "-Dorg.gradle.workers.max=%d" % WORKERS, "--dry-run", "classes"],
                               cwd=build, log=os.path.join(self.first_use_dir, "%s-%d.log" % (dsl, run)))
            seconds = time.monotonic() - start
            self.stop_first_use_daemons()
            if not passed:
                return
            size = int(subprocess.check_output(["du", "-sk", self.first_use_home], text=True).split()[0]) * 1024
            with open(table, "a") as out:
                out.write("%s,%d,%.1f,%d\n" % (dsl, run, seconds, size))
            print("   %.1f s, a Gradle user home of %d MiB" % (seconds, size // 2**20), flush=True)
        shutil.rmtree(self.first_use_home, ignore_errors=True)

    def xdl_gradle_sync(self, name, isolated_projects, cache_miss, warm_ups, runs):
        """Times the runs of `xdl-gradle-sync sync` on the XDL build that `<name>.csv` of
        `xdl_gradle_sync_dir` lacks, up to `runs`, after `warm_ups` runs whose time it does not
        keep. Each measured run adds its row to that table, and a run that fails ends the series. A
        resumed series runs its warm-ups again. With `cache_miss`, it deletes the configuration
        cache entries of the build before each run, the warm-ups included.

        With `isolated_projects`, it adds the property of isolated projects to `gradle.properties`
        in the Gradle user home of the run for the series, and writes `properties` there again at
        the end. `xdl-gradle-sync` has no option that passes an argument to Gradle.

        Deliberate: the script times the program, and not a scenario of Gradle Profiler. Gradle
        Profiler runs no external program as a measured build.
        """
        table = os.path.join(self.xdl_gradle_sync_dir, name + ".csv")
        os.makedirs(self.xdl_gradle_sync_dir, exist_ok=True)
        if not os.path.isfile(table):
            with open(table, "w") as out:
                out.write("run,wallClockSeconds\n")
        with open(table) as source:
            done = sum(1 for _ in csv.DictReader(source))
        if done >= runs:
            print("== %s is measured already" % name)
            return
        logs = "" if name == "xdl-gradle-sync" else name[len("xdl-gradle-sync-"):] + "-"
        properties = os.path.join(self.user_home, "gradle.properties")
        tool = os.path.join(self.distribution, "tools", "bin", "xdl-gradle-sync")
        build = os.path.join(self.testbed, BUILD["xdl"])
        # The daemon of the program then takes the JVM arguments of `gradle.properties` in the Gradle
        # user home of the run, which `run` writes, and not the 32 GiB heap that the testbed asks for.
        env = dict(self.env, GRADLE_USER_HOME=self.user_home)
        command = [tool, "sync", build, "--gradle-installation", self.distribution]
        if isolated_projects:
            with open(properties, "a") as out:
                out.write("org.gradle.unsafe.isolated-projects=true\n")
        try:
            for run in range(1 - warm_ups, runs + 1):
                if 0 < run <= done:
                    continue
                step = ("%s, run %d of %d" % (name, run, runs) if run > 0
                        else "%s, warm-up %d of %d" % (name, run + warm_ups, warm_ups))
                if cache_miss:
                    shutil.rmtree(os.path.join(build, ".gradle", "configuration-cache"), ignore_errors=True)
                start = time.monotonic()
                passed = self.step(step, command, env=env, log=os.path.join(
                    self.xdl_gradle_sync_dir,
                    logs + ("run-%d.log" % run if run > 0 else "warm-up-%d.log" % (run + warm_ups))))
                seconds = time.monotonic() - start
                if not passed:
                    break
                if run > 0:
                    with open(table, "a") as out:
                        out.write("%d,%.2f\n" % (run, seconds))
                    print("   %.2f s" % seconds, flush=True)
        finally:
            with open(properties, "w") as out:
                out.write(self.properties)
            subprocess.call([self.gradle, "--stop", "-g", self.user_home], env=self.env,
                            stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)

    def edit_series(self, scenario, dsl, build_file_sync, settings, warm_ups, runs):
        """Times `runs` syncs of the build of `dsl` with isolated projects, each after an edit of one
        file of the build, after `warm_ups` syncs with an edit whose time it does not keep. What a
        sync and each edit are is `contributing/performance-measurements.md`, "What is measured".
        With `build_file_sync`, a sync is a run of `xdl-gradle-sync sync` for XDL, and a fetch of
        the script models for the Kotlin DSL. Else it is a fetch of `IDE_SYNC_MODEL`. The program of
        `model_fetch_client` makes the fetches. The edited file is the settings file with
        `settings`, and else the build file of `EDITED_PROJECT`.

        The time of a fetch is the time from the request line that the script writes to the answer
        line of the program, and not the time that the answer line holds.

        Writes `<scenario>-<dsl>.csv` of `edits_dir` only when every sync passed, so a resumed
        series starts again. Writes the edited file again as it was at the end, also when a sync
        fails. Turns isolated projects on for `xdl-gradle-sync` as `Run.xdl_gradle_sync` does. Fails
        for a build-file sync of the Groovy DSL, which the procedure does not measure
        (`contributing/performance-measurements.md`, "What is measured").

        Deliberate: the script makes the edits and times the syncs, and not a scenario of Gradle
        Profiler, which has no mutator for these edits. Its `apply-build-script-change-to` appends a
        `println` statement, which is not valid XDL.

        Deliberate: the edit of the XDL settings file adds and removes a plugin of its `plugins`
        list, and appends no comment line as the other edits do. The reason is in "What is
        measured".
        """
        name = "%s-%s" % (scenario, dsl)
        if build_file_sync and dsl == "groovy":
            fail("no build-file sync of the Groovy DSL to time for %s" % name)
        xdl_gradle_sync = build_file_sync and dsl == "xdl"
        table = os.path.join(self.edits_dir, name + ".csv")
        os.makedirs(self.edits_dir, exist_ok=True)
        if os.path.isfile(table):
            with open(table) as source:
                if sum(1 for _ in csv.DictReader(source)) >= runs:
                    print("== %s is measured already" % name)
                    return
        build = os.path.join(self.testbed, BUILD[dsl])
        path = (os.path.join(build, SETTINGS_FILE[dsl]) if settings
                else os.path.join(build, EDITED_PROJECT, BUILD_FILE[dsl]))
        with open(path) as source:
            original = source.read()
        plugins = settings and dsl == "xdl"
        if plugins and original.count(SETTINGS_PLUGINS_ANCHOR) != 1:
            fail("no single %r in %s" % (SETTINGS_PLUGINS_ANCHOR, path))

        # The text of the edited file at the edit number `number`, which differs from the text of the
        # edit before it.
        def edited(number):
            if not plugins:
                return original + "// edit %d\n" % number
            if number % 2 == 0:
                return original
            return original.replace(SETTINGS_PLUGINS_ANCHOR, SETTINGS_PLUGINS_ANCHOR + SETTINGS_PLUGINS_LINE)

        properties = os.path.join(self.user_home, "gradle.properties")
        log = open(os.path.join(self.edits_dir, name + ".log"), "w")
        client = None
        seconds = []
        print("== %s  %s" % (datetime.datetime.now().strftime("%F %T"), name), flush=True)
        try:
            if xdl_gradle_sync:
                with open(properties, "a") as out:
                    out.write("org.gradle.unsafe.isolated-projects=true\n")
                command = [os.path.join(self.distribution, "tools", "bin", "xdl-gradle-sync"), "sync", build,
                           "--gradle-installation", self.distribution]
            else:
                client = self.model_fetch_client(build, self.user_home, build_file_sync, True, log)
            for run in range(1 - warm_ups, runs + 1):
                with open(path, "w") as out:
                    out.write(edited(run + warm_ups))
                start = time.monotonic()
                if client:
                    passed = fetched(client)
                else:
                    passed = subprocess.call(command, env=dict(self.env, GRADLE_USER_HOME=self.user_home),
                                             stdout=log, stderr=subprocess.STDOUT) == 0
                elapsed = time.monotonic() - start
                if not passed:
                    print("== FAILED: %s" % name, flush=True)
                    self.failures.append(name)
                    return
                print("   %s %.2f s" % ("run %d" % run if run > 0 else "warm-up", elapsed), flush=True)
                if run > 0:
                    seconds.append(elapsed)
            with open(table, "w") as out:
                out.write("run,wallClockSeconds\n")
                for run, elapsed in enumerate(seconds, 1):
                    out.write("%d,%.2f\n" % (run, elapsed))
        finally:
            with open(path, "w") as out:
                out.write(original)
            if client:
                client.stdin.close()
                client.wait()
            log.close()
            with open(properties, "w") as out:
                out.write(self.properties)
            subprocess.call([self.gradle, "--stop", "-g", self.user_home], env=self.env,
                            stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)

    def model_fetch_client(self, build, user_home, script_models, isolated_projects, log):
        """Starts the program `MODEL_FETCH_CLIENT` for the build `build` and the Gradle user home
        `user_home`, and returns its process. The program fetches one model for each call of
        `fetched`, over one connection of the Tooling API, so that one daemon serves the fetches.
        The model is that of the scripts of the Kotlin DSL with `script_models`, which the program
        asks for with `SCRIPT_MODELS_TASK` and `SCRIPT_MODELS_JVM_ARG`, and else `IDE_SYNC_MODEL`.
        The daemon has `JVM_ARGS` and `WORKERS`. The output of Gradle goes to the file `log`.
        """
        jars = glob.glob(os.path.join(self.distribution, "tools", "lib", "gradle-tooling-api-shaded-*.jar")) \
            + glob.glob(os.path.join(self.distribution, "tools", "lib", "slf4j-*.jar"))
        command = [os.path.join(self.env["JAVA_HOME"], "bin", "java"), "-cp", os.pathsep.join(jars),
                   MODEL_FETCH_CLIENT, build, self.distribution, user_home,
                   SCRIPT_MODELS_MODEL if script_models else IDE_SYNC_MODEL]
        command += ["--jvm-arg=" + argument for argument in JVM_ARGS.split()]
        if script_models:
            command += ["--jvm-arg=" + SCRIPT_MODELS_JVM_ARG, "--task=" + SCRIPT_MODELS_TASK]
        if isolated_projects:
            command.append("-Dorg.gradle.unsafe.isolated-projects=true")
        command.append("-Dorg.gradle.workers.max=%d" % WORKERS)
        return subprocess.Popen(command, env=self.env, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=log,
                                text=True)

    def script_models(self, name, isolated_projects, cache_miss, warm_ups, runs):
        """Times `runs` fetches of the script models of the Kotlin DSL build, in a daemon that stays
        warm, after `warm_ups` fetches whose time it does not keep. With `cache_miss`, it deletes the
        configuration cache entries of the build before each fetch, the warm-ups included. The time
        of a fetch is that of `edit_series`.

        Writes `<name>.csv` of `script_models_dir` only when every fetch passed, so a resumed series
        starts again.

        Deliberate: the script times the fetches, and not a scenario of Gradle Profiler. The fetch
        is then the same request as in `edit_series` and in `script_models_first_use`, which Gradle
        Profiler cannot run.
        """
        table = os.path.join(self.script_models_dir, name + ".csv")
        os.makedirs(self.script_models_dir, exist_ok=True)
        if os.path.isfile(table):
            with open(table) as source:
                if sum(1 for _ in csv.DictReader(source)) >= runs:
                    print("== %s is measured already" % name)
                    return
        build = os.path.join(self.testbed, BUILD["kts"])
        seconds = []
        print("== %s  %s" % (datetime.datetime.now().strftime("%F %T"), name), flush=True)
        log = open(os.path.join(self.script_models_dir, name + ".log"), "w")
        client = self.model_fetch_client(build, self.user_home, True, isolated_projects, log)
        try:
            for run in range(1 - warm_ups, runs + 1):
                if cache_miss:
                    shutil.rmtree(os.path.join(build, ".gradle", "configuration-cache"), ignore_errors=True)
                start = time.monotonic()
                passed = fetched(client)
                elapsed = time.monotonic() - start
                if not passed:
                    print("== FAILED: %s" % name, flush=True)
                    self.failures.append(name)
                    return
                print("   %s %.2f s" % ("run %d" % run if run > 0 else "warm-up", elapsed), flush=True)
                if run > 0:
                    seconds.append(elapsed)
            with open(table, "w") as out:
                out.write("run,wallClockSeconds\n")
                for run, elapsed in enumerate(seconds, 1):
                    out.write("%d,%.2f\n" % (run, elapsed))
        finally:
            client.stdin.close()
            client.wait()
            log.close()
            subprocess.call([self.gradle, "--stop", "-g", self.user_home], env=self.env,
                            stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)

    def clear_for_first_use(self, build):
        """Stops the daemons of `first_use_home`, and removes that Gradle user home and what an
        earlier build left in the build `build`, as a build of `first_use` starts.
        """
        self.stop_first_use_daemons()
        for directory in (self.first_use_home, os.path.join(build, ".gradle"),
                          os.path.join(build, "build-logic", ".gradle"),
                          os.path.join(build, "build-logic", "build")):
            shutil.rmtree(directory, ignore_errors=True)

    def script_models_first_use(self, scenario, name, isolated_projects, runs):
        """Times the first-use fetches of the script models of the Kotlin DSL build that
        `<name>.csv` of `script_models_dir` lacks, up to `runs`. Such a fetch has the state of a run
        of `xdl_gradle_sync_first_use`, and a daemon and a program of `model_fetch_client` of its
        own. Each fetch adds its row to the table, and a fetch that fails ends the series.

        The time of a fetch is the time from the start of the program to its answer line, since
        `xdl_gradle_sync_first_use` times a program from its start.
        """
        table = os.path.join(self.script_models_dir, name + ".csv")
        os.makedirs(self.script_models_dir, exist_ok=True)
        if not os.path.isfile(table):
            with open(table, "w") as out:
                out.write("run,wallClockSeconds\n")
        with open(table) as source:
            done = sum(1 for _ in csv.DictReader(source))
        build = os.path.join(self.testbed, BUILD["kts"])
        for run in range(done + 1, runs + 1):
            self.clear_for_first_use(build)
            os.makedirs(self.first_use_home)
            with open(os.path.join(self.first_use_home, "gradle.properties"), "w") as out:
                out.write(self.properties)
            step = "%s-kts, run %d of %d" % (scenario, run, runs)
            print("== %s  %s" % (datetime.datetime.now().strftime("%F %T"), step), flush=True)
            with open(os.path.join(self.script_models_dir, "%s-%d.log" % (name, run)), "w") as log:
                start = time.monotonic()
                client = self.model_fetch_client(build, self.first_use_home, True, isolated_projects, log)
                passed = fetched(client)
                seconds = time.monotonic() - start
                client.stdin.close()
                client.wait()
            self.stop_first_use_daemons()
            if not passed:
                print("== FAILED: %s" % step, flush=True)
                self.failures.append(step)
                return
            with open(table, "a") as out:
                out.write("%d,%.2f\n" % (run, seconds))
            print("   %.2f s" % seconds, flush=True)
        shutil.rmtree(self.first_use_home, ignore_errors=True)

    def xdl_gradle_sync_first_use(self, scenario, name, isolated_projects, runs):
        """Times the first-use runs of `xdl-gradle-sync sync` on the XDL build that `<name>.csv` of
        `xdl_gradle_sync_dir` lacks, up to `runs`. Such a run has the state of a build of
        `first_use`, and no build of Gradle runs before it
        (`contributing/performance-measurements.md`, "What is measured"). Its Gradle user home holds
        only a `gradle.properties` with `properties`, and with the property of isolated projects
        with `isolated_projects`. Each run adds its row to the table, and a run that fails ends the
        series.

        Deliberate: the script times the program, and not a scenario of Gradle Profiler; see
        `xdl_gradle_sync`.
        """
        table = os.path.join(self.xdl_gradle_sync_dir, name + ".csv")
        os.makedirs(self.xdl_gradle_sync_dir, exist_ok=True)
        if not os.path.isfile(table):
            with open(table, "w") as out:
                out.write("run,wallClockSeconds\n")
        with open(table) as source:
            done = sum(1 for _ in csv.DictReader(source))
        build = os.path.join(self.testbed, BUILD["xdl"])
        env = dict(self.env, GRADLE_USER_HOME=self.first_use_home)
        for run in range(done + 1, runs + 1):
            self.clear_for_first_use(build)
            # The daemon of the program takes its JVM arguments from this file, as in `xdl_gradle_sync`.
            os.makedirs(self.first_use_home)
            with open(os.path.join(self.first_use_home, "gradle.properties"), "w") as out:
                out.write(self.properties)
                if isolated_projects:
                    out.write("org.gradle.unsafe.isolated-projects=true\n")
            start = time.monotonic()
            passed = self.step("%s-xdl, run %d of %d" % (scenario, run, runs),
                               [os.path.join(self.distribution, "tools", "bin", "xdl-gradle-sync"), "sync", build,
                                "--gradle-installation", self.distribution],
                               env=env, log=os.path.join(self.xdl_gradle_sync_dir, "%s-%d.log" % (name, run)))
            seconds = time.monotonic() - start
            self.stop_first_use_daemons()
            if not passed:
                return
            with open(table, "a") as out:
                out.write("%d,%.2f\n" % (run, seconds))
            print("   %.2f s" % seconds, flush=True)
        shutil.rmtree(self.first_use_home, ignore_errors=True)

    def cpu_capture(self, capture, captures):
        """Takes the CPU capture number `capture` of `captures`, one build of `CPU_SHARE_SCENARIO`
        in XDL under async-profiler, into `capture-<capture>` of `cpu_shares_dir`. Takes no capture
        whose directory holds CPU stacks already, and fails one that writes none.
        """
        out = os.path.join(self.cpu_shares_dir, "capture-%d" % capture)
        if stacks_of(out):
            print("== cpuShares, capture %d is taken already" % capture)
            return
        shutil.rmtree(out, ignore_errors=True)
        name = "cpuShares, capture %d of %d" % (capture, captures)
        passed = self.step(name, ["gradle-profiler", "--profile", "async-profiler-all",
                                  "--scenario-file", SCENARIO_FILE, "--gradle-version", self.distribution,
                                  "--project-dir", os.path.join(self.testbed, BUILD["xdl"]),
                                  "--gradle-user-home", self.user_home, "--output-dir", out, "--iterations", "1",
                                  "xdl_%s" % CPU_SHARE_SCENARIO])
        if passed and not stacks_of(out):
            print("== FAILED: %s wrote no CPU stacks" % name, flush=True)
            self.failures.append(name)


def fetched(client):
    """Asks `client`, a process of `Run.model_fetch_client`, for one fetch of its model, and waits
    for its answer. True when the fetch passed.
    """
    client.stdin.write("\n")
    client.stdin.flush()
    return client.stdout.readline().strip().isdigit()


def stacks_of(capture_dir):
    """The file of the collapsed CPU stacks that Gradle Profiler wrote under `capture_dir`, which
    holds a stack and the number of its samples on each line. None when there is no such file.
    """
    found = sorted(glob.glob(os.path.join(capture_dir, "**", "*cpu-raw-stacks.txt"), recursive=True))
    return found[0] if found else None


def run(args):
    measurable = [s for s, _ in SCENARIOS]
    selected = set(args.scenarios.split(",")) if args.scenarios else set(measurable) - OPTIONAL_SCENARIOS
    selected |= set(args.also.split(",")) if args.also else set()
    unknown = selected - set(measurable)
    if unknown:
        fail("no scenario %s; the scenarios are %s" % (", ".join(sorted(unknown)), ", ".join(measurable)))
    dsls = args.dsls.split(",") if args.dsls else [dsl for dsl, _, _ in DSLS]
    if set(dsls) - set(LABEL):
        fail("the DSLs are %s" % ", ".join(LABEL))

    measurement = Run(args)
    measurement.check()
    os.makedirs(measurement.user_home, exist_ok=True)
    measurement.describe()
    # Gradle Profiler first runs a build that reads the build's model, with the JVM arguments of
    # the build and not those of the scenario. The testbed asks for a 32 GiB heap.
    with open(os.path.join(measurement.user_home, "gradle.properties"), "w") as out:
        out.write(measurement.properties)

    for name, scenario, dsl, prune in PROFILER_SERIES:
        if scenario in selected and dsl in dsls:
            measurement.profiler_series(name, scenario, dsl, prune)
    for scenario, name, isolated_projects, cache_miss in XDL_GRADLE_SYNC_SERIES:
        if scenario in selected and "xdl" in dsls:
            measurement.xdl_gradle_sync(name, isolated_projects, cache_miss,
                                        XDL_GRADLE_SYNC_WARM_UPS, XDL_GRADLE_SYNC_RUNS)
    for scenario, name, isolated_projects, cache_miss, warm_ups, runs in SCRIPT_MODELS_SERIES:
        if scenario in selected and "kts" in dsls:
            measurement.script_models(name, isolated_projects, cache_miss, warm_ups, runs)
    for scenario, dsl, build_file_sync, settings in EDIT_SERIES:
        if scenario in selected and dsl in dsls:
            measurement.edit_series(scenario, dsl, build_file_sync, settings, EDIT_WARM_UPS, EDIT_RUNS)
    for scenario, name, isolated_projects in BUILD_FILE_SYNC_FIRST_USE:
        if scenario in selected and "xdl" in dsls:
            measurement.xdl_gradle_sync_first_use(scenario, name, isolated_projects, args.first_use_runs)
        if scenario in selected and "kts" in dsls:
            measurement.script_models_first_use(scenario, name, isolated_projects, args.first_use_runs)
    if "firstUse" in selected:
        for dsl in ("xdl", "groovy", "kts"):
            if dsl in dsls:
                measurement.first_use(dsl, args.first_use_runs)
    if args.cpu_captures:
        # A report reads the packages from this file, and reads no distribution; see
        # `collect_cpu_shares`.
        os.makedirs(measurement.cpu_shares_dir, exist_ok=True)
        write_json(os.path.join(measurement.cpu_shares_dir, "code-origins.json"),
                   code_origins(measurement.distribution))
    for capture in range(1, args.cpu_captures + 1):
        measurement.cpu_capture(capture, args.cpu_captures)
    report(args)
    if measurement.failures:
        sys.exit("failed: " + ", ".join(measurement.failures))


# endregion

# region The report


def summary(values):
    return {
        "builds": len(values),
        "medianSeconds": round(statistics.median(values), 2),
        "minSeconds": round(min(values), 2),
        "maxSeconds": round(max(values), 2),
        "seconds": [round(v, 2) for v in values],
    }


def collect(work):
    """The times of the measured builds in the work directory `work`, in seconds, as
    `{(scenario, dsl): {"total": [...], "configuration": [...], "series": {...}}}`.

    An entry pools the series of its scenario and its DSL, such as the two cold series of XDL, and
    its `series` holds the median total time of each. Its `configuration` is empty for a scenario
    of `REUSED_ENTRY_SCENARIOS`. An entry of `firstUse` has `userHomeBytes` in place of
    `configuration` and `series`. An entry of a series of `XDL_GRADLE_SYNC_SERIES`, of
    `SCRIPT_MODELS_SERIES`, of `BUILD_FILE_SYNC_FIRST_USE` or of `EDIT_SERIES` has only `total`, the
    times of the measured runs of the series.
    """
    results = {}
    for path in sorted(glob.glob(os.path.join(work, "series", "*", "benchmark.json"))):
        series = os.path.basename(os.path.dirname(path))
        for measured in read_json(path)["scenarios"]:
            dsl, _, scenario = measured["definition"]["name"].partition("_")
            builds = [i["values"] for i in measured["iterations"]
                      if i["phase"] == "MEASURE" and "total execution time" in i["values"]]
            if not builds:
                continue
            entry = results.setdefault((scenario, dsl), {"total": [], "configuration": [], "series": {}})
            total = [b["total execution time"] / 1000.0 for b in builds]
            entry["total"] += total
            if scenario not in REUSED_ENTRY_SCENARIOS:
                entry["configuration"] += [value / 1000.0 for b in builds for key, value in b.items()
                                           if "ConfigureBuild" in key]
            entry["series"][series] = round(statistics.median(total), 2)
    table = os.path.join(work, "first-use", "first-use.csv")
    if os.path.isfile(table):
        with open(table) as source:
            for row in csv.DictReader(source):
                entry = results.setdefault(("firstUse", row["dsl"]), {"total": [], "userHomeBytes": []})
                entry["total"].append(float(row["wallClockSeconds"]))
                entry["userHomeBytes"].append(int(row["userHomeBytes"]))
    tables = [(scenario, "xdl", "xdl-gradle-sync", name) for scenario, name, _, _ in XDL_GRADLE_SYNC_SERIES]
    tables += [(series[0], "kts", "script-models", series[1]) for series in SCRIPT_MODELS_SERIES]
    for scenario, name, _ in BUILD_FILE_SYNC_FIRST_USE:
        tables += [(scenario, "xdl", "xdl-gradle-sync", name), (scenario, "kts", "script-models", name)]
    for scenario, dsl, directory, name in tables:
        table = os.path.join(work, directory, name + ".csv")
        if os.path.isfile(table):
            with open(table) as source:
                seconds = [float(row["wallClockSeconds"]) for row in csv.DictReader(source)]
            if seconds:
                results[(scenario, dsl)] = {"total": seconds}
    for scenario, dsl, _, _ in EDIT_SERIES:
        table = os.path.join(work, "sync-after-edit", "%s-%s.csv" % (scenario, dsl))
        if os.path.isfile(table):
            with open(table) as source:
                results[(scenario, dsl)] = {"total": [float(row["wallClockSeconds"])
                                                      for row in csv.DictReader(source)]}
    return results


# The start of a frame of the class by which Gradle applies a plugin. A plugin that the distribution
# ships has no frame of the kind `plugin` of `cpu_shares_of`.
PLUGIN_APPLICATION = "org.gradle.api.internal.plugins.DefaultPluginManager."
RESOLUTION_PACKAGES = ("org.gradle.api.internal.artifacts", "org.gradle.internal.component",
                       "org.gradle.internal.resolve")
PLAN_PACKAGES = ("org.gradle.execution.plan",)
JDK_PACKAGES = ("java.", "javax.", "jdk.", "sun.", "com.sun.")
# The start of the name of a jar of XDL code in `lib/` of a distribution: a module of this
# repository, or with `gradle-`, a project of the Gradle integration.
XDL_JAR = re.compile(r"(gradle-)?xdl-")
# The start of the name of a jar of the lexers, the parsers and the AST.
XDL_PARSER_JAR = re.compile(r"xdl-(text|schema|data)-")


def code_origins(distribution):
    """The packages of the classes in the jars under `lib/` of the distribution `distribution`, as
    sorted lists: `distribution` for every jar, `xdl` for the jars of `XDL_JAR` and `xdlParsers` for
    those of `XDL_PARSER_JAR`. Fails when `xdl` or `xdlParsers` would be empty.

    Deliberate: whether a class is XDL code is read from the name of its jar. A name of a package
    in the text of a stack, as in `capture-jfr-shares.sh` of gradle/bt-performance-templates, is not
    used. A renamed package then needs no change here. Such a name also matches the name of an XDL
    type in the signature of a frame of other code.
    """
    origins = {"xdl": set(), "xdlParsers": set(), "distribution": set()}
    for jar in glob.glob(os.path.join(distribution, "lib", "**", "*.jar"), recursive=True):
        with zipfile.ZipFile(jar) as archive:
            packages = {os.path.dirname(name).replace("/", ".") for name in archive.namelist()
                        if name.endswith(".class") and not name.startswith("META-INF/")}
        origins["distribution"] |= packages
        if XDL_JAR.match(os.path.basename(jar)):
            origins["xdl"] |= packages
        if XDL_PARSER_JAR.match(os.path.basename(jar)):
            origins["xdlParsers"] |= packages
    if not origins["xdl"] or not origins["xdlParsers"]:
        fail("no XDL jar in %s" % os.path.join(distribution, "lib"))
    return {key: sorted(packages) for key, packages in origins.items()}


def package_of(frame):
    """The package of the class of `frame`, a frame of a collapsed stack. None for a native frame,
    and for a frame whose name holds no package.
    """
    name = frame.partition("(")[0]
    if "::" in name or ".dylib." in name or ".so." in name or ".dll." in name:
        return None
    parts = name.split(".")
    return ".".join(parts[:-2]) if len(parts) > 2 else None


def cpu_shares_of(stacks, origins):
    """The CPU shares of the capture whose file of CPU stacks is `stacks`: the number of its samples,
    and each share of `CPU_SHARES` in percent of them. None when the file holds no sample.
    `origins` is the result of `code_origins` for the distribution of the capture. Which stacks a
    share counts is `contributing/performance-measurements.md`, "What is measured".

    Deliberate: a share counts a sample for each kind of code on its stack, and not only for the
    code of its leaf frame. XDL code calls other code for most of its samples. By leaf frame, XDL
    code had 0.1% to 0.2% of the samples of each of the 3 captures of the reference measurement of
    that document (method of the count by leaf frame not recorded). By stack, the median of its
    share was 2.6%.

    Deliberate: a stack with plugin code after its last frame of XDL code counts for
    `pluginCodeCalledByXdl`, and not for `xdl`. The reason is in "What is measured".
    """
    xdl, parsers, distribution = (set(origins[key]) for key in ("xdl", "xdlParsers", "distribution"))
    kinds = {}

    # The kind of the code of `frame`, by the package of its class. The kind `plugin` is the build
    # logic of the build and its dependencies, whose packages are of no jar of the distribution.
    def kind_of(frame):
        package = package_of(frame)
        if package is None:
            return None
        if package not in kinds:
            kinds[package] = ("parser" if package in parsers else "xdl" if package in xdl
                              else "platform" if package in distribution or package.startswith(JDK_PACKAGES)
                              else "plugin")
        return kinds[package]

    counts = dict.fromkeys(["total"] + [key for key, _ in CPU_SHARES], 0)
    with open(stacks, errors="replace") as source:
        for line in source:
            stack, _, samples = line.rstrip().rpartition(" ")
            if not samples.isdigit():
                continue
            n = int(samples)
            counts["total"] += n
            frames = stack.split(";")
            of_frames = [kind_of(frame) for frame in frames]
            last = max((i for i, kind in enumerate(of_frames) if kind in ("xdl", "parser")), default=None)
            if last is not None:
                if "plugin" in of_frames[last + 1:] or any(PLUGIN_APPLICATION in frame for frame in frames[last + 1:]):
                    counts["pluginCodeCalledByXdl"] += n
                else:
                    counts["xdl"] += n
                    if "parser" in of_frames:
                        counts["xdlParse"] += n
            packages = [package_of(frame) or "" for frame in frames]
            resolution = any(package.startswith(RESOLUTION_PACKAGES) for package in packages)
            plan = any(package.startswith(PLAN_PACKAGES) for package in packages)
            if resolution:
                counts["dependencyResolution"] += n
            if plan:
                counts["executionPlan"] += n
            if resolution and plan:
                counts["dependencyResolutionInExecutionPlan"] += n
    if not counts["total"]:
        return None
    shares = {"samples": counts["total"]}
    for key, _ in CPU_SHARES:
        shares[key + "Percent"] = round(100.0 * counts[key] / counts["total"], 2)
    return shares


def collect_cpu_shares(work):
    """The `cpuShares` of a report: the shares of each CPU capture in the work directory `work`, in
    the order of the captures, and the median of each share over them. None when no capture has
    samples, and when `work` has no `cpu-shares/code-origins.json`, which `run` writes.
    """
    origins = read_json(os.path.join(work, "cpu-shares", "code-origins.json"))
    if not origins:
        return None
    captures = []
    for directory in sorted(glob.glob(os.path.join(work, "cpu-shares", "capture-*")),
                            key=lambda d: int(d.rpartition("-")[2])):
        stacks = stacks_of(directory)
        shares = stacks and cpu_shares_of(stacks, origins)
        if shares:
            captures.append(shares)
    if not captures:
        return None
    median = {key + "Percent": round(statistics.median(c[key + "Percent"] for c in captures), 2)
              for key, _ in CPU_SHARES}
    return {"scenario": CPU_SHARE_SCENARIO, "dsl": "XDL", "event": "cpu", "captures": captures, "median": median}


def build_report(work):
    """The report of the work directory `work`, as `report.json` holds it. Fails when `work` holds
    no measured build.

    A row of its `comparison` holds, for a scenario with results, the summary of each DSL under the
    label of the DSL. Its `ratioToXdl` is the median of each other DSL divided by the median of XDL.
    Its `cpuShares` is null for a work directory with no CPU capture; see `collect_cpu_shares`.

    A row of a build-file sync has no result of the Groovy DSL. The `builds` of its results is the
    number of the measured runs of `xdl-gradle-sync`, or of the measured fetches of the script
    models.
    """
    results = collect(work)
    if not results:
        fail("no results in %s" % work)
    comparison = []
    for scenario, title in SCENARIOS:
        row = {"scenario": scenario, "title": title, "heap": HEAP.get(scenario, "6 GiB"), "results": {}}
        for dsl, label, _ in DSLS:
            entry = results.get((scenario, dsl))
            if not entry:
                continue
            result = summary(entry["total"])
            if entry.get("configuration"):
                result["configurationMedianSeconds"] = round(statistics.median(entry["configuration"]), 2)
            if entry.get("userHomeBytes"):
                result["userHomeMedianBytes"] = int(statistics.median(entry["userHomeBytes"]))
            if entry.get("series"):
                result["seriesMedianSeconds"] = entry["series"]
            row["results"][label] = result
        xdl = row["results"].get("XDL")
        if xdl:
            row["ratioToXdl"] = {label: round(result["medianSeconds"] / xdl["medianSeconds"], 2)
                                 for label, result in row["results"].items() if label != "XDL"}
        if row["results"]:
            comparison.append(row)
    return {
        "format": REPORT_FORMAT,
        "generated": now(),
        "run": published_run(read_json(os.path.join(work, "run.json")) or {}),
        "method": {"tasks": "classes --dry-run", "jvmArgs": JVM_ARGS, "workers": WORKERS,
                   "statistic": "the median of the measured builds",
                   "ideSyncModel": IDE_SYNC_MODEL,
                   "scriptModelsModel": SCRIPT_MODELS_MODEL,
                   "scenarios": os.path.relpath(SCENARIO_FILE, XDL_CHECKOUT)},
        "comparison": comparison,
        "cpuShares": collect_cpu_shares(work),
    }


def published_run(described):
    """What a report says of a run: `run.json` with no path of the machine, so that the report can be committed."""
    def source(state):
        return {key: value for key, value in (state or {}).items() if key != "path"} or None

    sources = described.get("sources") or {}
    version = next((line.split()[1] for line in (described.get("gradleVersion") or "").splitlines()
                    if line.startswith("Gradle ")), None)
    return {
        "started": described.get("started"),
        "gradleVersion": version,
        "gradle": source(sources.get("gradle")),
        "xdl": source(sources.get("xdl")),
        "testbed": source(described.get("testbed")),
        "java": (described.get("java") or "").splitlines()[0] if described.get("java") else None,
        "gradleProfiler": described.get("gradleProfiler"),
        "machine": described.get("machine"),
    }


def seconds_text(value):
    if value >= 60:
        minutes, rest = divmod(round(value), 60)
        return "%dm%02ds" % (minutes, rest)
    return "%.1fs" % value


def source_text(state):
    if not state or not state.get("commit"):
        return "unknown"
    return "`%s`%s%s" % (state["commit"][:12], " of `%s`" % state["branch"] if state.get("branch") else "",
                         ", with uncommitted changes" if state.get("uncommittedChanges") else "")


def markdown(result):
    lines = ["# Configuration time: Kotlin DSL, Groovy DSL and XDL", "",
             "The median of the total time of `classes --dry-run`, with the median of the configuration "
             "phase where Gradle Profiler measured it, and the number of measured builds. An IDE sync is "
             "a fetch of the model `IdeaProject` over the Tooling API, and not `classes --dry-run`. A "
             "build-file sync is the step that gives an editor what it needs to assist in the build files: "
             "a run of `xdl-gradle-sync` for XDL, and a fetch of the model `KotlinDslScriptsModel` for the "
             "Kotlin DSL. The report has no build-file sync of the Groovy DSL.", "",
             "| Scenario | Kotlin DSL | Groovy DSL | XDL | Kotlin DSL / XDL | Groovy DSL / XDL |",
             "|---|---|---|---|---|---|"]
    for row in result["comparison"]:
        cells = []
        for _, label, _ in DSLS:
            r = row["results"].get(label)
            if not r:
                cells.append("–")
                continue
            configuration = r.get("configurationMedianSeconds")
            cells.append("%s (%sn=%d)" % (seconds_text(r["medianSeconds"]),
                                         "configuration %s, " % seconds_text(configuration) if configuration else "",
                                         r["builds"]))
        ratios = row.get("ratioToXdl", {})
        cells += ["%.1f×" % ratios[label] if label in ratios else "–" for label in ("Kotlin DSL", "Groovy DSL")]
        lines.append("| %s | %s |" % (row["title"], " | ".join(cells)))
    first_use = next((row for row in result["comparison"] if row["scenario"] == "firstUse"), None)
    if first_use:
        sizes = ["%s %d MiB" % (label, r["userHomeMedianBytes"] // 2**20)
                 for label, r in first_use["results"].items() if "userHomeMedianBytes" in r]
        lines += ["", "The Gradle user home after a first use: %s." % ", ".join(sizes)]
    cold = next((row for row in result["comparison"] if row["scenario"] == "cachedScripts"), None)
    series = cold and cold["results"].get("XDL", {}).get("seriesMedianSeconds")
    if series and len(series) > 1:
        lines += ["", "The cold series of XDL, before and after the other two DSLs: %s."
                  % ", ".join(seconds_text(value) for _, value in sorted(series.items()))]
    sync = next((row for row in result["comparison"] if row["scenario"] == "ideSync"), None)
    series = sync and sync["results"].get("XDL", {}).get("seriesMedianSeconds")
    if series and len(series) > 1:
        lines += ["", "The IDE sync series of XDL, before and after the other two DSLs: %s."
                  % ", ".join(seconds_text(value) for _, value in sorted(series.items()))]
    shares = result.get("cpuShares")
    if shares:
        captures = shares["captures"]
        lines += ["", "The CPU samples of an XDL build of `%s`, by the code that a stack holds: the median of %d "
                  "captures of about %d samples each." % (TITLE[shares["scenario"]], len(captures),
                                                         statistics.median(c["samples"] for c in captures)),
                  "", "| Stacks | Share of the CPU samples | Each capture |", "|---|---|---|"]
        for key, title in CPU_SHARES:
            lines.append("| %s | %.1f%% | %s |" % (
                title, shares["median"][key + "Percent"],
                ", ".join("%.1f%%" % c[key + "Percent"] for c in captures)))
    described = result["run"]
    m = described.get("machine") or {}
    lines += ["",
              "- Gradle %s, built from gradle/gradle %s and XDL %s." % (
                  described.get("gradleVersion") or "unknown", source_text(described.get("gradle")),
                  source_text(described.get("xdl"))),
              "- Testbed: %s." % source_text(described.get("testbed")),
              "- JDK: %s. %s." % (described.get("java") or "unknown",
                                 described.get("gradleProfiler") or "Gradle Profiler unknown"),
              "- Machine: %s, %s, %s CPUs%s." % (
                  m.get("os"), m.get("cpu", m.get("arch")), m.get("cpus"),
                  ", %d GiB" % (m["memoryBytes"] // 2**30) if m.get("memoryBytes") else ""),
              "- JVM arguments and workers: `%s`, but for the heap that a scenario names; %d workers. Started %s." % (
                  result["method"]["jvmArgs"], result["method"]["workers"], described.get("started")),
              ""]
    return "\n".join(lines)


SVG_COLORS = {"Kotlin DSL": "#7f52ff", "Groovy DSL": "#4298b8", "XDL": "#02303a"}


def svg(result):
    """The chart of a report: for each row of its `comparison`, a bar per DSL for the
    `medianSeconds` of its result.

    Deliberate: each scenario has a scale of its own, and the chart has no scale for all of them. In
    the reference measurement of `contributing/performance-measurements.md`, the medians of two
    scenarios differ by a factor of 20.
    """
    width, left, right, bar, gap, group_gap = 880, 330, 210, 16, 4, 22
    rows = result["comparison"]
    shares = result.get("cpuShares")
    height = 74 + sum(len(row["results"]) * (bar + gap) + group_gap for row in rows) + (38 if shares else 22)
    out = ['<svg xmlns="http://www.w3.org/2000/svg" width="%d" height="%d" viewBox="0 0 %d %d" '
           'font-family="-apple-system, Segoe UI, Helvetica, Arial, sans-serif" font-size="12">'
           % (width, height, width, height),
           '<rect width="100%" height="100%" fill="#ffffff"/>',
           '<text x="16" y="26" font-size="15" font-weight="600" fill="#1f2328">'
           'Time of classes --dry-run, of an IDE sync or of a build-file sync, 8,190 projects (median, lower is better)</text>']
    x = 16
    for _, label, _ in DSLS:
        out.append('<rect x="%d" y="40" width="12" height="12" rx="2" fill="%s"/>' % (x, SVG_COLORS[label]))
        out.append('<text x="%d" y="50" fill="#1f2328">%s</text>' % (x + 18, label))
        x += 34 + 7 * len(label)
    y = 74
    for row in rows:
        scale = (width - left - right) / max(r["medianSeconds"] for r in row["results"].values())
        top = y
        for _, label, _ in DSLS:
            r = row["results"].get(label)
            if not r:
                continue
            w = max(1.0, r["medianSeconds"] * scale)
            out.append('<rect x="%d" y="%d" width="%.1f" height="%d" rx="2" fill="%s"/>'
                       % (left, y, w, bar, SVG_COLORS[label]))
            ratio = row.get("ratioToXdl", {}).get(label)
            text = "%s, n=%d%s" % (seconds_text(r["medianSeconds"]), r["builds"],
                                   " (%.1f\u00d7 XDL)" % ratio if ratio else "")
            out.append('<text x="%.1f" y="%d" fill="#1f2328">%s</text>' % (left + w + 6, y + bar - 4, text))
            y += bar + gap
        out.append('<text x="%d" y="%.0f" fill="#1f2328" text-anchor="end">%s</text>'
                   % (left - 12, (top + y - gap) / 2 + 4, row["title"]))
        y += group_gap
    if shares:
        out.append('<text x="16" y="%d" fill="#59636e" font-size="11">XDL code, without the plugin code that it calls, '
                   'is on the stack of %.1f%% of the CPU samples of an XDL build of "%s" (median of %d captures).</text>'
                   % (height - 26, shares["median"]["xdlPercent"], TITLE[shares["scenario"]],
                      len(shares["captures"])))
    described = result["run"]
    out.append('<text x="16" y="%d" fill="#59636e" font-size="11">Each scenario has its own scale. Gradle %s, XDL %s, '
               '%s.</text>' % (height - 10, described.get("gradleVersion") or "unknown",
                               ((described.get("xdl") or {}).get("commit") or "unknown")[:12],
                               (described.get("started") or "")[:10]))
    out.append("</svg>")
    return "\n".join(out) + "\n"


def report(args):
    work = os.path.abspath(args.work_dir)
    out_dir = os.path.abspath(args.out) if args.out else work
    result = build_report(work)
    os.makedirs(out_dir, exist_ok=True)
    write_json(os.path.join(out_dir, "report.json"), result)
    for name, text in (("report.md", markdown(result) + "\n![The chart of the comparison](report.svg)\n"),
                       ("report.svg", svg(result))):
        with open(os.path.join(out_dir, name), "w") as out:
            out.write(text)
    print(markdown(result))
    print("Wrote report.json, report.md and report.svg in %s" % out_dir)


# endregion


def main():
    """Runs the script, whose command line is the docstring of the module and the help of each
    command. It exits with 1 when a command fails, or a series, a run of `xdl-gradle-sync` or a CPU
    capture failed. argparse exits with 2 for a usage error.
    """
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest="command", required=True)

    command = commands.add_parser("dist", help="build and install the Gradle distribution")
    command.add_argument("--gradle", required=True, help="the checkout of gradle/gradle")
    command.add_argument("--xdl", default=XDL_CHECKOUT, help="the checkout of XDL (default: this one)")
    command.add_argument("--install", required=True, help="the directory of the installation, new or empty")

    command = commands.add_parser("run", help="measure, then write the report")
    command.add_argument("--distribution", required=True, help="the Gradle installation that dist wrote")
    command.add_argument("--testbed", required=True, help="the checkout of gradle/bt-performance-templates")
    command.add_argument("--work-dir", required=True, help="where the results, the logs and the caches go")
    command.add_argument("--java-home", help="the JDK of the builds (default: JAVA_HOME)")
    command.add_argument("--scenarios", help="the scenarios to measure, with commas (default: all but the 3 GiB heap)")
    command.add_argument("--also", help="scenarios to measure beside the default ones, such as cachedScripts3g")
    command.add_argument("--dsls", help="the DSLs to measure, of kts, groovy and xdl, with commas (default: all)")
    command.add_argument("--gradle-properties", help="a file whose lines the run adds to gradle.properties of each Gradle user home, such as the settings of a proxy")
    command.add_argument("--first-use-runs", type=int, default=3, help="the builds of a first use per DSL, and the first-use runs of a build-file sync (default: 3)")
    command.add_argument("--cpu-captures", type=int, default=0,
                         help="the async-profiler captures of an XDL build-logic change, for the CPU shares (default: 0)")
    command.add_argument("--out", help="where the report goes (default: the work directory)")

    command = commands.add_parser("report", help="write the report of a work directory again")
    command.add_argument("--work-dir", required=True)
    command.add_argument("--out", help="where the report goes (default: the work directory)")

    args = parser.parse_args()
    {"dist": dist, "run": run, "report": report}[args.command](args)


if __name__ == "__main__":
    main()
