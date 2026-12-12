package xdl.playground.app

// The sample pair that the panes open with when the page sets no preset. Besides traits, roots and extensions, it shows
// the defaults and the presets of a configuration, through the traits `Defaults` and `Presets`. The defaults rule of
// the configuration composes into the `hotReload` block that the preset `fast` activates. The value of the preset takes
// precedence over the value of the rule. The pair also shows an extension whose target is an extension,
// `Snapshots for Dependencies`, active in the block of `Dependencies` (`docs/specs/extension-targets.md` §2.1).
//
// The samples are in `commonMain`, so that the tests of this module validate them through the facade that the page
// calls.

val SCHEMA_SAMPLE: String = """trait JavaComponent {
  javaVersion: Int
}

trait HotReloadable

trait Defaults {
  defaults: [default]?
}

trait Presets {
  presets: [String: default]?
}

root JavaLibrary with JavaComponent {
  javaLib {}
}

root JavaApplication with JavaComponent {
  javaApp {
    mainClassName: String
  }
}

root WebApp with JavaComponent & HotReloadable & Defaults & Presets {
  webApp {
    port: Port = 8080
  }
}

/// Declare dependencies for this java component.
extension Dependencies for JavaComponent {
  dependencies {
    api: [DependencyNotation]?
    implementation: [DependencyNotation]?
  }
}

/// Targeting an EXTENSION: an extension's block is an extensible body like any other, so
/// `snapshots { … }` splices into [Dependencies]' `dependencies { … }` wherever it is active.
extension Snapshots for Dependencies {
  snapshots {
    repo: String
  }
}

/// Configure hot-reload behavior for a hot-reloadable java component.
extension HotReloadExtension for JavaComponent & HotReloadable {
  hotReload {
    /// How long to wait after a change before the component is hot-reloaded?
    reloadDelayMs: Int = 0
    /// What happens to in-memory state when the component reloads.
    state: HotReloadState = :preserve
  }
}

/// Simplified dependency notation.
type DependencyNotation = String | Symbol

/// In-memory state policy across a hot reload.
type HotReloadState = Symbol where it in [:preserve, :clear, :migrate]

/// Valid TCP port range — an `Int` in `1..65535`, **inclusive**. Example:
/// ```
/// port 8080
/// ```
type Port = Int where it in 1..65535
"""

val CONFIG_SAMPLE: String = """webApp {
  javaVersion 17
  dependencies {
    implementation [:libs.guava]
    // Snapshots targets the Dependencies EXTENSION, so it activates inside this block
    snapshots {
      repo "https://repo.example.org/snapshots"
    }
  }
  defaults [
    hotReload { reloadDelayMs 200 },
  ]
  presets [
    /// Development-tuned hot reload: near-instant refresh.
    fast: hotReload { reloadDelayMs 50 },
  ]
  // the preset's bundle projects — try completing inside, or swap in hotReload {}
  fast {}
}
"""
