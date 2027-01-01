#!/usr/bin/env python3
"""Moves the seasonal hats onto the bowler's place and writes them in both mascot formats.

The source hats in this folder are drawn for the right antenna on the mascot's 512 canvas. Each one is
flattened (group transforms baked into the coordinates), mirrored onto the left antenna, nudged by its
PLACEMENT entry and written twice from the same geometry:

  app-common/src/main/res/drawable/mascot_bowler_hat_<name>.xml  flat vector for the static drawables
  app-common/src/main/res/raw/mascot_bowler_hat_<name>.json      Lottie shape groups for the clips

Both stay in static canvas coordinates; MascotHat.swap fits the Lottie copy to each clip's bowler.

usage: generate.py            regenerate all hats
       generate.py --check    write nothing; list generated files that differ from what would be written
       generate.py --verify   regenerate, then render source, vector and Lottie output and compare them,
                              and check that every hat covers the left antenna and stays inside the clip
                              frame in every pose (antenna.py)
"""
import json
import math
import re
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET
from pathlib import Path

HERE = Path(__file__).resolve().parent
RES = HERE.parent.parent / 'app-common' / 'src' / 'main' / 'res'
A = '{http://schemas.android.com/apk/res/android}'
CANVAS = 512.0

# Centre of the static bowler's vertex box; the nudges pivot around it
PIVOT = (173.295, 94.29)

# Per hat, in canvas units after mirroring: shift, rotation in degrees (positive is clockwise), scale
PLACEMENT = {
    'xmas': dict(dx=12, dy=10, rotate=-8, scale=1),
    'halloween': dict(dx=8, dy=0, rotate=-6, scale=1),
    'oktoberfest': dict(dx=2, dy=3, rotate=-6, scale=1),
    'party': dict(dx=1, dy=4, rotate=-6, scale=1.15),
    'stpatricks': dict(dx=2, dy=5, rotate=-8, scale=1),
    'aprilfools': dict(dx=6, dy=4, rotate=-4, scale=1.12),
}

TOK = re.compile(r'[A-Za-z]|[-+]?(?:\d+\.?\d*|\.\d+)(?:[eE][-+]?\d+)?')
ARGC = dict(M=2, L=2, H=1, V=1, C=6, S=4, Q=4, T=2, Z=0, A=7)


def parse(d):
    """Subpaths as (start, [(c1, c2, end), ...], closed), every segment an absolute cubic."""
    toks = TOK.findall(d)
    i, cmd = 0, None
    cur = start = (0.0, 0.0)
    last_c2 = last_q = None
    subpaths, segs = [], None

    def take(n):
        nonlocal i
        i += n
        return [float(t) for t in toks[i - n:i]]

    while i < len(toks):
        if toks[i].isalpha():
            cmd = toks[i]
            i += 1
            if cmd in 'Zz':
                if segs is not None:
                    if cur != start:
                        segs.append((cur, start, start))
                    subpaths.append((start, segs, True))
                    segs = None
                cur = start
                last_c2 = last_q = None
                continue
        up, rel = cmd.upper(), cmd.islower()
        args = take(ARGC[up])
        ox, oy = cur if rel else (0.0, 0.0)
        if up == 'M':
            if segs:
                subpaths.append((start, segs, False))
            cur = start = (ox + args[0], oy + args[1])
            segs = []
            cmd = 'l' if rel else 'L'
            last_c2 = last_q = None
            continue
        if segs is None:
            segs, start = [], cur
        if up in 'LHV':
            if up == 'L':
                end = (ox + args[0], oy + args[1])
            elif up == 'H':
                end = ((ox if rel else 0) + args[0], cur[1])
            else:
                end = (cur[0], (oy if rel else 0) + args[0])
            segs.append((cur, end, end))
            last_c2 = last_q = None
        elif up in 'CS':
            if up == 'C':
                c1, c2, end = (ox + args[0], oy + args[1]), (ox + args[2], oy + args[3]), (ox + args[4], oy + args[5])
            else:
                c1 = (2 * cur[0] - last_c2[0], 2 * cur[1] - last_c2[1]) if last_c2 else cur
                c2, end = (ox + args[0], oy + args[1]), (ox + args[2], oy + args[3])
            segs.append((c1, c2, end))
            last_c2, last_q = c2, None
        elif up in 'QT':
            if up == 'Q':
                q, end = (ox + args[0], oy + args[1]), (ox + args[2], oy + args[3])
            else:
                q = (2 * cur[0] - last_q[0], 2 * cur[1] - last_q[1]) if last_q else cur
                end = (ox + args[0], oy + args[1])
            segs.append((lerp(cur, q, 2 / 3), lerp(end, q, 2 / 3), end))
            last_q, last_c2 = q, None
        elif up == 'A':
            end = (ox + args[5], oy + args[6])
            segs.extend(arc(cur, args[0], args[1], args[2], bool(args[3]), bool(args[4]), end))
            last_c2 = last_q = None
        cur = end
    if segs:
        subpaths.append((start, segs, False))
    return subpaths


def lerp(a, b, t):
    return a[0] + t * (b[0] - a[0]), a[1] + t * (b[1] - a[1])


def arc(p0, rx, ry, phi_deg, large, sweep, p1):
    """SVG endpoint arc as cubics, at most 90 degrees each (SVG 1.1 appendix F.6)."""
    if p0 == p1:
        return []
    if rx == 0 or ry == 0:
        return [(p0, p1, p1)]
    rx, ry = abs(rx), abs(ry)
    phi = math.radians(phi_deg)
    cp, sp = math.cos(phi), math.sin(phi)
    dx, dy = (p0[0] - p1[0]) / 2, (p0[1] - p1[1]) / 2
    x1, y1 = cp * dx + sp * dy, -sp * dx + cp * dy
    lam = (x1 / rx) ** 2 + (y1 / ry) ** 2
    if lam > 1:
        rx, ry = rx * math.sqrt(lam), ry * math.sqrt(lam)
    num = rx * rx * ry * ry - rx * rx * y1 * y1 - ry * ry * x1 * x1
    den = rx * rx * y1 * y1 + ry * ry * x1 * x1
    co = math.sqrt(max(0.0, num / den)) * (-1 if large == sweep else 1)
    cx1, cy1 = co * rx * y1 / ry, -co * ry * x1 / rx
    cx = cp * cx1 - sp * cy1 + (p0[0] + p1[0]) / 2
    cy = sp * cx1 + cp * cy1 + (p0[1] + p1[1]) / 2

    def angle(ux, uy, vx, vy):
        a = math.atan2(ux * vy - uy * vx, ux * vx + uy * vy)
        return a

    t1 = angle(1, 0, (x1 - cx1) / rx, (y1 - cy1) / ry)
    dt = angle((x1 - cx1) / rx, (y1 - cy1) / ry, (-x1 - cx1) / rx, (-y1 - cy1) / ry)
    if not sweep and dt > 0:
        dt -= 2 * math.pi
    elif sweep and dt < 0:
        dt += 2 * math.pi
    n = max(1, math.ceil(abs(dt) / (math.pi / 2) - 1e-9))
    step = dt / n
    k = 4 / 3 * math.tan(step / 4)

    def point(t):
        x, y = rx * math.cos(t), ry * math.sin(t)
        return cp * x - sp * y + cx, sp * x + cp * y + cy

    def deriv(t):
        x, y = -rx * math.sin(t), ry * math.cos(t)
        return cp * x - sp * y, sp * x + cp * y

    out = []
    for s in range(n):
        a, b = t1 + s * step, t1 + (s + 1) * step
        pa, pb = point(a), point(b)
        da, db = deriv(a), deriv(b)
        end = p1 if s == n - 1 else pb
        out.append(((pa[0] + k * da[0], pa[1] + k * da[1]), (pb[0] - k * db[0], pb[1] - k * db[1]), end))
    return out


# Affine matrices as (a, b, c, d, e, f): x' = a*x + c*y + e, y' = b*x + d*y + f
IDENTITY = (1, 0, 0, 1, 0, 0)


def mul(m, n):
    a, b, c, d, e, f = m
    a2, b2, c2, d2, e2, f2 = n
    return (a * a2 + c * b2, b * a2 + d * b2, a * c2 + c * d2, b * c2 + d * d2, a * e2 + c * f2 + e, b * e2 + d * f2 + f)


def translate(x, y):
    return 1, 0, 0, 1, x, y


def rotate(deg):
    r = math.radians(deg)
    return math.cos(r), math.sin(r), -math.sin(r), math.cos(r), 0, 0


def scale(sx, sy):
    return sx, 0, 0, sy, 0, 0


def apply(m, p):
    a, b, c, d, e, f = m
    return a * p[0] + c * p[1] + e, b * p[0] + d * p[1] + f


def group_matrix(g):
    """VectorDrawable group: translate, then rotate and scale around the pivot."""
    f = lambda k, default=0.0: float(g.get(A + k, default))
    px, py = f('pivotX'), f('pivotY')
    return mul(translate(f('translateX') + px, f('translateY') + py),
               mul(rotate(f('rotation')), mul(scale(f('scaleX', 1), f('scaleY', 1)), translate(-px, -py))))


def placement(name):
    p = PLACEMENT[name]
    mirror = (-1, 0, 0, 1, CANVAS, 0)
    nudge = mul(translate(PIVOT[0] + p['dx'], PIVOT[1] + p['dy']),
                mul(rotate(p['rotate']), mul(scale(p['scale'], p['scale']), translate(-PIVOT[0], -PIVOT[1]))))
    return mul(nudge, mirror)


def color(value):
    h = value.lstrip('#')
    if len(h) in (3, 4):
        h = ''.join(c * 2 for c in h)
    alpha = 1.0
    if len(h) == 8:
        alpha, h = int(h[:2], 16) / 255, h[2:]
    return h.lower(), alpha


def paths(name):
    """(subpaths in output coordinates, style) for every path of the source hat, in paint order."""
    root = ET.parse(HERE / f'{name}.xml').getroot()
    out = []

    def walk(node, m):
        for child in node:
            if child.tag == 'group':
                walk(child, mul(m, group_matrix(child)))
            elif child.tag == 'path':
                subs = [(apply(m, s), [tuple(apply(m, p) for p in seg) for seg in segs], closed)
                        for s, segs, closed in parse(child.get(A + 'pathData'))]
                style = {k: child.get(A + k) for k in
                         ('fillColor', 'fillAlpha', 'fillType', 'strokeColor', 'strokeWidth', 'strokeAlpha',
                          'strokeLineCap', 'strokeLineJoin')}
                style['scale'] = math.sqrt(abs(m[0] * m[3] - m[1] * m[2]))
                out.append((subs, style))
            else:
                raise SystemExit(f'{name}: unsupported element <{child.tag}>')

    walk(root, placement(name))
    return out


def fmt(v):
    s = f'{v:.2f}'.rstrip('0').rstrip('.')
    return '0' if s == '-0' else s


def path_data(subs):
    d = []
    for start, segs, closed in subs:
        d.append(f'M{fmt(start[0])},{fmt(start[1])}')
        for c1, c2, end in segs:
            d.append('C' + ' '.join(f'{fmt(p[0])},{fmt(p[1])}' for p in (c1, c2, end)))
        if closed:
            d.append('Z')
    return ''.join(d)


def vector_xml(name, items):
    lines = ['<?xml version="1.0" encoding="utf-8"?>',
             f'<!-- Generated by tools/mascot-hats/generate.py from tools/mascot-hats/{name}.xml. Do not edit. -->',
             '<vector xmlns:android="http://schemas.android.com/apk/res/android"',
             '    android:width="512dp"', '    android:height="512dp"',
             '    android:viewportWidth="512"', '    android:viewportHeight="512">']
    for subs, st in items:
        attrs = [f'android:pathData="{path_data(subs)}"']
        if st['fillColor']:
            c, a = color(st['fillColor'])
            attrs.append(f'android:fillColor="#{c}"')
            alpha = a * float(st['fillAlpha'] or 1)
            if alpha != 1:
                attrs.append(f'android:fillAlpha="{fmt(alpha)}"')
            if st['fillType'] == 'evenOdd':
                attrs.append('android:fillType="evenOdd"')
        if st['strokeColor']:
            c, a = color(st['strokeColor'])
            attrs.append(f'android:strokeColor="#{c}"')
            attrs.append(f'android:strokeWidth="{fmt(float(st["strokeWidth"] or 0) * st["scale"])}"')
            alpha = a * float(st['strokeAlpha'] or 1)
            if alpha != 1:
                attrs.append(f'android:strokeAlpha="{fmt(alpha)}"')
            for k in ('strokeLineCap', 'strokeLineJoin'):
                if st[k]:
                    attrs.append(f'android:{k}="{st[k]}"')
        lines.append('    <path\n        ' + '\n        '.join(attrs) + ' />')
    lines.append('</vector>')
    return '\n'.join(lines) + '\n'


def lottie_shape(start, segs, closed):
    body, closing = segs, None
    if closed and len(segs) > 1 and segs[-1][2] == start:
        body, closing = segs[:-1], segs[-1]
    v = [start] + [s[2] for s in body]
    i = [[0, 0] for _ in v]
    o = [[0, 0] for _ in v]
    for k, (c1, c2, _) in enumerate(body):
        o[k] = [c1[0] - v[k][0], c1[1] - v[k][1]]
        i[k + 1] = [c2[0] - v[k + 1][0], c2[1] - v[k + 1][1]]
    if closing:
        c1, c2, _ = closing
        o[-1] = [c1[0] - v[-1][0], c1[1] - v[-1][1]]
        i[0] = [c2[0] - start[0], c2[1] - start[1]]
    r = lambda p: [round(p[0], 2), round(p[1], 2)]
    return {'ty': 'sh', 'ks': {'a': 0, 'k': {'i': [r(p) for p in i], 'o': [r(p) for p in o], 'v': [r(p) for p in v],
                                             'c': closed}}}


def rgba(hexs, alpha):
    return [round(int(hexs[k:k + 2], 16) / 255, 4) for k in (0, 2, 4)] + [1]


STATIC = lambda v: {'a': 0, 'k': v}
CAPS = {None: 1, 'butt': 1, 'round': 2, 'square': 3}
JOINS = {None: 1, 'miter': 1, 'round': 2, 'bevel': 3}


def lottie(name, items):
    groups = []
    for n, (subs, st) in enumerate(items):
        it = [lottie_shape(*s) for s in subs]
        # Lottie paints the last style item first, so the stroke goes above the fill as in the vector
        if st['strokeColor']:
            c, a = color(st['strokeColor'])
            it.append({'ty': 'st', 'c': STATIC(rgba(c, 1)), 'o': STATIC(round(a * float(st['strokeAlpha'] or 1) * 100, 2)),
                       'w': STATIC(round(float(st['strokeWidth'] or 0) * st['scale'], 3)),
                       'lc': CAPS[st['strokeLineCap']], 'lj': JOINS[st['strokeLineJoin']], 'ml': 4})
        if st['fillColor']:
            c, a = color(st['fillColor'])
            it.append({'ty': 'fl', 'c': STATIC(rgba(c, 1)), 'o': STATIC(round(a * float(st['fillAlpha'] or 1) * 100, 2)),
                       'r': 2 if st['fillType'] == 'evenOdd' else 1})
        it.append({'ty': 'tr', 'p': STATIC([0, 0]), 'a': STATIC([0, 0]), 's': STATIC([100, 100]), 'r': STATIC(0),
                   'o': STATIC(100)})
        groups.append({'ty': 'gr', 'nm': f'{name} {n}', 'it': it})
    # The vector paints first to last, Lottie last to first
    return groups[::-1]


# ---- verification: render all three through ImageMagick's SVG renderer and diff them ----

def svg(body):
    return (f'<svg xmlns="http://www.w3.org/2000/svg" width="1024" height="1024" viewBox="0 0 512 512">'
            f'<rect width="512" height="512" fill="#7f7fff"/>{body}</svg>')


def svg_style(fill, fill_alpha, rule, stroke, stroke_alpha, width):
    s = f'fill="{fill}" fill-opacity="{fill_alpha}" fill-rule="{rule}"'
    if stroke:
        s += f' stroke="{stroke}" stroke-opacity="{stroke_alpha}" stroke-width="{width}" stroke-miterlimit="4"'
    return s


def source_svg(name):
    root = ET.parse(HERE / f'{name}.xml').getroot()

    def walk(node):
        out = ''
        for child in node:
            if child.tag == 'group':
                a, b, c, d, e, f = group_matrix(child)
                out += f'<g transform="matrix({a},{b},{c},{d},{e},{f})">{walk(child)}</g>'
            else:
                g = lambda k: child.get(A + k)
                fill, fa = (('#' + color(g('fillColor'))[0], color(g('fillColor'))[1] * float(g('fillAlpha') or 1))
                            if g('fillColor') else ('none', 1))
                stroke, sa = (('#' + color(g('strokeColor'))[0], color(g('strokeColor'))[1] * float(g('strokeAlpha') or 1))
                              if g('strokeColor') else (None, 1))
                rule = 'evenodd' if g('fillType') == 'evenOdd' else 'nonzero'
                out += f'<path d="{g("pathData")}" {svg_style(fill, fa, rule, stroke, sa, g("strokeWidth") or 0)}/>'
        return out

    a, b, c, d, e, f = placement(name)
    return svg(f'<g transform="matrix({a},{b},{c},{d},{e},{f})">{walk(root)}</g>')


def vector_svg(name):
    root = ET.parse(RES / 'drawable' / f'mascot_bowler_hat_{name}.xml').getroot()
    out = ''
    for p in root.iter('path'):
        g = lambda k: p.get(A + k)
        rule = 'evenodd' if g('fillType') == 'evenOdd' else 'nonzero'
        style = svg_style(g('fillColor') or 'none', g('fillAlpha') or 1, rule,
                          g('strokeColor'), g('strokeAlpha') or 1, g('strokeWidth') or 0)
        out += f'<path d="{g("pathData")}" {style}/>'
    return svg(out)


def lottie_svg(name):
    groups = json.loads((RES / 'raw' / f'mascot_bowler_hat_{name}.json').read_text())
    out = ''
    for g in groups[::-1]:
        d = ''
        fill, fa, rule, stroke, sa, width = 'none', 1, 'nonzero', None, 1, 0
        for it in g['it']:
            if it['ty'] == 'sh':
                k = it['ks']['k']
                v, i, o = k['v'], k['i'], k['o']
                d += f'M{v[0][0]},{v[0][1]}'
                for a in range(len(v) if k['c'] else len(v) - 1):
                    b = (a + 1) % len(v)
                    d += (f'C{v[a][0] + o[a][0]},{v[a][1] + o[a][1]} {v[b][0] + i[b][0]},{v[b][1] + i[b][1]} '
                          f'{v[b][0]},{v[b][1]}')
                if k['c']:
                    d += 'Z'
            elif it['ty'] == 'fl':
                c = it['c']['k']
                fill = 'rgb({},{},{})'.format(*(round(x * 255) for x in c[:3]))
                fa, rule = it['o']['k'] / 100, 'evenodd' if it['r'] == 2 else 'nonzero'
            elif it['ty'] == 'st':
                c = it['c']['k']
                stroke = 'rgb({},{},{})'.format(*(round(x * 255) for x in c[:3]))
                sa, width = it['o']['k'] / 100, it['w']['k']
        out += f'<path d="{d}" {svg_style(fill, fa, rule, stroke, sa, width)}/>'
    return svg(out)


# Differing pixels at 1024 px, source against either output, that antialiasing may account for
VERIFY_TOLERANCE = 50


def verify(name, tmp):
    """Differing pixels between the source hat and each generated form, rendered at 1024 px."""
    pngs = {}
    for kind, render in (('source', source_svg), ('vector', vector_svg), ('lottie', lottie_svg)):
        (tmp / f'{name}-{kind}.svg').write_text(render(name))
        subprocess.run(['convert', str(tmp / f'{name}-{kind}.svg'), str(tmp / f'{name}-{kind}.png')], check=True)
        pngs[kind] = tmp / f'{name}-{kind}.png'
    results = {}
    for other in ('vector', 'lottie'):
        r = subprocess.run(['compare', '-metric', 'AE', '-fuzz', '10%', str(pngs['source']), str(pngs[other]), 'null:'],
                           capture_output=True, text=True)
        # compare exits 0 for similar, 1 for dissimilar images and 2 on an error
        if r.returncode not in (0, 1):
            raise SystemExit(f'{name}: compare failed for {other}: {r.stderr.strip()}')
        try:
            results[other] = float(r.stderr.split()[0])
        except (IndexError, ValueError):
            raise SystemExit(f'{name}: unreadable compare result for {other}: {r.stderr.strip()!r}')
    return results


def outputs():
    """Every generated file and its content."""
    files = {}
    for name in sorted(PLACEMENT):
        items = paths(name)
        files[RES / 'drawable' / f'mascot_bowler_hat_{name}.xml'] = vector_xml(name, items)
        files[RES / 'raw' / f'mascot_bowler_hat_{name}.json'] = json.dumps(lottie(name, items), separators=(',', ':')) + '\n'
    return files


def main():
    names = sorted(PLACEMENT)
    files = outputs()
    if '--check' in sys.argv:
        stale = [path for path, content in files.items() if not path.exists() or path.read_text() != content]
        for path in stale:
            print('stale:', path.relative_to(RES.parent.parent.parent.parent))
        raise SystemExit(1 if stale else 0)
    for path, content in files.items():
        path.write_text(content)
    if '--verify' in sys.argv:
        tmp = Path(tempfile.mkdtemp(prefix='mascot-hats-'))
        differing = False
        for name in names:
            diffs = verify(name, tmp)
            print(name, 'differing pixels at 1024px:', ', '.join(f'{k} {v:.0f}' for k, v in diffs.items()))
            differing |= any(v > VERIFY_TOLERANCE for v in diffs.values())
        print('renders in', tmp)
        if differing:
            raise SystemExit(f'a generated hat differs from its source by more than {VERIFY_TOLERANCE} px')
        import antenna
        worst = antenna.check(names).values()
        if any(bare > antenna.TOLERANCE for bare, _ in worst):
            raise SystemExit('a hat leaves part of the left antenna bare')
        if any(past > antenna.BOUNDS_TOLERANCE for _, past in worst):
            raise SystemExit('a hat reaches past the clip frame')


if __name__ == '__main__':
    main()
