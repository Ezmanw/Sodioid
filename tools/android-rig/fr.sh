#!/bin/bash
cd /tmp/claude-0/s/659739110222/scratchpad/a-$1; for f in $(ls f0*.ppm | tail -${2:-3}); do python3 -c "
from PIL import Image
im=Image.open('$f').convert('RGB'); c=im.getcolors(1<<24); print('$f',len(c),sorted(c)[-2:]); im.resize((360,640)).save('now.png')"; done
