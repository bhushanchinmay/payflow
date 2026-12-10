import json, pathlib, subprocess, sys
ROOT=pathlib.Path(__file__).resolve().parents[2]
V=str(ROOT/'outputs'/'voice'/'trimmed')
OUTF=str(ROOT/'outputs'/'PayFlow_demo.mp4')
tl=json.load(open('out/timeline.json'))
dur=float(subprocess.check_output(['ffprobe','-v','error','-show_entries','format=duration','-of','csv=p=0','out/demo.webm']))+2.0  # +2s hold on last frame
cmd=['ffmpeg','-v','error','-y','-i','out/demo.webm']
parts=[]
for k,s in enumerate(tl, start=1):
    f=f"{V}/{s['scene']:02d}.wav"
    clip=float(subprocess.check_output(['ffprobe','-v','error','-show_entries','format=duration','-of','csv=p=0',f]))
    room=s['end']-s['start']-0.25
    print(f"scene {s['scene']:2d}: starts {s['start']:6.1f}s  voice {clip:5.1f}s  scene room {room:5.1f}s  {'OK' if room>=clip else 'VOICE TOO LONG'}")
    cmd+=['-i',f]
    ms=int((s['start']+0.25)*1000)
    parts.append(f"[{k}:a]aformat=sample_rates=48000:channel_layouts=mono,highpass=f=80,afftdn=nf=-25,afade=t=in:d=0.05,adelay={ms}[a{k}]")
n=len(tl)
fc=';'.join(parts)+';'+''.join(f'[a{k}]' for k in range(1,n+1))+f"amix=inputs={n}:normalize=0,loudnorm=I=-16:TP=-1.5:LRA=11,apad,atrim=0:{dur:.2f}[aout]"
fc+=f";[0:v]tpad=stop_mode=clone:stop_duration=2,fade=t=in:d=0.8,fade=t=out:st={dur-1.2:.2f}:d=1.2,format=yuv420p[vout]"
cmd+=['-filter_complex',fc,'-map','[vout]','-map','[aout]','-c:v','libx264','-preset','slow','-crf','27','-tune','stillimage','-c:a','aac','-b:a','192k','-movflags','+faststart',OUTF]
subprocess.run(cmd, check=True)
print('wrote', OUTF)
