"""Rasterise the current Cue exports once, never at runtime or on a user's PC."""
from io import BytesIO
from pathlib import Path
import sys

import cairosvg
from PIL import Image

out = Path(sys.argv[1])
icons = sorted(Path('../assets/cue/svg').glob('*.svg'))
sheet = Image.new('RGBA', (80 * 10, 80 * ((len(icons) + 9) // 10)))
for index, path in enumerate(icons):
    svg = path.read_bytes().replace(b'currentColor', b'white')
    icon = Image.open(BytesIO(cairosvg.svg2png(bytestring=svg, output_width=72, output_height=72)))
    sheet.paste(icon, (index % 10 * 80 + 4, index // 10 * 80 + 4))
sheet.save(out / 'cue.png')
(out / 'cue.txt').write_text('\n'.join(p.stem for p in icons))
