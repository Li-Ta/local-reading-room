"""Generate Android 7 legacy launcher PNGs from the adaptive icon's exact paths.

Usage: python -B tools/make_icons.py
The 72 dp adaptive viewport is rendered directly; no separately scaled geometry.
"""
from make_adaptive_icon import RES, render_adaptive

DENSITIES = [('mdpi',48),('hdpi',72),('xhdpi',96),('xxhdpi',144),('xxxhdpi',192)]


def generate():
    for density,size in DENSITIES:
        path=RES / ('mipmap-'+density) / 'ic_launcher.png'
        path.parent.mkdir(parents=True,exist_ok=True)
        render_adaptive(mask='legacy',size=size).save(path)
        print(f'  {path.relative_to(RES)}: {size}x{size}, {path.stat().st_size} bytes')


if __name__ == '__main__': generate()
