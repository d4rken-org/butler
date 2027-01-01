#!/usr/bin/env python3
"""Checks that every hat covers the mascot's left antenna wherever the bowler would.

The antenna is the part of the head outside the dome's circle, left of the centre line. It is
measured in each clip's own geometry (head group, bowler group and layer transforms) at every
keyframe while the hat sits on the head, and in the static drawable. The hat is placed the way
MascotHat.swap places it, so this follows the runtime and not only the generator.

It also checks that the hat stays inside the clip's 512 frame, which Lottie clips to, at every
bowler keyframe outside BOUNDS_EXEMPT.

usage: antenna.py [hat ...]    prints bare antenna pixels (rendered at 1024 px) and frame overshoot per hat
"""
import json
import math
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET
from pathlib import Path

from PIL import Image, ImageChops

import generate as g

RAW = g.RES / 'raw'
SIZE = 1024
BOWLER_GROUP = 'Group 16'
HEAD_COLOR = (0x48, 0xff, 0x80)
# The dome circle is fitted to the vertex box, which sits a little inside the outline
DOME_MARGIN = 4
# Antialiased edge pixels, at 1024 px, that may stay bare
TOLERANCE = 5
# Canvas units a hat may reach past the frame, under a pixel on a 320dp mascot
BOUNDS_TOLERANCE = 0.5

# Frames where the owner accepts the tips of a tall hat leaving the 512 frame: the greeting lift and
# the wink bob
BOUNDS_EXEMPT = {'greeting': (149, 230), 'wink': (45, 62)}

# clip -> last frame before the hat leaves the head (None: the whole clip)
CLIPS = {
    'drink': None,
    'drink_standalone': None,
    'moustache_stroke': None,
    'sleep_sleeping': None,
    'sleep_snoring': None,
    'sleep_waking': None,
    'wink': None,
    'greeting': 148,
    'hatoff': 140,
}

STATIC_CX, STATIC_CY, STATIC_W = 173.295, 94.29, 103.61


def matrix(tr, frame):
    def at(prop):
        v = tr[prop]
        if not v['a']:
            k = v['k']
            return k if isinstance(k, list) else [k]
        keys = v['k']
        for i, key in enumerate(keys):
            if i + 1 == len(keys) or frame < keys[i + 1]['t']:
                start = key['s']
                if frame <= key['t'] or i + 1 == len(keys):
                    return start
                end = keys[i + 1]['s']
                t = (frame - key['t']) / (keys[i + 1]['t'] - key['t'])
                return [a + (b - a) * t for a, b in zip(start, end)]
        return keys[-1]['s']

    p, a, s, r = at('p'), at('a'), at('s'), at('r')[0]
    return g.mul(g.translate(p[0], p[1]), g.mul(g.rotate(r), g.mul(g.scale(s[0] / 100, s[1] / 100), g.translate(-a[0], -a[1]))))


def svg_matrix(m):
    return 'matrix({},{},{},{},{},{})'.format(*m)


def lottie_path(sh):
    k = sh['ks']['k']
    v, i, o = k['v'], k['i'], k['o']
    d = f'M{v[0][0]},{v[0][1]}'
    for n in range(len(v) if k['c'] else len(v) - 1):
        m = (n + 1) % len(v)
        d += f'C{v[n][0] + o[n][0]},{v[n][1] + o[n][1]} {v[m][0] + i[m][0]},{v[m][1] + i[m][1]} {v[m][0]},{v[m][1]}'
    return d + ('Z' if k['c'] else '')


def hat_svg(name):
    if name == 'bowler':
        # The bowler itself, as the reference every hat is measured against
        root = ET.parse(g.RES / 'drawable' / 'mascot_normal.xml').getroot()
        p = next(p for p in root.iter('path') if p.get(g.A + 'name') == 'bowler')
        return f'<path d="{p.get(g.A + "pathData")}" fill="white"/>'
    root = ET.parse(g.RES / 'drawable' / f'mascot_bowler_hat_{name}.xml').getroot()
    out = ''
    for p in root.iter('path'):
        d = p.get(g.A + 'pathData')
        if p.get(g.A + 'fillColor'):
            rule = 'evenodd' if p.get(g.A + 'fillType') == 'evenOdd' else 'nonzero'
            out += f'<path d="{d}" fill="white" fill-rule="{rule}"/>'
        if p.get(g.A + 'strokeColor'):
            out += f'<path d="{d}" fill="none" stroke="white" stroke-width="{p.get(g.A + "strokeWidth")}"/>'
    return out


def exempt(clip, frame):
    first, last = BOUNDS_EXEMPT.get(clip, (math.inf, -math.inf))
    return first <= frame <= last


def hat_points(name, steps=16):
    """Points along the generated hat's outline (or the bowler's), sampled from its cubics."""
    if name == 'bowler':
        root = ET.parse(g.RES / 'drawable' / 'mascot_normal.xml').getroot()
        paths = [p for p in root.iter('path') if p.get(g.A + 'name') == 'bowler']
    else:
        paths = list(ET.parse(g.RES / 'drawable' / f'mascot_bowler_hat_{name}.xml').getroot().iter('path'))
    points = []
    for p in paths:
        for start, segs, _ in g.parse(p.get(g.A + 'pathData')):
            cur = start
            for c1, c2, end in segs:
                for n in range(steps + 1):
                    t = n / steps
                    u = 1 - t
                    points.append(tuple(u ** 3 * a + 3 * u * u * t * b + 3 * u * t * t * c + t ** 3 * d
                                        for a, b, c, d in zip(cur, c1, c2, end)))
                cur = end
    return points


def overshoot(m, points):
    """How far the transformed points reach past the 512 frame, in canvas units (0 inside)."""
    moved = [g.apply(m, p) for p in points]
    return max(0.0, -min(x for x, _ in moved), -min(y for _, y in moved),
               max(x for x, _ in moved) - 512, max(y for _, y in moved) - 512)


def render(body, path):
    svg = (f'<svg xmlns="http://www.w3.org/2000/svg" width="{SIZE}" height="{SIZE}" viewBox="0 0 512 512">'
           f'<rect width="512" height="512" fill="black"/>{body}</svg>')
    path.with_suffix('.svg').write_text(svg)
    subprocess.run(['convert', str(path.with_suffix('.svg')), '-colorspace', 'gray', str(path)], check=True)
    return Image.open(path).convert('L')


def uncovered(antenna, hat):
    a = antenna.point(lambda v: 255 if v > 127 else 0)
    bare = hat.point(lambda v: 255 if v < 128 else 0)
    return ImageChops.multiply(a, bare).histogram()[255]


def antenna_svg(head_d, head_m, cx, cy, r, circle_m):
    # Head in white, dome and everything right of the antenna blacked out: what is left is the left antenna
    return (f'<g transform="{svg_matrix(head_m)}"><path d="{head_d}" fill="white" fill-rule="evenodd"/></g>'
            f'<g transform="{svg_matrix(circle_m)}"><circle cx="{cx}" cy="{cy}" r="{r + DOME_MARGIN}" fill="black"/>'
            f'<rect x="{cx - 40}" y="-512" width="1024" height="1536" fill="black"/></g>')


def static_poses(name, tmp):
    root = ET.parse(g.RES / 'drawable' / 'mascot_normal.xml').getroot()
    head = next(p for p in root.iter('path') if p.get(g.A + 'fillColor') == '@color/mascot_green')
    subs = g.parse(head.get(g.A + 'pathData'))
    pts = [q for s, segs, c in subs for q in [s] + [seg[2] for seg in segs]]
    x0, x1, y1 = min(p[0] for p in pts), max(p[0] for p in pts), max(p[1] for p in pts)
    antenna = render(antenna_svg(head.get(g.A + 'pathData'), g.IDENTITY, (x0 + x1) / 2, y1, (x1 - x0) / 2, g.IDENTITY),
                     tmp / f'static-antenna.png')
    hat = render(hat_svg(name), tmp / f'static-{name}.png')
    return {'static': uncovered(antenna, hat)}, {'static': overshoot(g.IDENTITY, hat_points(name))}


def clip_poses(name, clip, last, tmp):
    data = json.loads((RAW / f'mascot_lottie_{clip}.json').read_text())
    layer = next(L for L in data['layers'] if any(s.get('nm') == BOWLER_GROUP for s in L.get('shapes', [])))
    shapes = layer['shapes']
    bowler = next(s for s in shapes if s.get('nm') == BOWLER_GROUP)
    head = next(s for s in shapes if s.get('ty') == 'gr' and any(
        i['ty'] == 'fl' and not i['c']['a'] and tuple(round(c * 255) for c in i['c']['k'][:3]) == HEAD_COLOR
        for i in s['it']))
    tr = lambda group: next(i for i in group['it'] if i['ty'] == 'tr')
    sh = lambda group: next(i for i in group['it'] if i['ty'] == 'sh')

    hv = sh(head)['ks']['k']['v']
    hx0, hx1, hy1 = min(v[0] for v in hv), max(v[0] for v in hv), max(v[1] for v in hv)
    bv = sh(bowler)['ks']['k']['v']
    bx0, bx1 = min(v[0] for v in bv), max(v[0] for v in bv)
    by0, by1 = min(v[1] for v in bv), max(v[1] for v in bv)
    k = (bx1 - bx0) / STATIC_W
    fit = g.mul(g.translate((bx0 + bx1) / 2, (by0 + by1) / 2), g.mul(g.scale(k, k), g.translate(-STATIC_CX, -STATIC_CY)))

    frames = {data['ip']}
    for group in (head, bowler):
        for prop in ('p', 'r', 's'):
            if tr(group)[prop]['a']:
                frames |= {key['t'] for key in tr(group)[prop]['k']}
    frames = sorted(f for f in frames if data['ip'] <= f <= data['op'])

    # The hat must stay inside the frame at every bowler keyframe, on or off the head
    points = hat_points(name)
    bounds = {f'{clip}@{frame:.0f}': overshoot(g.mul(matrix(layer['ks'], frame), g.mul(matrix(tr(bowler), frame), fit)), points)
              for frame in frames if not exempt(clip, frame)}
    frames = [f for f in frames if last is None or f <= last]

    results = {}
    hat_body = hat_svg(name)
    for frame in frames:
        lm = matrix(layer['ks'], frame)
        head_m = g.mul(lm, matrix(tr(head), frame))
        antenna = render(antenna_svg(lottie_path(sh(head)), head_m, (hx0 + hx1) / 2, hy1, (hx1 - hx0) / 2, head_m),
                         tmp / f'{clip}-{frame:.0f}-antenna.png')
        hat_m = g.mul(lm, g.mul(matrix(tr(bowler), frame), fit))
        hat = render(f'<g transform="{svg_matrix(hat_m)}">{hat_body}</g>', tmp / f'{clip}-{frame:.0f}-{name}.png')
        results[f'{clip}@{frame:.0f}'] = uncovered(antenna, hat)
    return results, bounds


def check(names):
    """Per hat: (most bare antenna pixels in any pose, farthest reach past the frame in any pose)."""
    tmp = Path(tempfile.mkdtemp(prefix='mascot-antenna-'))
    worst = {}
    for name in names:
        results, bounds = static_poses(name, tmp)
        for clip, last in CLIPS.items():
            covered, inside = clip_poses(name, clip, last, tmp)
            results.update(covered)
            bounds.update(inside)
        worst[name] = max(results.values()), max(bounds.values())
        bare = ' '.join(f'{p}={n}' for p, n in results.items() if n)
        out = ' '.join(f'{p}={n:.1f}' for p, n in bounds.items() if n)
        print(f'{name:12} bare antenna px: max {worst[name][0]} {bare} | past the frame: max {worst[name][1]:.1f} {out}')
    return worst


if __name__ == '__main__':
    check(sys.argv[1:] or sorted(g.PLACEMENT))
