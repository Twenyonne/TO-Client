#!/usr/bin/env python3
"""Rebuild offline flag PNGs using Chromium's complete SVG renderer.
Requires: Python, Pillow, playwright (pip install pillow playwright), installed Chromium.
No network request is made. SVG inputs are the existing project flag assets.
ImageMagick's internal SVG renderer MUST NOT be used: it drops strokes/markers.
"""
import argparse, base64, hashlib, io, json, shutil
from pathlib import Path
from PIL import Image
from playwright.sync_api import sync_playwright


def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('--check', action='store_true', help='Compare every committed PNG with a fresh browser render')
    p.add_argument('--browser', default=shutil.which('chromium') or shutil.which('chromium-browser'))
    args=p.parse_args()
    if not args.browser: p.error('Chromium is required; specify --browser /path/to/chromium')
    root=Path(__file__).resolve().parents[1]
    source=root/'app/src/main/assets/flags'
    target=root/'ui/src/main/assets/journey/flags';target.mkdir(parents=True,exist_ok=True)
    inputs=sorted(source.glob('*.svg'));assert len(inputs)==261
    audit=[]
    with sync_playwright() as pw:
        browser=pw.chromium.launch(executable_path=args.browser,headless=True,args=['--no-sandbox'])
        page=browser.new_page()
        page.set_content('<canvas width="320" height="240"></canvas>')
        for svg in inputs:
            src='data:image/svg+xml;base64,'+base64.b64encode(svg.read_bytes()).decode()
            data=page.evaluate('''async src => {
              const img = new Image(); img.src=src; await img.decode();
              const c=document.querySelector('canvas'); const ctx=c.getContext('2d');
              ctx.clearRect(0,0,c.width,c.height);ctx.drawImage(img,0,0,320,240);
              return c.toDataURL('image/png').split(',')[1];
            }''',src)
            png=base64.b64decode(data)
            image=Image.open(io.BytesIO(png)).convert('RGBA');assert image.size==(320,240)
            out=target/(svg.stem+'.png')
            if args.check:
                assert out.exists(), f'Missing {out.name}'
                existing=Image.open(out).convert('RGBA')
                assert existing.size==image.size and existing.tobytes()==image.tobytes(), f'Pixel mismatch: {out.name}'
            else:
                image.save(out,optimize=True)
            audit.append({'code':svg.stem,'svg_sha256':hashlib.sha256(svg.read_bytes()).hexdigest(),'png_sha256':hashlib.sha256(out.read_bytes()).hexdigest()})
        browser.close()
    # Explicit regression: US canton must have white stars and six white stripes.
    us=Image.open(target/'us.png').convert('RGB')
    assert all(min(us.getpixel((280,y)))>245 for y in [28,65,102,139,176,213]), 'US white stripes lost'
    assert sum(1 for r,g,b in [us.getpixel((x,y)) for y in range(129) for x in range(182)] if min(r,g,b)>245)>600, 'US stars lost'
    assert {x.stem for x in target.glob('*.png')}=={x.stem for x in inputs}
    if not args.check:
        (target.parent/'flag-render-audit.json').write_text(json.dumps({'renderer':'Chromium SVG via Canvas, 320x240 RGBA','assets':audit},indent=2)+'\n')
    print(f'{"Verified pixel-for-pixel" if args.check else "Rebuilt"} all {len(audit)} flags; US stripe/star regressions passed.')

if __name__=='__main__':main()
