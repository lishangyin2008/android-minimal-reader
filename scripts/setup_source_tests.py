"""Download pinned JVM test dependencies from Maven Central into ignored research/."""
from pathlib import Path
from urllib.request import urlretrieve

root = Path(__file__).resolve().parents[1] / 'research' / 'compose'
root.mkdir(parents=True, exist_ok=True)
for coordinate, filename in [
    ('org/jsoup/jsoup/1.21.2', 'jsoup-1.21.2.jar'),
    ('org/json/json/20250517', 'json-20250517.jar'),
]:
    target = root / filename
    if not target.exists():
        partial = target.with_suffix('.part')
        urlretrieve(f'https://repo.maven.apache.org/maven2/{coordinate}/{filename}', partial)
        partial.replace(target)
    print(f'Ready: {filename}')
