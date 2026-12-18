#!/usr/bin/env python3
"""Offline color-grid approximation; it does not run OCR, temporal tracking or Android."""
import argparse
import itertools
from pathlib import Path
import re

import numpy as np
from PIL import Image


ROOT = Path(__file__).resolve().parents[2]
REFS = np.array([list(x) for x in re.findall(
    r'"([.BPWY]{228})"', (ROOT / 'updates/AdDetector.kt').read_text(encoding='utf-8')
)])
VALID = REFS != '.'


def boxes(width, height, expanded):
    old_y = [225 / 1024 + d for d in (-.06, -.03, 0, .03, .06)]
    choices = list(itertools.product((.9, 1, 1.1), (.5,), old_y))
    if expanded:
        choices.extend(itertools.product(
            (.8, .9, 1, 1.1), (.5, .45, .55), (.14, .165, .19, .215, .24, .265)
        ))
    for scale, cx, cy in choices:
        w, h = int(width * 380 / 576 * scale), int(width * 230 / 576 * scale)
        left, top = int(width * cx - w / 2), int(height * cy - h / 2)
        if w and h and 0 <= left <= width - w and 0 <= top <= height - h:
            yield left, top, w, h


def hsv_grid(image, box, n):
    left, top, width, height = box
    samples = image.transform(
        (19 * n, 12 * n), Image.Transform.AFFINE,
        (width / (19 * n), 0, left, 0, height / (12 * n), top),
        Image.Resampling.BILINEAR,
    )
    rgb = np.asarray(samples).astype(np.uint16).reshape(12, n, 19, n, 3).sum(axis=(1, 3))
    averaged = Image.fromarray(((rgb + n * n // 2) // (n * n)).astype(np.uint8))
    return np.asarray(averaged.convert('HSV')).reshape(228, 3)


def best(image, expanded):
    pixels = np.stack([hsv_grid(image, b, 4 if expanded else 1)
                       for b in boxes(*image.size, expanded)])
    hue = pixels[..., 0].astype(float) * 180 / 255
    sat, val = pixels[..., 1], pixels[..., 2]
    grid = np.full(hue.shape, '.')
    grid[(val > 165) & (sat < 65)] = 'W'
    grid[(val > 85) & (sat > 85) & (hue >= 80) & (hue < 135)] = 'B'
    grid[(val > 85) & (sat > 85) & (hue >= 135) & (hue < 175)] = 'P'
    grid[(val > 100) & (sat > 90) & (hue >= 8) & (hue < 35)] = 'Y'
    return float(np.max(((grid[:, None, :] == REFS) & VALID).sum(axis=2) / VALID.sum(axis=1)))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('folder', type=Path, help='Ordered JPEG frames from a private test clip')
    parser.add_argument('--indices', help='Comma-separated zero-based frame indices to score')
    parser.add_argument('--threshold', type=float, default=.68)
    args = parser.parse_args()
    frames = sorted(args.folder.glob('*.jpg'))
    if args.indices:
        frames = [frames[int(i)] for i in args.indices.split(',')]
    if not frames:
        parser.error('no JPEG frames')
    scores = []
    for frame in frames:
        image = Image.open(frame).convert('RGB')
        scores.append((best(image, False), best(image, True)))
    passes = (np.array(scores) >= args.threshold).sum(axis=0)
    print(f'{len(frames)} frames at threshold {args.threshold:.0%}: old={passes[0]}, expanded+4x4={passes[1]}')


if __name__ == '__main__':
    main()
