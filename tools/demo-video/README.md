# Demo video recorder

Makes `outputs/PayFlow_demo.mp4` from the live app plus the voice clips in `outputs/voice/`.

## One-time setup

```bash
cd tools/demo-video
npm install
npx playwright install chromium
```

## Make a new take

Run these from the project root, then from this folder. Each take needs a fresh database, because the last step closes the day.

```bash
docker compose -p payflow-video down -v
docker compose -p payflow-video up --build -d
```

Wait until <http://localhost:8080/actuator/health> says UP, then:

```bash
cd tools/demo-video
python3 prep_voice.py        # trims quiet from each voice clip
node record.mjs --rehearse   # checks the page and API, records nothing
node record.mjs              # records out/demo.webm and out/timeline.json
python3 mux.py               # adds your voice, writes outputs/PayFlow_demo.mp4
```

`mux.py` prints each scene's voice length next to the scene length. Every line should say OK.

To re-record your voice for one scene, replace that clip (for example `outputs/voice/08.m4a`) and make a new take. The scene lengths follow the clips. Voice preparation reuses trimmed clips whose source, trimming options and output still match. Remove `outputs/voice/trimmed/prep-cache.json` to rebuild every clip after changing FFmpeg versions.

Stop the copy when done (keeps its data):

```bash
docker compose -p payflow-video down
```
