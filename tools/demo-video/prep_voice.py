# Trims the quiet lead-in and trail-out from each voice clip.
# Reads outputs/voice/NN.m4a, writes outputs/voice/trimmed/NN.wav (the recorder and mux use these).
import pathlib, subprocess
VOICE = pathlib.Path(__file__).resolve().parents[2] / 'outputs' / 'voice'
OUT = VOICE / 'trimmed'
OUT.mkdir(exist_ok=True)
TRIM = ('silenceremove=start_periods=1:start_threshold=-42dB:start_silence=0.12,'
        'areverse,silenceremove=start_periods=1:start_threshold=-42dB:start_silence=0.25,areverse')
for src in sorted(VOICE.glob('[0-9][0-9].m4a')):
    dst = OUT / (src.stem + '.wav')
    subprocess.run(['ffmpeg', '-v', 'error', '-y', '-i', str(src), '-af', TRIM, '-ar', '48000', '-ac', '1', str(dst)], check=True)
    d = lambda f: float(subprocess.check_output(['ffprobe', '-v', 'error', '-show_entries', 'format=duration', '-of', 'csv=p=0', str(f)]))
    print(f'{src.name}: {d(src):5.1f}s -> {d(dst):5.1f}s')
