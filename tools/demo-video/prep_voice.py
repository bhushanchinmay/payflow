"""Trim narration clips and reuse verified output on repeated takes."""
import hashlib
import json
import pathlib
import subprocess
import tempfile

VOICE = pathlib.Path(__file__).resolve().parents[2] / 'outputs' / 'voice'
OUT = VOICE / 'trimmed'
TRIM = ('silenceremove=start_periods=1:start_threshold=-42dB:start_silence=0.12,'
        'areverse,silenceremove=start_periods=1:start_threshold=-42dB:start_silence=0.25,areverse')
OPTIONS = ['-af', TRIM, '-ar', '48000', '-ac', '1']


def checksum(file):
    return hashlib.sha256(file.read_bytes()).hexdigest()


def duration(file):
    return float(subprocess.check_output([
        'ffprobe', '-v', 'error', '-show_entries', 'format=duration', '-of', 'csv=p=0', str(file),
    ]))


def main():
    OUT.mkdir(exist_ok=True)
    manifest = OUT / 'prep-cache.json'
    try:
        previous = json.loads(manifest.read_text())
    except (FileNotFoundError, ValueError):
        previous = {}
    cached = previous.get('clips', {}) if previous.get('options') == OPTIONS else {}
    clips = {}

    with tempfile.TemporaryDirectory(dir=OUT) as scratch:
        temp = pathlib.Path(scratch)
        for src in sorted(VOICE.glob('[0-9][0-9].m4a')):
            dst = OUT / (src.stem + '.wav')
            source_hash = checksum(src)
            clip = cached.get(src.name, {})
            reused = (clip.get('source') == source_hash and dst.is_file()
                      and clip.get('output') == checksum(dst))
            if not reused:
                staged = temp / dst.name
                subprocess.run([
                    'ffmpeg', '-v', 'error', '-y', '-i', str(src), *OPTIONS, str(staged),
                ], check=True)
                clip = {
                    'source': source_hash, 'output': checksum(staged),
                    'before': duration(src), 'after': duration(staged),
                }
                staged.replace(dst)
            clips[src.name] = clip
            status = ' (reused)' if reused else ''
            print(f"{src.name}: {clip['before']:5.1f}s -> {clip['after']:5.1f}s{status}")

        result = {'options': OPTIONS, 'clips': clips}
        if result != previous:
            staged = temp / manifest.name
            staged.write_text(json.dumps(result, indent=2) + '\n')
            staged.replace(manifest)


if __name__ == '__main__':
    main()
