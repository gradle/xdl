#!/usr/bin/env python3
"""The generator of the XDL icons: the IntelliJ plugin's file icons, and the logo for docs and the web.

It can be run from any directory. It writes the logo next to itself, and the file icons into the
plugin's resources:

    python3 docs/brand/icons.py

It uses only the standard library. The output depends only on this script, so a regenerated file
differs from the committed one only when this script changed. `README.md` in this directory
describes the design.
"""
import os

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(os.path.dirname(HERE))
PLUGIN_ICONS = os.path.join(ROOT, 'editors/intellij/plugin/src/main/resources/icons/xdl/files')

# The Gradle Gradient of the brand guidelines (https://develocity.ai/brand), from top left to bottom right.
GRADIENT = ('#209BC4', '#4DC9C0')
# Every flat tone is this color, the midpoint of `GRADIENT`, mixed with the background of the icon.
TEAL = (0x37, 0xB2, 0xC2)

# The tones. The X is the gradient at full strength. The other tones are flat, each a share of `TEAL`
# over the background. They are the edges of the planes, and one fill for both planes.
EDGE = .5
EDGE_BADGE = .7  # stronger edges, so that the small badge of the Gradle script is visible at 16px
FILL = {'light': .12, 'dark': .16}  # on a dark background, a lighter fill is closer to `TEAL`, so its share is larger

# The backgrounds that the tones are mixed with. The IDE backgrounds are the tool window colors of
# the New UI. The web backgrounds are white and the dark theme of GitHub.
IDE_BG = {'light': (0xF7, 0xF8, 0xFA), 'dark': (0x1E, 0x1F, 0x22)}
WEB_BG = {'light': (0xFF, 0xFF, 0xFF), 'dark': (0x0D, 0x11, 0x17)}
ELEPHANT_COLOR = {'light': '#6C707E', 'dark': '#CED0D6'}  # the platform's icon greys

# The geometry, in the 16 x 16 icon grid. The drawing fills `AREA` x `AREA` in the middle of the grid,
# with the 1px transparent border of the JetBrains icon guidelines around it. Each plane is a diamond
# `W` wide and `H` high, centered on x = 8. The lower corner of the upper plane is `OVERLAP` below the
# upper corner of the lower plane, and the two planes are centered vertically. The round caps of the
# X at the side corners reach the side borders. The edges of the planes reach the top and bottom
# borders. `H` and `OVERLAP` keep the proportions 5.6 : 1.8.
AREA = 14
EDGE_WIDTH, X_WIDTH = 1.3, 1.5
W = AREA - X_WIDTH
H, OVERLAP = (5.6 * (AREA - EDGE_WIDTH) / (2 * 5.6 - 1.8) * k for k in (1, 1.8 / 5.6))
EDGE_WIDTH_BADGE, X_WIDTH_BADGE = .98, 1.12
VERTICAL_WIDTH = 1.5  # in `xdls`, the verticals between the side corners of the planes
SCHEMA_EDGE_WIDTH = 1.1
# In `gradleXdl`, the `xdl` icon is scaled to `BADGE_SCALE` in the bottom right corner. Its strokes are
# `BADGE_INSET` inside the right and bottom edges of the grid. The badge is a modifier, so it goes into
# the 1px border. A gap of `BADGE_GAP` is cut out of the elephant around the badge. With this width,
# the cut ends the rear foot of the elephant with a straight side, and its trunk with one straight
# cut, with no slivers.
BADGE_SCALE, BADGE_INSET, BADGE_GAP = .58, .04, 1
BADGE_CENTER = (16 - BADGE_INSET - X_WIDTH_BADGE / 2 - W / 2 * BADGE_SCALE,
                16 - BADGE_INSET - EDGE_WIDTH_BADGE / 2 - (2 * H - OVERLAP) / 2 * BADGE_SCALE)

# The Gradle elephant of `kotlinGradleScript.svg` in the IntelliJ Kotlin plugin, with its cut-out
# for the badge. Copyright 2000-2024 JetBrains s.r.o. and contributors, Apache 2.0 license.
ELEPHANT_NOTICE = ("The elephant is the Gradle elephant of the IntelliJ Kotlin plugin's kotlinGradleScript.svg, "
                   "Copyright 2000-2024 JetBrains s.r.o. and contributors, used under the Apache 2.0 license.")
ELEPHANT = (
    'M15.3414 2.32081C15.1092 1.84187 14.6262 1.32836 13.9725 1.10846C13.2757 0.87402 12.4598 0.9'
    '98327 11.6716 1.68712C11.4637 1.86882 11.4424 2.18469 11.6241 2.39262C11.8058 2.60056 12.121'
    '7 2.62183 12.3296 2.44012C12.8789 1.96014 13.3287 1.94694 13.6537 2.05626C14.0166 2.17834 14'
    '.309 2.48313 14.4417 2.75726L14.447 2.76976C14.4527 2.78335 14.4621 2.8067 14.4736 2.83911C1'
    '4.4841 2.86846 14.4963 2.90511 14.5092 2.94857C14.5557 3.19132 14.501 3.53184 14.2837 3.8642'
    '6C14.0245 4.26068 13.5754 4.56986 12.9631 4.56986C12.5694 4.56986 12.1339 4.405 11.5646 4.11'
    '946C11.4149 4.0444 11.2552 3.96049 11.0871 3.87212C10.6516 3.64329 10.1591 3.38451 9.63586 3'
    '.17177C8.12036 2.55559 6.23123 2.26654 3.70259 3.51324C3.04147 3.83919 2.76989 4.59964 2.983'
    '64 5.26297L2.98427 5.2649C2.01842 5.9524 1.32137 6.81828 0.892733 7.85733C0.420154 9.0029 0.'
    '286208 10.3284 0.439053 11.8084C0.470493 12.1129 0.727153 12.3466 1.03552 12.3466H2.22824C2.'
    '58589 12.3466 2.84203 12.089 2.91808 11.8099C3.03345 11.3866 3.42039 11.0837 3.87007 11.0837'
    'C4.3196 11.0837 4.70646 11.3864 4.82195 11.8096C4.89808 12.0885 5.15419 12.346 5.51172 12.34'
    '6H6.58831C6.94583 12.346 7.20194 12.0885 7.27807 11.8096C7.37328 11.4607 7.65289 11.1938 8 1'
    '1.1107V10.0969C7.26532 10.1819 6.6445 10.6691 6.37966 11.346H5.72037C5.4283 10.5995 4.70328 '
    '10.0837 3.87007 10.0837C3.0366 10.0837 2.3114 10.5998 2.01951 11.3466H1.40261C1.31833 10.138'
    '7 1.45899 9.10691 1.81716 8.23868C2.13015 7.47996 2.61709 6.82667 3.29932 6.2796L3.68085 7.5'
    '3383L3.68344 7.54146C3.86226 8.06775 4.30675 8.34504 4.73802 8.44037C5.16003 8.53365 5.63407'
    ' 8.47248 6.01126 8.26203C6.70052 7.88902 7.33875 7.44585 7.92628 6.91662C8.13145 6.73181 8.1'
    '4796 6.41566 7.96314 6.21048C7.77832 6.0053 7.46217 5.9888 7.257 6.17361C6.73098 6.64743 6.1'
    '5742 7.04609 5.53236 7.38409L5.5254 7.38799C5.37364 7.47321 5.15073 7.50746 4.95385 7.46394C'
    '4.7682 7.4229 4.67094 7.33239 4.63233 7.2256L4.05405 5.32433L3.93545 4.95627C3.86133 4.72625'
    ' 3.96408 4.49925 4.14479 4.41016C6.38031 3.30797 7.96767 3.57301 9.25922 4.09813C9.73457 4.2'
    '914 10.1568 4.51334 10.5764 4.73396C10.7555 4.8281 10.9342 4.92201 11.1163 5.01334C11.693 5.'
    '3026 12.3136 5.56986 12.9631 5.56986C13.5118 5.56986 13.9864 5.41167 14.3723 5.16035C14.0751'
    ' 5.91818 13.4649 6.80367 12.2645 7.70158C12.142 7.79335 12.0278 7.89321 11.9216 8H13.4829C14'
    '.9416 6.71327 15.4747 5.41124 15.6003 4.35421C15.6702 3.76563 15.6117 3.27088 15.5339 2.9195'
    '6C15.5182 2.84864 15.5017 2.78344 15.4853 2.72433C15.4552 2.58488 15.4079 2.44938 15.3414 2.'
    '32081ZM9.14402 6.04034C9.1068 6.14729 9.16406 6.25882 9.25933 6.32003L10.1478 6.89091C10.243'
    '1 6.95212 10.3683 6.95785 10.4501 6.87955C10.6688 6.67024 10.7543 6.34903 10.6556 6.05159C10'
    '.5372 5.69461 10.1856 5.46872 9.8117 5.50936C9.50016 5.54321 9.24352 5.75444 9.14402 6.04034'
    'Z')


def num(v):
    return ('%.2f' % v).rstrip('0').rstrip('.')


def mix(bg, share):
    """`TEAL` at `share` over `bg`, as one opaque color."""
    return '#%02X%02X%02X' % tuple(round(b + (t - b) * share) for t, b in zip(TEAL, bg))


def diamond(cx, cy, place):
    pts = [place(x, y) for x, y in ((cx, cy - H / 2), (cx + W / 2, cy), (cx, cy + H / 2), (cx - W / 2, cy))]
    return 'M%s %sL%s %s %s %s %s %sZ' % tuple(num(c) for p in pts for c in p)


def path(points, place, closed=False):
    pts = [place(*p) for p in points]
    return 'M' + 'L'.join('%s %s' % (num(x), num(y)) for x, y in pts) + ('Z' if closed else '')


LEFT, RIGHT = 8 - W / 2, 8 + W / 2  # the side corners of the planes


def svg_open(size, cropped):
    """The `<svg>` start tag, `size` high. Its view box is the 16-unit icon grid, or the bounds of the `xdl` drawing
    when `cropped`."""
    if not cropped:
        return '<svg width="%d" height="%d" viewBox="0 0 16 16" fill="none" xmlns="http://www.w3.org/2000/svg">' % (size, size)
    ct = 8 - (H - OVERLAP) / 2
    x0, y0 = LEFT - X_WIDTH / 2, ct - H / 2 - EDGE_WIDTH / 2  # the X's round caps, the top corner's round join
    w, h = W + X_WIDTH, 2 * (8 - y0)
    return ('<svg width="%s" height="%d" viewBox="%s %s %s %s" fill="none" xmlns="http://www.w3.org/2000/svg">'
            % (num(size * w / h), size, num(x0), num(y0), num(w), num(h)))


def icon(kind, theme, bg, size=16, cropped=False):
    """One icon as SVG. `kind` is 'xdl', 'xdls' or 'gradleXdl'."""
    badge = kind == 'gradleXdl'
    if badge:
        place = lambda x, y: (BADGE_CENTER[0] + (x - 8) * BADGE_SCALE, BADGE_CENTER[1] + (y - 8) * BADGE_SCALE)
    else:
        place = lambda x, y: (x, y)
    ct = 8 - (H - OVERLAP) / 2  # the center of the upper plane
    cb = ct + H - OVERLAP       # the center of the lower plane
    top, bot = diamond(8, ct, place), diamond(8, cb, place)
    g0, g1 = place(LEFT, 8 - (2 * H - OVERLAP) / 2), place(RIGHT, 8 + (2 * H - OVERLAP) / 2)
    out = [svg_open(size, cropped),
           '<defs><linearGradient id="xdlBrand" x1="%s" y1="%s" x2="%s" y2="%s" gradientUnits="userSpaceOnUse">'
           '<stop stop-color="%s"/><stop offset="1" stop-color="%s"/></linearGradient>' % (num(g0[0]), num(g0[1]), num(g1[0]), num(g1[1]), *GRADIENT)]
    # Deliberate: the upper plane hides the lower plane only by geometry and drawing order, and not by a
    # clip. IntelliJ's SVG renderer (JSVG) ignores `clip-rule`, so there a clip with a hole cuts nothing.
    edge = mix(bg, EDGE_BADGE if badge else EDGE)
    if kind == 'xdls':
        # The verticals are cut to the outline of the two planes, so their ends are its rounded corners.
        hull = path([(8, ct - H / 2), (RIGHT, ct), (RIGHT, cb), (8, cb + H / 2), (LEFT, cb), (LEFT, ct)], place, closed=True)
        out.append('<mask id="xdlOutline" maskUnits="userSpaceOnUse" x="-1" y="-1" width="18" height="18">'
                   '<path d="%s" fill="#fff" stroke="#fff" stroke-width="%s" stroke-linejoin="round"/></mask>' % (hull, num(SCHEMA_EDGE_WIDTH)))
        out.append('</defs>')
        # This icon has no fills, so the outline of the lower plane is drawn only where the upper plane
        # does not hide it. It runs from where its upper edges meet the lower edges of the upper plane,
        # around its lower corner. The cut ends are on the edges of the upper plane, whose stroke has
        # the same width and covers them.
        cut = LEFT + (cb - ct) / (2 * H / W)
        below = path([(cut, cb - (cut - LEFT) * H / W), (LEFT, cb), (8, cb + H / 2), (RIGHT, cb), (16 - cut, cb - (cut - LEFT) * H / W)], place)
        out.append('<path d="%s" stroke="%s" stroke-width="%s" stroke-linejoin="round"/>' % (below, edge, num(SCHEMA_EDGE_WIDTH)))
        out.append('<path d="%s" stroke="%s" stroke-width="%s" stroke-linejoin="round"/>' % (top, edge, num(SCHEMA_EDGE_WIDTH)))
        inner = LEFT + VERTICAL_WIDTH / 2
        out.append('<path d="M0 0H%sV16H0ZM%s 0H16V16H%sZ" fill="url(#xdlBrand)" mask="url(#xdlOutline)"/>' % (num(inner), num(16 - inner), num(16 - inner)))
    else:
        ew, xw = (EDGE_WIDTH_BADGE, X_WIDTH_BADGE) if badge else (EDGE_WIDTH, X_WIDTH)
        if badge:
            # The cut-out. The mask of the elephant is the outline of the badge, grown by half the
            # widest stroke and by the gap. The widest stroke is that of the round caps of the X at the
            # side corners. The outline is the convex hull of the two planes, so no piece of the
            # elephant is left in the notch between their side corners.
            #
            # Deliberate: a mask and not a clip, since a hole in a mask needs no `clip-rule`, which
            # JSVG ignores.
            hull = path([(8, ct - H / 2), (RIGHT, ct), (RIGHT, cb), (8, cb + H / 2), (LEFT, cb), (LEFT, ct)], place, closed=True)
            out.append('<mask id="xdlBadgeGap" maskUnits="userSpaceOnUse" x="0" y="0" width="16" height="16">'
                       '<rect width="16" height="16" fill="#fff"/>'
                       '<path d="%s" fill="#000" stroke="#000" stroke-width="%s" stroke-linejoin="round"/></mask>'
                       % (hull, num(max(ew, xw) + 2 * BADGE_GAP)))
        out.append('</defs>')
        if badge:
            out.append('<path fill-rule="evenodd" d="%s" fill="%s" mask="url(#xdlBadgeGap)"/>' % (ELEPHANT, ELEPHANT_COLOR[theme]))
        fill = mix(bg, FILL[theme])
        lower = path([(LEFT, cb), (8, cb - H / 2), (RIGHT, cb)], place)
        upper = path([(LEFT, ct), (8, ct + H / 2), (RIGHT, ct)], place)
        plane = '<path d="%s" fill="%s" stroke="%s" stroke-width="%s" stroke-linejoin="round"/>'
        xs = '<path d="%s" stroke="url(#xdlBrand)" stroke-width="%s" stroke-linecap="round" stroke-linejoin="round"/>'
        # The fills are opaque, so the drawing order hides what is behind. The order is the lower plane,
        # the part of the X on it (its upper edges), the upper plane, then the part of the X on the
        # upper plane (its lower edges).
        out.append(plane % (bot, fill, edge, num(ew)))
        out.append(xs % (lower, num(xw)))
        out.append(plane % (top, fill, edge, num(ew)))
        out.append(xs % (upper, num(xw)))
    out.append('</svg>')
    svg = ''.join(out)
    return ('<!-- %s -->\n' % ELEPHANT_NOTICE + svg) if badge else svg


def adaptive_logo(size):
    """The logo in the tones of both themes, of which `prefers-color-scheme` selects one."""
    def body(theme, ids):
        svg = icon('xdl', theme, WEB_BG[theme], size, cropped=True)
        svg = svg[svg.index('>') + 1:-len('</svg>')]
        for name in ('xdlBrand', 'xdlOutline', 'xdlBadgeGap'):  # the two drawings in one document need distinct ids
            svg = svg.replace('id="%s"' % name, 'id="%s%s"' % (name, ids)).replace('url(#%s)' % name, 'url(#%s%s)' % (name, ids))
        return svg
    return (svg_open(size, cropped=True) +
            '<style>.dark{display:none}@media (prefers-color-scheme: dark){.light{display:none}.dark{display:inline}}</style>'
            '<g class="light">%s</g><g class="dark">%s</g></svg>' % (body('light', 'Light'), body('dark', 'Dark')))


def write(path_, text):
    with open(path_, 'w', newline='\n') as out:
        out.write(text + '\n')


def main():
    for kind in ('xdl', 'xdls', 'gradleXdl'):
        for theme, suffix in (('light', ''), ('dark', '_dark')):
            write(os.path.join(PLUGIN_ICONS, kind + suffix + '.svg'), icon(kind, theme, IDE_BG[theme]))
    for theme in ('light', 'dark'):
        write(os.path.join(HERE, 'xdl-logo-%s.svg' % theme), icon('xdl', theme, WEB_BG[theme], 96, cropped=True))
    write(os.path.join(HERE, 'xdl-logo.svg'), adaptive_logo(96))


if __name__ == '__main__':
    main()
