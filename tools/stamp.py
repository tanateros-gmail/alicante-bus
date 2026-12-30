#!/usr/bin/env python3
"""Run before committing a change to index.html or notices.json.

Writes the build stamp into the page (the Android app uses it to tell which copy
of the page is newer) and embeds notices.json as the offline copy of the notices.
"""
import datetime
import json
import pathlib
import re

root = pathlib.Path(__file__).resolve().parent.parent
page = root / 'index.html'
text = page.read_text(encoding='utf-8')
build = datetime.datetime.now(datetime.timezone.utc).strftime('%Y%m%d%H%M')
notices = json.dumps(json.loads((root / 'notices.json').read_text(encoding='utf-8')),
                     ensure_ascii=False, separators=(',', ':')).replace('<', '\\u003c')
assert '*/' not in notices
text, a = re.subn(r'(<meta name="abus-build" content=")\d+(")', lambda m: m.group(1) + build + m.group(2), text)
text, b = re.subn(r'(const BUILD=)\d+', lambda m: m.group(1) + build, text)
text, c = re.subn(r'(const NOTICES0=/\*notices\*/).*?(/\*end-notices\*/;)', lambda m: m.group(1) + notices + m.group(2), text, flags=re.S)
assert (a, b, c) == (1, 1, 1), (a, b, c)
page.write_text(text, encoding='utf-8')
print('build', build)
