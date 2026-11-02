"""Fetch portable official build tools into ignored .tools; no global installs."""
from pathlib import Path
import urllib.request, zipfile, xml.etree.ElementTree as ET, subprocess

ROOT = Path(__file__).resolve().parents[1]
TOOLS = ROOT / '.tools'
TOOLS.mkdir(exist_ok=True)

def fetch(url, name):
    dest = TOOLS / name
    if not dest.exists():
        print('Downloading', name, flush=True)
        part = dest.with_suffix('.part')
        urllib.request.urlretrieve(url, part)
        part.rename(dest)
    return dest

def unpack(url, name, dest, strip=True):
    dest = TOOLS / dest
    if dest.exists():
        return
    archive = fetch(url, name)
    stage = TOOLS / (name + '.unpack')
    stage.mkdir(exist_ok=True)
    with zipfile.ZipFile(archive) as z:
        z.extractall(stage)
    children = list(stage.iterdir())
    source = children[0] if strip and len(children) == 1 and children[0].is_dir() else stage
    source.rename(dest)
    print('Ready', dest.name, flush=True)

unpack('https://aka.ms/download-jdk/microsoft-jdk-17-windows-x64.zip', 'jdk.zip', 'jdk')
# Gradle is supplied by the checked-in wrapper; avoid a second portable copy.
repo = ET.fromstring(urllib.request.urlopen('https://dl.google.com/android/repository/repository2-3.xml').read())
for package, dest in [('platforms;android-35', 'sdk/platforms/android-35'), ('build-tools;36.0.0', 'sdk/build-tools/36.0.0'), ('cmdline-tools;latest', 'sdk/cmdline-tools/latest')]:
    if (TOOLS / dest).exists():
        continue
    nodes = [n for n in repo.iter() if n.tag.endswith('remotePackage') and n.attrib.get('path') == package]
    node = next((n for n in nodes if not any('-ext' in (a.findtext('complete/url') or '') for a in n.find('archives'))), nodes[0])
    archive = next(a for a in node.find('archives') if a.findtext('host-os') in (None, 'windows'))
    url = archive.findtext('complete/url')
    (TOOLS / dest).parent.mkdir(parents=True, exist_ok=True)
    unpack('https://dl.google.com/android/repository/' + url, package.replace(';', '-') + '.zip', dest)
# API 37 uses a major.minor platform version. Install it through the official CLI so package.xml
# and the SDK license metadata are registered; legacy source.properties parsing is insufficient.
subprocess.run([
    str(TOOLS / 'sdk/cmdline-tools/latest/bin/android.exe'), '--no-metrics',
    '--sdk=' + str(TOOLS / 'sdk'), 'sdk', 'install', 'platforms/android-37.0'
], check=True)
print('Build tools ready.', flush=True)
