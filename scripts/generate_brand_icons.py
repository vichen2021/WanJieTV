"""Build checked-in platform icons from the current Vben logo PNG.

Run with Pillow and the path to Cms.Vben5/apps/web-antd/public/logo.png.
The platform build scripts consume these assets without requiring Pillow.
"""

import argparse
from pathlib import Path

from PIL import Image, ImageDraw


ROOT = Path(__file__).resolve().parents[1]
ANDROID = ROOT / 'android/src/main/res'
LITE = ROOT / 'lite/src/main/res'
BRAND = ROOT / 'flutter/brand'
BACKGROUND = '#1d2025'
DENSITIES = {'mdpi': 1, 'hdpi': 1.5, 'xhdpi': 2, 'xxhdpi': 3, 'xxxhdpi': 4}


def centered(mark, width, height, icon_size, background=None):
    canvas = Image.new('RGBA', (width, height), background or (0, 0, 0, 0))
    icon = mark.resize((icon_size, icon_size), Image.Resampling.LANCZOS)
    canvas.alpha_composite(icon, ((width - icon_size) // 2, (height - icon_size) // 2))
    return canvas.convert('RGB') if background else canvas


def generate(source):
    with Image.open(source) as image:
        mark = image.convert('RGBA')
    if mark.width != mark.height or mark.getchannel('A').getextrema() != (0, 255):
        raise ValueError('The Vben logo must be square with a transparent background.')

    drawables = ANDROID / 'drawable-nodpi'
    mark.resize((1254, 1254), Image.Resampling.LANCZOS).save(drawables / 'logo_mark.png')
    banner = centered(mark, 640, 360, 270, BACKGROUND)
    banner.save(drawables / 'logo_banner.png')

    for density, scale in DENSITIES.items():
        drawable = ANDROID / f'drawable-{density}'
        mipmap = ANDROID / f'mipmap-{density}'
        adaptive = int(108 * scale)
        foreground = centered(mark, adaptive, adaptive, int(60 * scale))
        foreground.save(drawable / 'mm_foreground.png')
        foreground.save(drawable / 'mm_tv_foreground.png')

        legacy = int(48 * scale)
        launcher = centered(mark, legacy, legacy, int(42 * scale))
        launcher.save(mipmap / 'mm_launcher.png')
        launcher.save(mipmap / 'ic_launcher.png')
        launcher.save(LITE / f'mipmap-{density}' / 'ic_launcher.png')

        tv = int(80 * scale)
        centered(mark, tv, tv, int(66 * scale), BACKGROUND).save(mipmap / 'mm_tv_launcher.png')
        banner.resize((int(160 * scale), int(90 * scale)), Image.Resampling.LANCZOS).save(
            mipmap / 'mm_tv_banner.png'
        )

    for path in (BRAND / 'windows').glob('*.png'):
        size = int(path.stem)
        centered(mark, size, size, round(size * 0.91)).save(path)

    ios = centered(mark, 1024, 1024, 824, BACKGROUND)
    ios.save(BRAND / 'ios/1024.png')
    ios.resize((512, 512), Image.Resampling.LANCZOS).save(ROOT / 'docs/images/app-icon-512.png')

    macos = centered(mark, 1024, 1024, 724, BACKGROUND).convert('RGBA')
    mask = Image.new('L', macos.size)
    ImageDraw.Draw(mask).rounded_rectangle((96, 96, 927, 927), radius=184, fill=255)
    macos.putalpha(mask)
    for path in (BRAND / 'macos').glob('*.png'):
        with Image.open(path) as icon:
            size = icon.size
        macos.resize(size, Image.Resampling.LANCZOS).save(path)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('source', type=Path, help='Path to the current Vben logo PNG')
    generate(parser.parse_args().source)
