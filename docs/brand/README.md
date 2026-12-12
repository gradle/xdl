# XDL icon

The XDL icon is two stacked planes crossed by an X. The planes suggest composition: data in
layers that combine into one. The X is the "X" of XDL. One script draws every
version of the icon, so the IDE icons, the logo and any new size or theme all follow the same
rules.

## Files

| File | Use |
|---|---|
| `xdl-logo.svg` | The logo for web pages and docs. It switches between its light and dark tones through `prefers-color-scheme`. |
| `xdl-logo-light.svg` | The logo on a white background. |
| `xdl-logo-dark.svg` | The logo on a dark background, mixed for GitHub's dark theme (`#0D1117`). |
| `icons.py` | The generator for all the files above and for the IntelliJ plugin's file icons. |

The generator also writes the plugin's file icons in
[`editors/intellij/plugin/src/main/resources/icons/xdl/files`](../../editors/intellij/plugin/src/main/resources/icons/xdl/files),
each with a `_dark` variant that the IDE selects in dark themes:

| Icon | Shown for |
|---|---|
| `xdl` | `.xdl` configuration files. This is the logo at 16px. |
| `xdls` | `.xdls` schema files. The planes have edges only, and gradient verticals join their side corners. |
| `gradleXdl` | Gradle scripts written in XDL (`*.gradle.xdl`). The Gradle elephant, with a small `xdl` icon in its bottom right corner. |

All files are vectors, so they scale to any size. The IDE icons use the `16 x 16` icon grid,
which leaves a 1-unit border around the drawing. The logo files are cropped to the drawing,
a view box of 14 x 14 units, so that they line up with text. They are 96px square by default. A
page can set any other size with `width` and `height`, which must stay equal. Inline in a heading,
make the logo about as high as the capital letters of the heading.

On GitHub, show the logo with a `<picture>` element. An image's `prefers-color-scheme` follows
the operating system, not the GitHub theme, so `xdl-logo.svg` alone can show the wrong tones:

```html
<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/brand/xdl-logo-dark.svg">
  <img src="docs/brand/xdl-logo-light.svg" alt="XDL" width="24" height="24">
</picture>
```

## Design

### Shape

- **Size:** the icon fills the 14 x 14 area in the middle of the 16-unit grid. A 1-unit transparent
  border is left around it, as [JetBrains' icon guidelines](https://plugins.jetbrains.com/docs/intellij/icons-style.html)
  require for a 16px icon. The round caps of the X touch the left and right borders. The edges of
  the planes touch the top and bottom borders.
- **Planes:** each plane is a diamond 12.5 units wide and 7.57 units high, centered horizontally in
  the grid. The lower corner of the upper plane is 2.43 units below the upper corner of the lower
  plane (`OVERLAP`). The two planes are centered vertically. The script calculates these numbers
  from the area and the stroke widths. The height and the overlap keep the proportions 5.6 : 1.8.
- **Depth:** the upper plane hides the part of the lower plane that is behind it. This is the only
  depth cue. The two planes have the same tones.
- **The X:** the lower edges of the upper plane and the upper edges of the lower plane. The part of
  the X that is below the upper plane is hidden too.
- **No clipping:** the hiding is done by drawing order and geometry only. The upper plane's opaque
  fill covers what is drawn before it, and the schema icon draws only the visible part of the lower
  outline. IntelliJ's SVG renderer (JSVG) ignores `clip-rule`, so a clip with a hole cuts nothing
  in the IDE, though browsers render it.
- **Schema icon:** the planes have edges only. Gradient verticals join the side corners of the
  planes. The verticals are cut to the outline of the two planes, so their ends follow its rounded
  corners.

### Tones

The icon has few tones, and each tone has one role:

| Element | Tone |
|---|---|
| The X, and the schema icon's verticals | The Gradle Gradient, at full strength |
| The edges of both planes | One flat color |
| The fill of both planes | One flat, lighter color |

- The gradient is the Gradle Gradient of the [brand guidelines](https://develocity.ai/brand),
  from `#209BC4` at the top left to `#4DC9C0` at the bottom right. Only the primary elements use
  it, so the X stands out.
- The flat tones are not transparent. Each one is the middle color of the gradient (`#37B2C2`)
  mixed with the background, at a fixed share. Because the tones are opaque, no area gets darker
  where shapes overlap.
- In the badge, the edges are stronger, because the badge is small.

| Share of `#37B2C2` | Light | Dark |
|---|---|---|
| Edges | 50% | 50% |
| Edges in the Gradle script badge | 70% | 70% |
| Fill | 12% | 16% |

The dark fill has a larger share, so that the planes look as light on a dark background as they
do on a light one.

The backgrounds give these colors:

| Background | Edges | Badge edges | Fill |
|---|---|---|---|
| IDE light (`#F7F8FA`) | `#97D5DE` | `#71C7D3` | `#E0F0F3` |
| IDE dark (`#1E1F22`) | `#2A6872` | `#308692` | `#22373C` |
| Web light (`#FFFFFF`) | `#9BD8E0` | `#73C9D4` | `#E7F6F8` |
| Web dark (`#0D1117`) | `#22626C` | `#2A828F` | `#142B32` |

The elephant uses the platform's icon grays: `#6C707E` on light and `#CED0D6` on dark.

### Strokes

| Element | Width |
|---|---|
| Plane edges | 1.3 |
| Plane edges, schema icon | 1.1 |
| The X | 1.5 |
| The schema icon's verticals | 1.5 |

The strokes have round joins and caps.

### The Gradle script badge

- **Size:** the badge is the `xdl` icon scaled to 58%. Its edge width is 0.98 and its X width is
  1.12. These are a little wider than the scaled widths, so that the badge stays readable.
- **Position:** the badge is in the bottom right corner. Its strokes come to 0.04 units from the
  right and bottom edges of the grid. The badge is a modifier, so it can go into the 1-unit border.
- **The cut-out:** the elephant has a cut-out for the badge. The cut-out is the outline of the
  badge's two planes (their convex hull), made larger by half the X width and a gap of 1 unit. It
  is a mask, not a clip, because JSVG ignores `clip-rule`. The cut ends the elephant's rear foot
  with a straight side and its trunk with one straight cut. The rest of the elephant does not
  change.

## Change or reproduce the icons

The constants at the top of `icons.py` are the design: the area, the stroke widths, the badge
size, the shares and the backgrounds.

1. Change the constants in `icons.py`.
2. Run the generator from any directory. It needs Python 3 and nothing else:

   ```bash
   python3 docs/brand/icons.py
   ```

3. Commit the script and the files it writes together.

The generator writes the files in this directory and the plugin's file icons. It gives the same
output for the same script, so `git diff` shows only real changes.

To show the icon on a new background, add the background to `IDE_BG` or `WEB_BG`, or call
`icon(kind, theme, background, size)` from the script. Use a dark theme's share for a dark
background.

## License

The Gradle elephant comes from the IntelliJ Kotlin plugin's `kotlinGradleScript.svg`, with its cut
out for the badge. It is Copyright 2000-2024 JetBrains s.r.o. and contributors, and is used under
the Apache 2.0 license. The notice is kept in the generated `gradleXdl` files.
