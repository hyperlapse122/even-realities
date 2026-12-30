"""Flag changes to the observed Cargo license set for human review."""
import json
import subprocess
from pathlib import Path

cargo = json.loads(subprocess.check_output(['cargo', 'metadata', '--locked', '--format-version', '1']))
external = [p for p in cargo['packages'] if p['source']]
baseline = json.loads(Path(__file__).with_name('cargo-licenses.json').read_text())
unreviewed = [(p['name'], p['license']) for p in external if p['license'] not in baseline]
if not external or unreviewed:
    raise SystemExit(f'Check Cargo license metadata: {unreviewed}')
print(len(external), 'external Cargo package records')
