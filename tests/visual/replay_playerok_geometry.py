#!/usr/bin/env python3
"""Approximate Playerok box fitting on labeled frames; no Android runtime or tracking."""
import argparse
import csv
from pathlib import Path

import numpy as np
from PIL import Image

from replay_playerok import REFS, VALID, boxes, hsv_grid


def score(image, box):
    px = hsv_grid(image, box, 4)
    h = px[:, 0] * (180 / 255)
    s, v = px[:, 1], px[:, 2]
    grid = np.full(h.shape, '.')
    grid[(v > 165) & (s < 65)] = 'W'
    grid[(v > 85) & (s > 85) & (h >= 80) & (h < 135)] = 'B'
    grid[(v > 85) & (s > 85) & (h >= 135) & (h < 175)] = 'P'
    grid[(v > 100) & (s > 90) & (h >= 8) & (h < 35)] = 'Y'
    return float(np.max(((grid == REFS) & VALID).sum(axis=1) / VALID.sum(axis=1)))


def nearby(box):
    x, y, w, h = box
    for dx, dy, sx, sy in [
        *[(a, b, 1, 1) for a in (-.04, 0, .04) for b in (-.045, 0, .045) if a or b],
        (0, 0, .92, 1), (0, 0, 1.08, 1), (0, 0, 1, .90),
        (0, 0, 1, 1.10), (0, 0, .93, .91), (0, 0, 1.07, 1.09),
    ]:
        yield int(x + w * (dx - (sx - 1) / 2)), int(y + h * (dy - (sy - 1) / 2)), int(w * sx), int(h * sy)


def padding(box):
    x, y, w, h = box
    return x - w / 48, y - h / 24, x + w + w / 48, y + h + h / 24


def edges(image, fit):
    x, y, w, h = fit
    cols, rows = 76, 48
    x0, y0 = max(0, int(x - w * .07)), max(0, int(y - h * .09))
    x1, y1 = min(image.width, int(x + w * 1.07)), min(image.height, int(y + h * 1.09))
    hsv = np.asarray(image.crop((x0, y0, x1, y1)).resize((cols, rows), Image.Resampling.BOX).convert('HSV'))
    hue = hsv[..., 0] * (180 / 255)
    color = (hsv[..., 1] >= 93) & (hsv[..., 2] >= 68) & (hue >= 78) & (hue <= 174)

    def range_in(counts, limit):
        def support(k):
            return sum(counts[k - 1:k + 2])
        lo = hi = len(counts) // 2
        if support(lo) < limit:
            return None
        while lo > 1 and support(lo - 1) >= limit:
            lo -= 1
        while hi < len(counts) - 2 and support(hi + 1) >= limit:
            hi += 1
        return lo, hi + 1

    xx, yy = range_in(color.sum(axis=0), 5), range_in(color.sum(axis=1), 7)
    if xx is None or yy is None:
        return None
    return (x0 + xx[0] * (x1 - x0) / cols, y0 + yy[0] * (y1 - y0) / rows,
            x0 + xx[1] * (x1 - x0) / cols, y0 + yy[1] * (y1 - y0) / rows)


def bounded_mask(image, fit):
    x, y, w, h = fit
    left, top, right, bottom = padding(fit)
    edge = edges(image, fit)
    if edge is None:
        return left, top, right, bottom
    l, t, r, b = edge
    if not (w * .62 <= r - l <= w * 1.14 and h * .54 <= b - t <= h * 1.18
            and abs(l + r - 2 * x - w) <= w * .24 and abs(t + b - 2 * y - h) <= h * .32):
        return left, top, right, bottom
    return (min(left + w * .10, max(left - w * .06, l - w * .075)),
            min(top + h * .10, max(top - h * .06, t - h * .16)),
            max(right - w * .10, min(right + w * .06, r + w * .075)),
            max(bottom - h * .10, min(bottom + h * .06, b + h * .08)))


def metric(pred, label):
    l, t, r, b = pred
    x, y, xx, yy = label
    inter = max(0, min(r, xx) - max(l, x)) * max(0, min(b, yy) - max(t, y))
    area = (xx - x) * (yy - y)
    if area <= 0:
        raise ValueError(f'empty or invalid label {label}')
    return inter / ((r - l) * (b - t) + area - inter), inter / area, np.mean(np.abs(np.array(pred) - label))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('images', type=Path)
    parser.add_argument('labels', type=Path, help='CSV header: file,left,top,right,bottom')
    args = parser.parse_args()
    measured = []
    with args.labels.open(newline='') as fp:
        for record in csv.DictReader(fp):
            with Image.open(args.images / record['file']) as source:
                image = source.convert('RGB')
            label = tuple(int(record[key]) for key in ('left', 'top', 'right', 'bottom'))
            prior = max(boxes(*image.size, True), key=lambda box: score(image, box))
            prior_score = score(image, prior)
            fit = prior
            if prior_score >= .58:
                candidates = [b for b in nearby(prior) if
                              b[0] >= 0 and b[1] >= 0 and b[0] + b[2] <= image.width and b[1] + b[3] <= image.height]
                proposal = max(candidates, key=lambda box: score(image, box), default=prior)
                if score(image, proposal) >= prior_score + .025:
                    fit = proposal
            updated = bounded_mask(image, fit) if prior_score >= .58 else padding(prior)
            measured.append([metric(padding(prior), label), metric(updated, label)])
    if not measured:
        parser.error('no labels')
    print(f'{len(measured)} frames; mean [IoU, coverage, absolute edge error (px)]')
    print(np.mean(measured, axis=0))


if __name__ == '__main__':
    main()
